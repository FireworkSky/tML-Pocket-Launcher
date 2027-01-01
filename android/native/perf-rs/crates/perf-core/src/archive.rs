//! Bounded ZIP inspection, extraction, and save-tree archive writing.
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

const EOCD_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x05, 0x06];
const ZIP64_LOCATOR_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x06, 0x07];
const ZIP64_EOCD_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x06, 0x06];
const CENTRAL_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x01, 0x02];
const LOCAL_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x03, 0x04];
const MAX_CENTRAL_DIRECTORY_BYTES: u64 = 64 * 1024 * 1024;
const IO_CHUNK: usize = 256 * 1024;
const UTF8_FLAG: u16 = 0x0800;

const fn crc_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut i = 0usize;
    while i < 256 {
        let mut value = i as u32;
        let mut bit = 0;
        while bit < 8 {
            value = if value & 1 != 0 {
                0xedb8_8320 ^ (value >> 1)
            } else {
                value >> 1
            };
            bit += 1;
        }
        table[i] = value;
        i += 1;
    }
    table
}

static CRC_TABLE: [u32; 256] = crc_table();

fn crc32_update(mut crc: u32, data: &[u8]) -> u32 {
    let mut value = !crc;
    for &byte in data {
        value = CRC_TABLE[((value ^ byte as u32) & 0xff) as usize] ^ (value >> 8);
    }
    crc = !value;
    crc
}

#[derive(Clone, Copy, Debug)]
pub struct ZipLimits {
    pub max_archive_bytes: u64,
    pub max_total_bytes: u64,
    pub max_file_bytes: u64,
    pub max_entries: usize,
    pub max_name_bytes: usize,
    pub max_depth: usize,
}

impl Default for ZipLimits {
    fn default() -> Self {
        Self {
            max_archive_bytes: 8 * 1024 * 1024 * 1024,
            max_total_bytes: 16 * 1024 * 1024 * 1024,
            max_file_bytes: 2 * 1024 * 1024 * 1024,
            max_entries: 100_000,
            max_name_bytes: 1024,
            max_depth: 64,
        }
    }
}

#[derive(Clone, Debug)]
pub struct ZipEntryInfo {
    pub name: String,
    pub directory: bool,
    pub size: u64,
    pub compressed: u64,
    pub crc: u32,
    pub method: u16,
}

#[derive(Clone, Copy, Debug)]
pub struct ExtractSummary {
    pub entries: u64,
    pub files: u64,
    pub bytes: u64,
}

#[derive(Clone, Copy, Debug)]
pub enum ExtractOutcome {
    Completed(ExtractSummary),
    Cancelled,
}

#[derive(Clone)]
struct CentralEntry {
    name: String,
    directory: bool,
    method: u16,
    crc: u32,
    compressed: u64,
    uncompressed: u64,
    local_offset: u64,
}

struct Directory {
    offset: u64,
    size: u64,
    entries: u64,
}

fn read_u16(data: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes([data[offset], data[offset + 1]])
}

fn read_u32(data: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ])
}

fn read_u64(data: &[u8], offset: usize) -> u64 {
    let mut bytes = [0u8; 8];
    bytes.copy_from_slice(&data[offset..offset + 8]);
    u64::from_le_bytes(bytes)
}

fn read_exact_at(file: &mut File, offset: u64, buffer: &mut [u8]) -> Result<(), String> {
    file.seek(SeekFrom::Start(offset))
        .map_err(|_| "Unable to seek archive".to_string())?;
    file.read_exact(buffer)
        .map_err(|_| "Unable to read archive".to_string())?;
    Ok(())
}

fn find_directory(file: &mut File, file_len: u64, limits: &ZipLimits) -> Result<Directory, String> {
    if file_len < 22 || file_len > limits.max_archive_bytes {
        return Err("Invalid or oversized ZIP archive".to_string());
    }
    let tail_len = file_len.min(65_557) as usize;
    let tail_start = file_len - tail_len as u64;
    let mut tail = vec![0u8; tail_len];
    read_exact_at(file, tail_start, &mut tail)?;
    let mut eocd_pos = None;
    if tail_len >= 22 {
        for position in (0..=tail_len - 22).rev() {
            if tail[position..position + 4] != EOCD_SIGNATURE {
                continue;
            }
            let comment_length = read_u16(&tail, position + 20) as usize;
            if position + 22 + comment_length == tail_len {
                eocd_pos = Some(position);
                break;
            }
        }
    }
    let Some(position) = eocd_pos else {
        return Err("Invalid ZIP archive".to_string());
    };
    let eocd = &tail[position..];
    let disk = read_u16(eocd, 4) as u64;
    let cd_disk = read_u16(eocd, 6) as u64;
    let entries_disk = read_u16(eocd, 8) as u64;
    let entries = read_u16(eocd, 10) as u64;
    let size = read_u32(eocd, 12) as u64;
    let offset = read_u32(eocd, 16) as u64;
    let needs_zip64 = entries == 0xffff
        || size == 0xffff_ffff
        || offset == 0xffff_ffff
        || disk == 0xffff
        || cd_disk == 0xffff
        || entries_disk == 0xffff;
    if !needs_zip64 {
        if disk != 0 || cd_disk != 0 || entries_disk != entries {
            return Err("Multi-disk ZIP archives are unsupported".to_string());
        }
        return Ok(Directory {
            offset,
            size,
            entries,
        });
    }
    let eocd_absolute = tail_start + position as u64;
    if eocd_absolute < 20 {
        return Err("Invalid ZIP64 archive".to_string());
    }
    let mut locator = [0u8; 20];
    read_exact_at(file, eocd_absolute - 20, &mut locator)?;
    if locator[0..4] != ZIP64_LOCATOR_SIGNATURE
        || read_u32(&locator, 4) != 0
        || read_u32(&locator, 16) != 1
    {
        return Err("Invalid ZIP64 locator".to_string());
    }
    let zip64_offset = read_u64(&locator, 8);
    if zip64_offset > file_len.saturating_sub(56) {
        return Err("Invalid ZIP64 directory".to_string());
    }
    let mut record = [0u8; 56];
    read_exact_at(file, zip64_offset, &mut record)?;
    let record_size = read_u64(&record, 4);
    if record[0..4] != ZIP64_EOCD_SIGNATURE
        || !(44..=4096).contains(&record_size)
        || zip64_offset + 12 + record_size != eocd_absolute - 20
        || read_u32(&record, 16) != 0
        || read_u32(&record, 20) != 0
    {
        return Err("Invalid ZIP64 directory".to_string());
    }
    let entries = read_u64(&record, 32);
    let entries_disk = read_u64(&record, 24);
    let size = read_u64(&record, 40);
    let offset = read_u64(&record, 48);
    if entries != entries_disk || entries == 0 || entries > limits.max_entries as u64 {
        return Err("Invalid ZIP entry count".to_string());
    }
    Ok(Directory {
        offset,
        size,
        entries,
    })
}

fn parse_extra(
    extra: &[u8],
    mut uncompressed: u64,
    mut compressed: u64,
    mut local_offset: u64,
    disk: u16,
) -> Result<(u64, u64, u64), String> {
    let need_uncompressed = uncompressed == 0xffff_ffff;
    let need_compressed = compressed == 0xffff_ffff;
    let need_offset = local_offset == 0xffff_ffff;
    let need_disk = disk == 0xffff;
    if need_disk || (disk != 0 && disk != 0xffff) {
        return Err("Multi-disk ZIP entry is unsupported".to_string());
    }
    if need_uncompressed || need_compressed || need_offset {
        let mut position = 0usize;
        let mut found = false;
        while position + 4 <= extra.len() {
            let id = read_u16(extra, position);
            let size = read_u16(extra, position + 2) as usize;
            position += 4;
            if position + size > extra.len() {
                return Err("Invalid ZIP extra field".to_string());
            }
            if id == 0x0001 && !found {
                let data = &extra[position..position + size];
                let mut cursor = 0usize;
                if need_uncompressed {
                    if cursor + 8 > data.len() {
                        return Err("Invalid ZIP64 extra field".to_string());
                    }
                    uncompressed = read_u64(data, cursor);
                    cursor += 8;
                }
                if need_compressed {
                    if cursor + 8 > data.len() {
                        return Err("Invalid ZIP64 extra field".to_string());
                    }
                    compressed = read_u64(data, cursor);
                    cursor += 8;
                }
                if need_offset {
                    if cursor + 8 > data.len() {
                        return Err("Invalid ZIP64 extra field".to_string());
                    }
                    local_offset = read_u64(data, cursor);
                }
                found = true;
            }
            position += size;
        }
        if !found
            || uncompressed == 0xffff_ffff
            || compressed == 0xffff_ffff
            || local_offset == 0xffff_ffff
        {
            return Err("Invalid ZIP64 extra field".to_string());
        }
    }
    Ok((uncompressed, compressed, local_offset))
}

fn checked_name(raw: &[u8], limits: &ZipLimits) -> Result<(String, String, bool), String> {
    if raw.is_empty() || raw.len() > limits.max_name_bytes {
        return Err("Unsafe ZIP path".to_string());
    }
    let text = std::str::from_utf8(raw)
        .map_err(|_| "Unsafe ZIP path".to_string())?
        .to_string();
    if text.starts_with('/') || text.contains('\\') || text.contains(':') {
        return Err("Unsafe ZIP path".to_string());
    }
    let directory = text.ends_with('/');
    let name = if directory {
        text[..text.len() - 1].to_string()
    } else {
        text.clone()
    };
    if name.is_empty() || name.ends_with('/') {
        return Err("Unsafe ZIP path".to_string());
    }
    let parts: Vec<&str> = name.split('/').collect();
    if parts.len() > limits.max_depth || parts.iter().any(|part| !safe_segment(part)) {
        return Err("Unsafe ZIP path".to_string());
    }
    Ok((text, name, directory))
}

fn safe_segment(segment: &str) -> bool {
    if segment.is_empty()
        || segment == "."
        || segment == ".."
        || segment.ends_with('.')
        || segment.ends_with(' ')
        || segment.as_bytes().len() > 255
    {
        return false;
    }
    if segment
        .chars()
        .any(|ch| (ch as u32) < 32 || ch == '\u{7f}' || "<>\"|?*".contains(ch))
    {
        return false;
    }
    let reserved = segment
        .split('.')
        .next()
        .unwrap_or(segment)
        .to_ascii_uppercase();
    !matches!(reserved.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        && !(reserved.len() == 4
            && (reserved.starts_with("COM") || reserved.starts_with("LPT"))
            && matches!(reserved.as_bytes()[3], b'1'..=b'9'))
}

fn read_centrals(
    file: &mut File,
    file_len: u64,
    limits: &ZipLimits,
) -> Result<Vec<CentralEntry>, String> {
    let directory = find_directory(file, file_len, limits)?;
    if directory.size > MAX_CENTRAL_DIRECTORY_BYTES
        || directory.size < 46
        || directory.offset > file_len
        || directory.size > file_len - directory.offset
        || directory.entries == 0
        || directory.entries > limits.max_entries as u64
    {
        return Err("Invalid ZIP directory".to_string());
    }
    let mut data = vec![0u8; directory.size as usize];
    read_exact_at(file, directory.offset, &mut data)?;
    let mut entries = Vec::with_capacity(directory.entries as usize);
    let mut position = 0usize;
    for _ in 0..directory.entries {
        if position + 46 > data.len() {
            return Err("Truncated ZIP directory".to_string());
        }
        if data[position..position + 4] != CENTRAL_SIGNATURE {
            return Err("Invalid ZIP directory entry".to_string());
        }
        let flags = read_u16(&data, position + 8);
        let method = read_u16(&data, position + 10);
        let crc = read_u32(&data, position + 16);
        let compressed32 = read_u32(&data, position + 20) as u64;
        let uncompressed32 = read_u32(&data, position + 24) as u64;
        let name_length = read_u16(&data, position + 28) as usize;
        let extra_length = read_u16(&data, position + 30) as usize;
        let comment_length = read_u16(&data, position + 32) as usize;
        let disk = read_u16(&data, position + 34);
        let external_attr = read_u32(&data, position + 38);
        let local32 = read_u32(&data, position + 42) as u64;
        let entry_size = 46usize
            .checked_add(name_length)
            .and_then(|value| value.checked_add(extra_length))
            .and_then(|value| value.checked_add(comment_length))
            .ok_or_else(|| "Invalid ZIP directory entry".to_string())?;
        if position + entry_size > data.len() {
            return Err("Truncated ZIP directory entry".to_string());
        }
        let name_start = position + 46;
        let name_bytes = &data[name_start..name_start + name_length];
        let extra = &data[name_start + name_length..name_start + name_length + extra_length];
        let (_, name, directory) = checked_name(name_bytes, limits)?;
        let (uncompressed, compressed, local_offset) =
            parse_extra(extra, uncompressed32, compressed32, local32, disk)?;
        let unix_mode = (external_attr >> 16) & 0xf000;
        if flags & 1 != 0
            || external_attr & 0x400 != 0
            || !matches!(unix_mode, 0 | 0x4000 | 0x8000)
            || !matches!(method, 0 | 8)
        {
            return Err(
                "ZIP links, special files, encryption or unsupported compression are not allowed"
                    .to_string(),
            );
        }
        if uncompressed > limits.max_file_bytes || compressed > limits.max_file_bytes {
            return Err("ZIP entry has an invalid size".to_string());
        }
        if directory && uncompressed != 0 {
            return Err("A directory entry in the ZIP contains file data".to_string());
        }
        if local_offset > file_len {
            return Err("Invalid ZIP local header offset".to_string());
        }
        entries.push(CentralEntry {
            name,
            directory,
            method,
            crc,
            compressed,
            uncompressed,
            local_offset,
        });
        position += entry_size;
    }
    if position != data.len() {
        return Err("Inconsistent ZIP directory".to_string());
    }
    Ok(entries)
}

#[derive(Default)]
struct NameConflictChecker {
    explicit: std::collections::HashSet<String>,
    types: std::collections::HashMap<String, bool>,
    spellings: std::collections::HashMap<String, String>,
}

impl NameConflictChecker {
    fn add(&mut self, name: &str, directory: bool) -> Result<(), String> {
        let key = name.to_lowercase();
        if !self.explicit.insert(key) {
            return Err(format!("Duplicate ZIP path: {name}"));
        }
        let parts: Vec<&str> = name.split('/').collect();
        let mut parent = String::new();
        for (index, part) in parts.iter().enumerate() {
            let path = if parent.is_empty() {
                (*part).to_string()
            } else {
                format!("{parent}/{part}")
            };
            let entry_is_dir = index < parts.len() - 1 || directory;
            let path_key = path.to_lowercase();
            if let Some(previous) = self.spellings.insert(path_key.clone(), path.clone()) {
                if previous != path {
                    return Err(format!("ZIP contains conflicting case: {path}"));
                }
            }
            if let Some(previous) = self.types.insert(path_key, entry_is_dir) {
                if previous != entry_is_dir {
                    return Err(format!("File and directory paths conflict in ZIP: {path}"));
                }
            }
            parent = path;
        }
        Ok(())
    }
}

fn validate_conflicts(entries: &[CentralEntry], limits: &ZipLimits) -> Result<u64, String> {
    if entries.is_empty() || entries.len() > limits.max_entries {
        return Err("ZIP has an invalid entry count".to_string());
    }
    let mut total = 0u64;
    let mut names = NameConflictChecker::default();
    for entry in entries {
        total = total
            .checked_add(entry.uncompressed)
            .ok_or_else(|| "ZIP expands beyond the package size limit".to_string())?;
        if total > limits.max_total_bytes {
            return Err("ZIP expands beyond the package size limit".to_string());
        }
        names.add(&entry.name, entry.directory)?;
    }
    Ok(total)
}

fn local_data_offset(file: &mut File, file_len: u64, entry: &CentralEntry) -> Result<u64, String> {
    let mut local = [0u8; 30];
    read_exact_at(file, entry.local_offset, &mut local)?;
    if local[0..4] != LOCAL_SIGNATURE {
        return Err("Invalid ZIP local header".to_string());
    }
    let flags = read_u16(&local, 6);
    let method = read_u16(&local, 8);
    if flags & 1 != 0 || method != entry.method {
        return Err("Inconsistent ZIP local header".to_string());
    }
    if flags & 8 == 0 && read_u32(&local, 14) != entry.crc {
        return Err("Inconsistent ZIP local header".to_string());
    }
    let name_length = read_u16(&local, 26) as u64;
    let extra_length = read_u16(&local, 28) as u64;
    let data_offset = entry
        .local_offset
        .checked_add(30)
        .and_then(|value| value.checked_add(name_length))
        .and_then(|value| value.checked_add(extra_length))
        .ok_or_else(|| "Invalid ZIP local header".to_string())?;
    if data_offset > file_len || entry.compressed > file_len - data_offset {
        return Err("Truncated ZIP entry".to_string());
    }
    Ok(data_offset)
}

#[cfg(any(target_os = "android", feature = "host-zlib"))]
mod inflate {
    use std::ffi::c_void;
    use std::io::Write;
    use std::mem::{offset_of, size_of};
    use std::os::raw::{c_char, c_int, c_uint, c_ulong};

    use super::*;

    const Z_OK: c_int = 0;
    const Z_STREAM_END: c_int = 1;
    const Z_BUF_ERROR: c_int = -5;
    const Z_NO_FLUSH: c_int = 0;
    const ZLIB_RAW_DEFLATE: c_int = -15;

    #[repr(C)]
    struct ZStream {
        next_in: *const u8,
        avail_in: c_uint,
        total_in: c_ulong,
        next_out: *mut u8,
        avail_out: c_uint,
        total_out: c_ulong,
        msg: *const c_char,
        state: *mut c_void,
        zalloc: *mut c_void,
        zfree: *mut c_void,
        opaque: *mut c_void,
        data_type: c_int,
        adler: c_ulong,
        reserved: c_ulong,
    }

    #[cfg(target_pointer_width = "64")]
    const _: () = {
        assert!(size_of::<ZStream>() == 112);
        assert!(offset_of!(ZStream, next_in) == 0);
        assert!(offset_of!(ZStream, avail_in) == 8);
        assert!(offset_of!(ZStream, next_out) == 24);
        assert!(offset_of!(ZStream, avail_out) == 32);
    };

    #[cfg(target_pointer_width = "32")]
    const _: () = {
        assert!(size_of::<ZStream>() == 56);
        assert!(offset_of!(ZStream, next_in) == 0);
        assert!(offset_of!(ZStream, avail_in) == 4);
        assert!(offset_of!(ZStream, next_out) == 12);
        assert!(offset_of!(ZStream, avail_out) == 16);
    };

    #[link(name = "z")]
    extern "C" {
        fn zlibVersion() -> *const c_char;
        fn inflateInit2_(
            stream: *mut ZStream,
            window_bits: c_int,
            version: *const c_char,
            size: c_int,
        ) -> c_int;
        fn inflate(stream: *mut ZStream, flush: c_int) -> c_int;
        fn inflateEnd(stream: *mut ZStream) -> c_int;
        fn deflateInit2_(
            stream: *mut ZStream,
            level: c_int,
            method: c_int,
            window_bits: c_int,
            mem_level: c_int,
            strategy: c_int,
            version: *const c_char,
            size: c_int,
        ) -> c_int;
        fn deflate(stream: *mut ZStream, flush: c_int) -> c_int;
        fn deflateEnd(stream: *mut ZStream) -> c_int;
    }

    const Z_FINISH: c_int = 4;
    const Z_DEFLATED: c_int = 8;
    const Z_DEFAULT_COMPRESSION: c_int = -1;
    const Z_DEFAULT_STRATEGY: c_int = 0;

    struct DeflateGuard {
        stream: ZStream,
        initialized: bool,
    }

    impl Drop for DeflateGuard {
        fn drop(&mut self) {
            if self.initialized {
                unsafe {
                    deflateEnd(&mut self.stream);
                }
            }
        }
    }

    pub fn write_deflated(
        input: &mut File,
        expected: u64,
        archive: &mut File,
        progress: &mut dyn FnMut() -> Result<bool, String>,
    ) -> Result<Option<(u32, u64)>, String> {
        let mut guard = DeflateGuard {
            stream: unsafe { std::mem::zeroed() },
            initialized: false,
        };
        let rc = unsafe {
            deflateInit2_(
                &mut guard.stream,
                Z_DEFAULT_COMPRESSION,
                Z_DEFLATED,
                ZLIB_RAW_DEFLATE,
                8,
                Z_DEFAULT_STRATEGY,
                zlibVersion(),
                size_of::<ZStream>() as c_int,
            )
        };
        if rc != Z_OK {
            return Err("Unable to initialize ZIP compressor".to_string());
        }
        guard.initialized = true;
        let mut in_buf = vec![0u8; IO_CHUNK];
        let mut out_buf = vec![0u8; IO_CHUNK];
        let mut crc = 0u32;
        let mut read_total = 0u64;
        let mut out_total = 0u64;
        let mut eof = false;
        loop {
            if guard.stream.avail_in == 0 && !eof {
                let want = expected.saturating_sub(read_total).min(in_buf.len() as u64) as usize;
                if want == 0 {
                    eof = true;
                } else {
                    let read = input
                        .read(&mut in_buf[..want])
                        .map_err(|_| "Unable to read input file".to_string())?;
                    if read == 0 {
                        eof = true;
                    } else {
                        read_total += read as u64;
                        crc = crc32_update(crc, &in_buf[..read]);
                        guard.stream.next_in = in_buf.as_ptr();
                        guard.stream.avail_in = read as c_uint;
                    }
                }
            }
            let flush = if eof && guard.stream.avail_in == 0 {
                Z_FINISH
            } else {
                Z_NO_FLUSH
            };
            guard.stream.next_out = out_buf.as_mut_ptr();
            guard.stream.avail_out = out_buf.len() as c_uint;
            let status = unsafe { deflate(&mut guard.stream, flush) };
            let produced = out_buf.len() - guard.stream.avail_out as usize;
            if produced > 0 {
                out_total = out_total
                    .checked_add(produced as u64)
                    .ok_or_else(|| "ZIP compressed data overflow".to_string())?;
                archive
                    .write_all(&out_buf[..produced])
                    .map_err(|_| "Unable to write compressed ZIP data".to_string())?;
            }
            if status == Z_STREAM_END {
                if !progress()? {
                    return Ok(None);
                }
                break;
            }
            if status != Z_OK {
                return Err("Unable to compress ZIP entry".to_string());
            }
            if produced > 0 && !progress()? {
                return Ok(None);
            }
        }
        if read_total != expected {
            return Err("Source file changed during archive write".to_string());
        }
        Ok(Some((crc, out_total)))
    }

    struct Guard {
        stream: ZStream,
        initialized: bool,
    }

    impl Drop for Guard {
        fn drop(&mut self) {
            if self.initialized {
                unsafe {
                    inflateEnd(&mut self.stream);
                }
            }
        }
    }

    pub fn copy_deflated(
        archive: &mut File,
        data_offset: u64,
        entry: &CentralEntry,
        output: &mut dyn Write,
        progress: &mut dyn FnMut() -> Result<bool, String>,
    ) -> Result<bool, String> {
        archive
            .seek(SeekFrom::Start(data_offset))
            .map_err(|_| "Unable to seek archive data".to_string())?;
        let mut guard = Guard {
            stream: unsafe { std::mem::zeroed() },
            initialized: false,
        };
        let initialized = unsafe {
            inflateInit2_(
                &mut guard.stream,
                ZLIB_RAW_DEFLATE,
                zlibVersion(),
                size_of::<ZStream>() as c_int,
            )
        };
        if initialized != Z_OK {
            return Err("Unable to initialize ZIP inflater".to_string());
        }
        guard.initialized = true;
        let mut input = vec![0u8; IO_CHUNK];
        let mut output_buffer = vec![0u8; IO_CHUNK];
        let mut remaining_compressed = entry.compressed;
        let mut total_out = 0u64;
        let mut crc = 0u32;
        loop {
            if guard.stream.avail_in == 0 && remaining_compressed > 0 {
                let count = remaining_compressed.min(input.len() as u64) as usize;
                archive
                    .read_exact(&mut input[..count])
                    .map_err(|_| "Unable to read archive data".to_string())?;
                remaining_compressed -= count as u64;
                guard.stream.next_in = input.as_ptr();
                guard.stream.avail_in = count as c_uint;
            }
            guard.stream.next_out = output_buffer.as_mut_ptr();
            guard.stream.avail_out = output_buffer.len() as c_uint;
            let status = unsafe { inflate(&mut guard.stream, Z_NO_FLUSH) };
            let produced = output_buffer.len() - guard.stream.avail_out as usize;
            if produced > 0 {
                total_out = total_out
                    .checked_add(produced as u64)
                    .ok_or_else(|| "ZIP entry is too large".to_string())?;
                if total_out > entry.uncompressed {
                    return Err("ZIP entry exceeds its declared size".to_string());
                }
                crc = crc32_update(crc, &output_buffer[..produced]);
                output
                    .write_all(&output_buffer[..produced])
                    .map_err(|_| "Unable to write extracted asset".to_string())?;
                if !progress()? {
                    return Ok(false);
                }
            }
            if status == Z_STREAM_END {
                if guard.stream.avail_in != 0 || remaining_compressed != 0 {
                    return Err("ZIP entry has trailing compressed data".to_string());
                }
                break;
            }
            if status == Z_OK {
                if produced == 0 && guard.stream.avail_in == 0 && remaining_compressed == 0 {
                    return Err("Truncated ZIP entry".to_string());
                }
                continue;
            }
            if status == Z_BUF_ERROR {
                if produced == 0 {
                    return Err("Truncated ZIP entry".to_string());
                }
                continue;
            }
            return Err(format!("Invalid ZIP deflate stream (status {status})"));
        }
        if total_out != entry.uncompressed {
            return Err("Incomplete ZIP entry".to_string());
        }
        if crc != entry.crc {
            return Err("ZIP entry checksum mismatch".to_string());
        }
        Ok(true)
    }
}

#[cfg(not(any(target_os = "android", feature = "host-zlib")))]
mod inflate {
    use super::*;
    pub fn write_deflated(
        _input: &mut File,
        _expected: u64,
        _archive: &mut File,
        _progress: &mut dyn FnMut() -> Result<bool, String>,
    ) -> Result<Option<(u32, u64)>, String> {
        Err("ZIP deflate is unavailable on this host".to_string())
    }

    pub fn copy_deflated(
        _archive: &mut File,
        _data_offset: u64,
        _entry: &CentralEntry,
        _output: &mut dyn Write,
        _progress: &mut dyn FnMut() -> Result<bool, String>,
    ) -> Result<bool, String> {
        Err("ZIP deflate is unavailable on this host".to_string())
    }
}

fn deflate_write_available() -> bool {
    cfg!(any(target_os = "android", feature = "host-zlib"))
}

fn copy_stored(
    archive: &mut File,
    data_offset: u64,
    entry: &CentralEntry,
    output: &mut dyn Write,
    progress: &mut dyn FnMut() -> Result<bool, String>,
) -> Result<bool, String> {
    if entry.compressed != entry.uncompressed {
        return Err("Invalid stored ZIP entry".to_string());
    }
    archive
        .seek(SeekFrom::Start(data_offset))
        .map_err(|_| "Unable to seek archive data".to_string())?;
    let mut remaining = entry.compressed;
    let mut buffer = vec![0u8; IO_CHUNK];
    let mut crc = 0u32;
    while remaining > 0 {
        let count = remaining.min(buffer.len() as u64) as usize;
        archive
            .read_exact(&mut buffer[..count])
            .map_err(|_| "Unable to read archive data".to_string())?;
        crc = crc32_update(crc, &buffer[..count]);
        output
            .write_all(&buffer[..count])
            .map_err(|_| "Unable to write extracted asset".to_string())?;
        remaining -= count as u64;
        if !progress()? {
            return Ok(false);
        }
    }
    if crc != entry.crc {
        return Err("ZIP entry checksum mismatch".to_string());
    }
    Ok(true)
}

fn copy_entry(
    file: &mut File,
    file_len: u64,
    entry: &CentralEntry,
    output: &mut dyn Write,
    progress: &mut dyn FnMut() -> Result<bool, String>,
) -> Result<bool, String> {
    let data_offset = local_data_offset(file, file_len, entry)?;
    match entry.method {
        0 => copy_stored(file, data_offset, entry, output, progress),
        8 => inflate::copy_deflated(file, data_offset, entry, output, progress),
        _ => Err("Unsupported ZIP compression method".to_string()),
    }
}

fn open_archive(path: &Path, limits: &ZipLimits) -> Result<(File, u64), String> {
    let metadata = fs::symlink_metadata(path).map_err(|_| "Archive is missing".to_string())?;
    if !metadata.file_type().is_file() || metadata.file_type().is_symlink() {
        return Err("Archive is not a regular file".to_string());
    }
    let file_len = metadata.len();
    if file_len < 22 || file_len > limits.max_archive_bytes {
        return Err("Invalid or oversized ZIP archive".to_string());
    }
    let file = File::open(path).map_err(|_| "Unable to open archive".to_string())?;
    Ok((file, file_len))
}

pub fn list_entries(path: &Path, limits: &ZipLimits) -> Result<Vec<ZipEntryInfo>, String> {
    let (mut file, file_len) = open_archive(path, limits)?;
    let entries = read_centrals(&mut file, file_len, limits)?;
    validate_conflicts(&entries, limits)?;
    Ok(entries
        .into_iter()
        .map(|entry| ZipEntryInfo {
            name: entry.name,
            directory: entry.directory,
            size: entry.uncompressed,
            compressed: entry.compressed,
            crc: entry.crc,
            method: entry.method,
        })
        .collect())
}

pub fn read_entries(
    path: &Path,
    names: &[String],
    max_archive: u64,
    max_total: u64,
    max_file: u64,
    max_read: u64,
) -> Result<Vec<Option<Vec<u8>>>, String> {
    if names.len() > 64 {
        return Err("Too many requested ZIP entries".to_string());
    }
    let limits = ZipLimits {
        max_archive_bytes: max_archive,
        max_total_bytes: max_total,
        max_file_bytes: max_file,
        ..ZipLimits::default()
    };
    let (mut file, file_len) = open_archive(path, &limits)?;
    let entries = read_centrals(&mut file, file_len, &limits)?;
    validate_conflicts(&entries, &limits)?;
    let mut total = 0u64;
    let mut result = Vec::with_capacity(names.len());
    for name in names {
        let mut matching = entries
            .iter()
            .filter(|entry| !entry.directory && entry.name == *name);
        let Some(entry) = matching.next() else {
            result.push(None);
            continue;
        };
        if matching.next().is_some() {
            return Err(format!("Duplicate ZIP path: {}", entry.name));
        }
        total = total
            .checked_add(entry.uncompressed)
            .ok_or_else(|| "ZIP entries exceed the size limit".to_string())?;
        if total > max_read {
            return Err("ZIP entries exceed the size limit".to_string());
        }
        let mut data = Vec::with_capacity(entry.uncompressed as usize);
        let mut progress = || Ok::<bool, String>(true);
        copy_entry(&mut file, file_len, entry, &mut data, &mut progress)?;
        result.push(Some(data));
    }
    Ok(result)
}

fn ensure_root(destination: &Path) -> Result<(), String> {
    match fs::symlink_metadata(destination) {
        Ok(metadata) => {
            if !metadata.file_type().is_dir() || metadata.file_type().is_symlink() {
                return Err("ZIP destination is not a directory".to_string());
            }
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            fs::create_dir_all(destination)
                .map_err(|_| "Unable to create ZIP destination".to_string())?;
            let metadata = fs::symlink_metadata(destination)
                .map_err(|_| "Unable to create ZIP destination".to_string())?;
            if !metadata.file_type().is_dir() || metadata.file_type().is_symlink() {
                return Err("ZIP destination is not a directory".to_string());
            }
        }
        Err(_) => return Err("Unable to read ZIP destination".to_string()),
    }
    Ok(())
}

fn destination_path(root: &Path, parts: &[&str], create_dirs: bool) -> Result<PathBuf, String> {
    let mut current = root.to_path_buf();
    for part in &parts[..parts.len().saturating_sub(1)] {
        current.push(part);
        match fs::symlink_metadata(&current) {
            Ok(metadata) => {
                if !metadata.file_type().is_dir() || metadata.file_type().is_symlink() {
                    return Err("ZIP destination contains a link or conflicting file".to_string());
                }
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound && create_dirs => {
                fs::create_dir(&current)
                    .map_err(|_| "Unable to create ZIP output directory".to_string())?;
            }
            Err(_) => return Err("Unable to read ZIP output directory".to_string()),
        }
    }
    current.push(parts[parts.len() - 1]);
    Ok(current)
}

struct CountingWriter<'a, W: Write> {
    inner: &'a mut W,
    count: u64,
    limit: u64,
}

impl<W: Write> Write for CountingWriter<'_, W> {
    fn write(&mut self, buffer: &[u8]) -> std::io::Result<usize> {
        if self.count + buffer.len() as u64 > self.limit {
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "limit",
            ));
        }
        let written = self.inner.write(buffer)?;
        self.count += written as u64;
        Ok(written)
    }

    fn flush(&mut self) -> std::io::Result<()> {
        self.inner.flush()
    }
}

#[derive(Clone, Copy)]
struct FileStamp {
    len: u64,
    mtime: i64,
    mtime_nsec: i64,
    dev: u64,
    ino: u64,
}

fn stamp(metadata: &fs::Metadata) -> FileStamp {
    FileStamp {
        len: metadata.len(),
        mtime: metadata.mtime(),
        mtime_nsec: metadata.mtime_nsec(),
        dev: metadata.dev(),
        ino: metadata.ino(),
    }
}

fn same_stamp(left: FileStamp, right: FileStamp) -> bool {
    left.len == right.len
        && left.mtime == right.mtime
        && left.mtime_nsec == right.mtime_nsec
        && left.dev == right.dev
        && left.ino == right.ino
}

fn selected_parts<'a>(
    entry: &'a CentralEntry,
    prefix: Option<&str>,
) -> Result<Option<Vec<&'a str>>, String> {
    let parts: Vec<&str> = entry.name.split('/').collect();
    if let Some(prefix) = prefix {
        if prefix.is_empty() {
            return Ok(None);
        }
        let prefix_parts: Vec<&str> = prefix.split('/').collect();
        if prefix_parts.is_empty()
            || prefix_parts.len() >= parts.len()
            || prefix_parts
                .iter()
                .zip(parts.iter())
                .any(|(left, right)| left != right)
        {
            return Ok(None);
        }
        let relative = &parts[prefix_parts.len()..];
        if !matches!(relative[0], "Players" | "Worlds") || (relative.len() == 1 && !entry.directory)
        {
            return Ok(None);
        }
        Ok(Some(relative.to_vec()))
    } else {
        Ok(Some(parts))
    }
}

pub fn extract_archive(
    archive_path: &Path,
    destination: Option<&Path>,
    prefix: Option<&str>,
    save_only: bool,
    sync_files: bool,
    limits: &ZipLimits,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
) -> Result<ExtractOutcome, String> {
    let (mut archive, file_len) = open_archive(archive_path, limits)?;
    let entries = read_centrals(&mut archive, file_len, limits)?;
    validate_conflicts(&entries, limits)?;
    if prefix.is_some() {
        if let Some(value) = prefix {
            if !value.is_empty() {
                let parts: Vec<&str> = value.split('/').collect();
                if parts.is_empty() || parts.iter().any(|part| !safe_segment(part)) {
                    return Err("Unsafe ZIP prefix".to_string());
                }
            }
        }
    }
    if let Some(root) = destination {
        ensure_root(root)?;
    }
    let selected: Vec<(&CentralEntry, Vec<&str>)> = entries
        .iter()
        .filter_map(|entry| match selected_parts(entry, prefix) {
            Ok(Some(parts)) => {
                if save_only && !matches!(parts.first().copied(), Some("Players" | "Worlds")) {
                    None
                } else {
                    Some((entry, parts))
                }
            }
            _ => None,
        })
        .collect();
    if selected.is_empty() {
        return Err("ZIP contains no selected entries".to_string());
    }
    let total = selected.iter().try_fold(0u64, |total, (entry, _)| {
        total
            .checked_add(entry.uncompressed)
            .filter(|value| *value <= limits.max_total_bytes)
            .ok_or_else(|| "ZIP expands beyond the package size limit".to_string())
    })?;
    let mut bytes = 0u64;
    let mut files = 0u64;
    let count = selected.len();
    let mut discard = std::io::sink();
    for (index, (entry, parts)) in selected.iter().enumerate() {
        let label = if entry.name.is_empty() {
            "Extracting ZIP".to_string()
        } else {
            format!("Extracting {}", entry.name)
        };
        if !progress(&label, index, count)? {
            return Ok(ExtractOutcome::Cancelled);
        }
        if entry.directory {
            if let Some(root) = destination {
                let target = destination_path(root, parts, true)?;
                match fs::symlink_metadata(&target) {
                    Ok(metadata) => {
                        if !metadata.file_type().is_dir() || metadata.file_type().is_symlink() {
                            return Err("ZIP destination contains a conflicting entry".to_string());
                        }
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                        fs::create_dir(&target)
                            .map_err(|_| "Unable to create ZIP output directory".to_string())?;
                    }
                    Err(_) => return Err("Unable to read ZIP output directory".to_string()),
                }
            }
            if !progress(&label, index + 1, count)? {
                return Ok(ExtractOutcome::Cancelled);
            }
            continue;
        }
        let mut entry_progress = || progress(&label, index, count);
        match destination {
            None => {
                let completed = copy_entry(
                    &mut archive,
                    file_len,
                    entry,
                    &mut discard,
                    &mut entry_progress,
                )?;
                if !completed {
                    return Ok(ExtractOutcome::Cancelled);
                }
            }
            Some(root) => {
                let target = destination_path(root, parts, true)?;
                if fs::symlink_metadata(&target).is_ok() {
                    return Err("ZIP destination contains a conflicting entry".to_string());
                }
                let mut output = OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(&target)
                    .map_err(|_| "Unable to create ZIP output file".to_string())?;
                let mut counting = CountingWriter {
                    inner: &mut output,
                    count: 0,
                    limit: entry.uncompressed,
                };
                let completed = match copy_entry(
                    &mut archive,
                    file_len,
                    entry,
                    &mut counting,
                    &mut entry_progress,
                ) {
                    Ok(completed) => completed,
                    Err(error) => {
                        drop(output);
                        let _ = fs::remove_file(&target);
                        return Err(error);
                    }
                };
                if !completed || counting.count != entry.uncompressed {
                    drop(output);
                    let _ = fs::remove_file(&target);
                    if !completed {
                        return Ok(ExtractOutcome::Cancelled);
                    }
                    return Err("Incomplete ZIP entry".to_string());
                }
                output
                    .flush()
                    .map_err(|_| "Unable to flush ZIP output file".to_string())?;
                if sync_files {
                    output
                        .sync_all()
                        .map_err(|_| "Unable to sync ZIP output file".to_string())?;
                }
            }
        }
        files += 1;
        bytes += entry.uncompressed;
        if !progress(&label, index + 1, count)? {
            return Ok(ExtractOutcome::Cancelled);
        }
    }
    if bytes != total {
        return Err("ZIP content size is inconsistent".to_string());
    }
    Ok(ExtractOutcome::Completed(ExtractSummary {
        entries: count as u64,
        files,
        bytes,
    }))
}

struct CentralRecord {
    name: String,
    directory: bool,
    method: u16,
    crc: u32,
    size: u64,
    compressed: u64,
    local_offset: u64,
}

fn write_le16(out: &mut Vec<u8>, value: u16) {
    out.extend_from_slice(&value.to_le_bytes());
}

fn write_le32(out: &mut Vec<u8>, value: u32) {
    out.extend_from_slice(&value.to_le_bytes());
}

fn write_le64(out: &mut Vec<u8>, value: u64) {
    out.extend_from_slice(&value.to_le_bytes());
}

fn write_local_header(
    file: &mut File,
    name: &str,
    directory: bool,
    size: u64,
    method: u16,
) -> Result<u64, String> {
    let offset = file
        .stream_position()
        .map_err(|_| "Unable to write ZIP".to_string())?;
    let name_bytes = name.as_bytes();
    let zip64 = !directory && size >= 0xffff_ffff;
    let mut header = Vec::with_capacity(30 + name_bytes.len() + 20);
    header.extend_from_slice(&LOCAL_SIGNATURE);
    write_le16(&mut header, if zip64 { 45 } else { 20 });
    write_le16(&mut header, UTF8_FLAG);
    write_le16(&mut header, method);
    write_le16(&mut header, 0);
    write_le16(&mut header, 0);
    write_le32(&mut header, 0);
    write_le32(&mut header, if zip64 { 0xffff_ffff } else { size as u32 });
    write_le32(&mut header, if zip64 { 0xffff_ffff } else { size as u32 });
    write_le16(&mut header, name_bytes.len() as u16);
    write_le16(&mut header, if zip64 { 20 } else { 0 });
    header.extend_from_slice(name_bytes);
    if zip64 {
        write_le16(&mut header, 0x0001);
        write_le16(&mut header, 16);
        write_le64(&mut header, size);
        write_le64(&mut header, size);
    }
    file.write_all(&header)
        .map_err(|_| "Unable to write ZIP".to_string())?;
    Ok(offset)
}

fn patch_local_sizes(
    archive: &mut File,
    offset: u64,
    name: &str,
    size: u64,
    compressed: u64,
    crc: u32,
) -> Result<(), String> {
    let zip64 = size >= 0xffff_ffff || compressed >= 0xffff_ffff;
    let end = archive
        .stream_position()
        .map_err(|_| "Unable to write ZIP".to_string())?;
    archive
        .seek(SeekFrom::Start(offset + 14))
        .map_err(|_| "Unable to write ZIP".to_string())?;
    let mut sizes = Vec::with_capacity(12);
    write_le32(&mut sizes, crc);
    write_le32(
        &mut sizes,
        if zip64 {
            0xffff_ffff
        } else {
            compressed as u32
        },
    );
    write_le32(&mut sizes, if zip64 { 0xffff_ffff } else { size as u32 });
    archive
        .write_all(&sizes)
        .map_err(|_| "Unable to write ZIP".to_string())?;
    if zip64 {
        archive
            .seek(SeekFrom::Start(offset + 30 + name.len() as u64 + 4))
            .map_err(|_| "Unable to write ZIP".to_string())?;
        let mut extra = Vec::with_capacity(16);
        write_le64(&mut extra, size);
        write_le64(&mut extra, compressed);
        archive
            .write_all(&extra)
            .map_err(|_| "Unable to write ZIP".to_string())?;
    }
    archive
        .seek(SeekFrom::Start(end))
        .map_err(|_| "Unable to write ZIP".to_string())?;
    Ok(())
}

/// Streams a regular file into the archive and returns (compressed size, crc32) if completed.
fn write_file_payload(
    archive: &mut File,
    source: &Path,
    offset: u64,
    name: &str,
    method: u16,
    size: u64,
    label: &str,
    current: usize,
    total: usize,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
) -> Result<Option<(u64, u32)>, String> {
    let before =
        stamp(&fs::symlink_metadata(source).map_err(|_| "Unable to read source file".to_string())?);
    let mut input = OpenOptions::new()
        .read(true)
        .custom_flags(0o400000)
        .open(source)
        .map_err(|_| "Unable to read source file".to_string())?;
    if method == 8 {
        let mut entry_progress = || progress(label, current, total);
        let Some((crc, compressed)) =
            compress_file_data(&mut input, size, archive, &mut entry_progress)?
        else {
            return Ok(None);
        };
        let after =
            stamp(&fs::symlink_metadata(source).map_err(|_| "Source file changed".to_string())?);
        if !same_stamp(before, after) {
            return Err("Source file changed during archive write".to_string());
        }
        patch_local_sizes(archive, offset, name, size, compressed, crc)?;
        Ok(Some((compressed, crc)))
    } else {
        let mut buffer = vec![0u8; IO_CHUNK];
        let mut crc = 0u32;
        let mut written = 0u64;
        loop {
            let read = input
                .read(&mut buffer)
                .map_err(|_| "Unable to read source file".to_string())?;
            if read == 0 {
                break;
            }
            written = written
                .checked_add(read as u64)
                .ok_or_else(|| "Archive expands beyond size limit".to_string())?;
            if written > size {
                return Err("Source file changed during archive write".to_string());
            }
            crc = crc32_update(crc, &buffer[..read]);
            archive
                .write_all(&buffer[..read])
                .map_err(|_| "Unable to write archive data".to_string())?;
            if !progress(label, current, total)? {
                return Ok(None);
            }
        }
        if written != size {
            return Err("Source file changed during archive write".to_string());
        }
        let after =
            stamp(&fs::symlink_metadata(source).map_err(|_| "Source file changed".to_string())?);
        if !same_stamp(before, after) {
            return Err("Source file changed during archive write".to_string());
        }
        patch_local_sizes(archive, offset, name, size, written, crc)?;
        Ok(Some((written, crc)))
    }
}

fn compress_file_data(
    input: &mut File,
    expected: u64,
    archive: &mut File,
    progress: &mut dyn FnMut() -> Result<bool, String>,
) -> Result<Option<(u32, u64)>, String> {
    inflate::write_deflated(input, expected, archive, progress)
}

fn write_tree_entry(
    archive: &mut File,
    source: &Path,
    relative: &str,
    directory: bool,
    records: &mut Vec<CentralRecord>,
    limits: &ZipLimits,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
    work: &mut (u64, u64),
) -> Result<bool, String> {
    let metadata =
        fs::symlink_metadata(source).map_err(|_| "Unable to read save file".to_string())?;
    if metadata.file_type().is_symlink()
        || !(metadata.file_type().is_dir() || metadata.file_type().is_file())
    {
        return Err("Save storage contains a link or special file".to_string());
    }
    if directory != metadata.file_type().is_dir() {
        return Err("Save storage type changed".to_string());
    }
    let size = if directory { 0 } else { metadata.len() };
    if size > limits.max_file_bytes {
        return Err("The save data exceeds the file size limit".to_string());
    }
    let total_after = work
        .1
        .checked_add(size)
        .ok_or_else(|| "The save data exceeds 16 GiB".to_string())?;
    if total_after > limits.max_total_bytes {
        return Err("The save data exceeds 16 GiB".to_string());
    }
    let name = if directory {
        format!("{relative}/")
    } else {
        relative.to_string()
    };
    if records.len() >= limits.max_entries {
        return Err("The save contains too many files and directories".to_string());
    }
    if !progress(
        &format!("Backing up {relative}"),
        records.len(),
        limits.max_entries,
    )? {
        return Ok(false);
    }
    let offset = write_local_header(archive, &name, directory, size, 0)?;
    let mut crc = 0u32;
    let mut compressed = 0u64;
    if !directory {
        let Some((comp, file_crc)) = write_file_payload(
            archive,
            source,
            offset,
            &name,
            0,
            size,
            &format!("Backing up {relative}"),
            records.len(),
            limits.max_entries,
            progress,
        )?
        else {
            return Ok(false);
        };
        compressed = comp;
        crc = file_crc;
    }
    records.push(CentralRecord {
        name,
        directory,
        method: 0,
        crc,
        size,
        compressed,
        local_offset: offset,
    });
    work.0 += 1;
    work.1 = total_after;
    Ok(true)
}

fn walk_tree(
    archive: &mut File,
    root: &Path,
    relative: &str,
    depth: usize,
    records: &mut Vec<CentralRecord>,
    names: &mut NameConflictChecker,
    limits: &ZipLimits,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
    work: &mut (u64, u64),
) -> Result<bool, String> {
    if depth > limits.max_depth {
        return Err("The save folder contains too many nested folders".to_string());
    }
    let path = root.join(relative);
    let metadata = match fs::symlink_metadata(&path) {
        Ok(metadata) => metadata,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(true),
        Err(_) => return Err("Unable to read save folder".to_string()),
    };
    if metadata.file_type().is_symlink()
        || !(metadata.file_type().is_dir() || metadata.file_type().is_file())
    {
        return Err("Save storage contains a link or special file".to_string());
    }
    let directory = metadata.file_type().is_dir();
    if depth == 1 && !directory {
        return Err("Players and Worlds must be directories.".to_string());
    }
    names.add(relative, directory)?;
    if !write_tree_entry(
        archive, &path, relative, directory, records, limits, progress, work,
    )? {
        return Ok(false);
    }
    if directory {
        let mut children: Vec<_> = fs::read_dir(&path)
            .map_err(|_| "Unable to read save folder".to_string())?
            .filter_map(Result::ok)
            .collect();
        children.sort_by_key(|entry| entry.file_name());
        for child in children {
            let name = child
                .file_name()
                .into_string()
                .map_err(|_| "Unsafe save path.".to_string())?;
            if !safe_segment(&name) {
                return Err(format!("Unsafe save path: {name}"));
            }
            let next = format!("{relative}/{name}");
            if !walk_tree(
                archive,
                root,
                &next,
                depth + 1,
                records,
                names,
                limits,
                progress,
                work,
            )? {
                return Ok(false);
            }
        }
    }
    Ok(true)
}

fn finish_zip(archive: &mut File, records: &[CentralRecord], sync: bool) -> Result<(), String> {
    let central_offset = archive
        .stream_position()
        .map_err(|_| "Unable to write ZIP".to_string())?;
    let mut central = Vec::new();
    for record in records {
        let name_bytes = record.name.as_bytes();
        let size_zip64 = record.size >= 0xffff_ffff;
        let comp_zip64 = record.compressed >= 0xffff_ffff;
        let off_zip64 = record.local_offset >= 0xffff_ffff;
        let need_zip64 = size_zip64 || comp_zip64 || off_zip64;
        let extra_len = (if size_zip64 { 8 } else { 0 })
            + (if comp_zip64 { 8 } else { 0 })
            + (if off_zip64 { 8 } else { 0 });
        central.extend_from_slice(&CENTRAL_SIGNATURE);
        write_le16(&mut central, 0x031E);
        write_le16(&mut central, if need_zip64 { 45 } else { 20 });
        write_le16(&mut central, UTF8_FLAG);
        write_le16(&mut central, record.method);
        write_le16(&mut central, 0);
        write_le16(&mut central, 0);
        write_le32(&mut central, record.crc);
        write_le32(
            &mut central,
            if comp_zip64 {
                0xffff_ffff
            } else {
                record.compressed as u32
            },
        );
        write_le32(
            &mut central,
            if size_zip64 {
                0xffff_ffff
            } else {
                record.size as u32
            },
        );
        write_le16(&mut central, name_bytes.len() as u16);
        write_le16(
            &mut central,
            if need_zip64 {
                (extra_len + 4) as u16
            } else {
                0
            },
        );
        write_le16(&mut central, 0);
        write_le16(&mut central, 0);
        write_le16(&mut central, 0);
        write_le32(
            &mut central,
            if record.directory {
                0o040755 << 16
            } else {
                0o100644 << 16
            },
        );
        write_le32(
            &mut central,
            if off_zip64 {
                0xffff_ffff
            } else {
                record.local_offset as u32
            },
        );
        central.extend_from_slice(name_bytes);
        if need_zip64 {
            write_le16(&mut central, 0x0001);
            write_le16(&mut central, extra_len as u16);
            if size_zip64 {
                write_le64(&mut central, record.size);
            }
            if comp_zip64 {
                write_le64(&mut central, record.compressed);
            }
            if off_zip64 {
                write_le64(&mut central, record.local_offset);
            }
        }
    }
    archive
        .write_all(&central)
        .map_err(|_| "Unable to write ZIP directory".to_string())?;
    let central_size = central.len() as u64;
    let count = records.len() as u64;
    let needs_zip64 = count > 0xffff || central_size > 0xffff_ffff || central_offset > 0xffff_ffff;
    if needs_zip64 {
        let zip64_offset = archive
            .stream_position()
            .map_err(|_| "Unable to write ZIP".to_string())?;
        let mut record = Vec::with_capacity(56);
        record.extend_from_slice(&ZIP64_EOCD_SIGNATURE);
        write_le64(&mut record, 44);
        write_le16(&mut record, 45);
        write_le16(&mut record, 45);
        write_le32(&mut record, 0);
        write_le32(&mut record, 0);
        write_le64(&mut record, count);
        write_le64(&mut record, count);
        write_le64(&mut record, central_size);
        write_le64(&mut record, central_offset);
        let mut locator = Vec::with_capacity(20);
        locator.extend_from_slice(&ZIP64_LOCATOR_SIGNATURE);
        write_le32(&mut locator, 0);
        write_le64(&mut locator, zip64_offset);
        write_le32(&mut locator, 1);
        let mut eocd = Vec::with_capacity(22 + record.len() + locator.len());
        eocd.extend_from_slice(&record);
        eocd.extend_from_slice(&locator);
        eocd.extend_from_slice(&EOCD_SIGNATURE);
        write_le16(&mut eocd, 0);
        write_le16(&mut eocd, 0);
        write_le16(&mut eocd, 0xffff);
        write_le16(&mut eocd, 0xffff);
        write_le32(&mut eocd, 0xffff_ffff);
        write_le32(&mut eocd, 0xffff_ffff);
        write_le16(&mut eocd, 0);
        archive
            .write_all(&eocd)
            .map_err(|_| "Unable to write ZIP end record".to_string())?;
    } else {
        let mut eocd = Vec::with_capacity(22);
        eocd.extend_from_slice(&EOCD_SIGNATURE);
        write_le16(&mut eocd, 0);
        write_le16(&mut eocd, 0);
        write_le16(&mut eocd, count as u16);
        write_le16(&mut eocd, count as u16);
        write_le32(&mut eocd, central_size as u32);
        write_le32(&mut eocd, central_offset as u32);
        write_le16(&mut eocd, 0);
        archive
            .write_all(&eocd)
            .map_err(|_| "Unable to write ZIP end record".to_string())?;
    }
    archive
        .flush()
        .map_err(|_| "Unable to flush archive".to_string())?;
    if sync {
        archive
            .sync_all()
            .map_err(|_| "Unable to sync archive".to_string())?;
    }
    Ok(())
}

pub fn write_tree_archive(
    source_root: &Path,
    destination: &Path,
    roots: &[String],
    sync: bool,
    limits: &ZipLimits,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
) -> Result<ExtractOutcome, String> {
    if roots.is_empty() || roots.len() > 16 || roots.iter().any(|root| !safe_segment(root)) {
        return Err("Invalid archive roots".to_string());
    }
    if let Some(parent) = destination.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .map_err(|_| "Unable to create backup directory".to_string())?;
        }
    }
    let mut archive = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(destination)
        .map_err(|_| "Unable to create backup archive".to_string())?;
    let result = (|| -> Result<ExtractOutcome, String> {
        let mut records = Vec::new();
        let mut names = NameConflictChecker::default();
        let mut work = (0u64, 0u64);
        for root in roots {
            let path = source_root.join(root);
            match fs::symlink_metadata(&path) {
                Ok(_) => {}
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => continue,
                Err(_) => return Err("Unable to read save folder".to_string()),
            }
            if !walk_tree(
                &mut archive,
                source_root,
                root,
                1,
                &mut records,
                &mut names,
                limits,
                progress,
                &mut work,
            )? {
                return Ok(ExtractOutcome::Cancelled);
            }
        }
        if work.0 == 0 {
            return Err("There are no save files to back up.".to_string());
        }
        if !progress(
            "Writing backup archive",
            records.len(),
            records.len().max(1),
        )? {
            return Ok(ExtractOutcome::Cancelled);
        }
        finish_zip(&mut archive, &records, sync)?;
        Ok(ExtractOutcome::Completed(ExtractSummary {
            entries: records.len() as u64,
            files: records.iter().filter(|record| !record.directory).count() as u64,
            bytes: work.1,
        }))
    })();
    if !matches!(result, Ok(ExtractOutcome::Completed(_))) {
        drop(archive);
        let _ = fs::remove_file(destination);
    }
    result
}

pub fn write_files_archive(
    destination: &Path,
    files: &[(String, PathBuf)],
    sync: bool,
    compress: bool,
    limits: &ZipLimits,
    progress: &mut dyn FnMut(&str, usize, usize) -> Result<bool, String>,
) -> Result<ExtractOutcome, String> {
    if files.is_empty() || files.len() > limits.max_entries {
        return Err("ZIP has an invalid entry count".to_string());
    }
    let mut names = NameConflictChecker::default();
    let mut declared_total = 0u64;
    for (name, path) in files {
        let (_, clean, directory) = checked_name(name.as_bytes(), limits)?;
        if directory || clean != *name {
            return Err("File entry names must be relative file paths".to_string());
        }
        names.add(name, false)?;
        let metadata =
            fs::symlink_metadata(path).map_err(|_| "Unable to read source file".to_string())?;
        if metadata.file_type().is_symlink() || !metadata.file_type().is_file() {
            return Err("Source is not a regular file".to_string());
        }
        let size = metadata.len();
        if size > limits.max_file_bytes {
            return Err("Source file exceeds the size limit".to_string());
        }
        declared_total = declared_total
            .checked_add(size)
            .ok_or_else(|| "Archive expands beyond the size limit".to_string())?;
        if declared_total > limits.max_total_bytes {
            return Err("Archive expands beyond the size limit".to_string());
        }
    }
    if let Some(parent) = destination.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .map_err(|_| "Unable to create archive folder".to_string())?;
        }
    }
    let method: u16 = if compress && deflate_write_available() {
        8
    } else {
        0
    };
    let mut archive = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(destination)
        .map_err(|_| "Unable to create archive".to_string())?;
    let result = (|| -> Result<ExtractOutcome, String> {
        let mut records = Vec::with_capacity(files.len());
        let mut total_bytes = 0u64;
        let count = files.len();
        for (index, (name, path)) in files.iter().enumerate() {
            if !progress(&format!("Archiving {name}"), index, count)? {
                return Ok(ExtractOutcome::Cancelled);
            }
            let size = fs::symlink_metadata(path)
                .map_err(|_| "Unable to read source file".to_string())?
                .len();
            let offset = write_local_header(&mut archive, name, false, size, method)?;
            let Some((compressed, crc)) = write_file_payload(
                &mut archive,
                path,
                offset,
                name,
                method,
                size,
                &format!("Archiving {name}"),
                index,
                count,
                progress,
            )?
            else {
                return Ok(ExtractOutcome::Cancelled);
            };
            total_bytes = total_bytes
                .checked_add(size)
                .ok_or_else(|| "Archive expands beyond size limit".to_string())?;
            if total_bytes > limits.max_total_bytes {
                return Err("Archive expands beyond size limit".to_string());
            }
            records.push(CentralRecord {
                name: name.clone(),
                directory: false,
                method,
                crc,
                size,
                compressed,
                local_offset: offset,
            });
        }
        finish_zip(&mut archive, &records, sync)?;
        Ok(ExtractOutcome::Completed(ExtractSummary {
            entries: count as u64,
            files: count as u64,
            bytes: total_bytes,
        }))
    })();
    if !matches!(result, Ok(ExtractOutcome::Completed(_))) {
        drop(archive);
        let _ = fs::remove_file(destination);
    }
    result
}

type ArchiveProgressFn = unsafe extern "C" fn(*const c_char, c_int, c_int, *mut c_void) -> c_int;

fn response_error(message: &str) -> Vec<u8> {
    let bytes = message.replace('\0', " ").into_bytes();
    let mut out = vec![2u8];
    write_le32(&mut out, bytes.len() as u32);
    out.extend_from_slice(&bytes);
    out
}

fn response_bytes(data: Vec<u8>, out_len: *mut u32) -> *mut u8 {
    let boxed = data.into_boxed_slice();
    let len = boxed.len();
    let pointer = Box::into_raw(boxed) as *mut u8;
    if !out_len.is_null() {
        unsafe {
            *out_len = len as u32;
        }
    }
    pointer
}

unsafe fn cstr<'a>(pointer: *const c_char) -> Option<&'a str> {
    if pointer.is_null() {
        return None;
    }
    CStr::from_ptr(pointer).to_str().ok()
}

unsafe fn put_string(out: &mut Vec<u8>, value: &str) {
    let bytes = value.as_bytes();
    write_le32(out, bytes.len() as u32);
    out.extend_from_slice(bytes);
}

#[no_mangle]
pub unsafe extern "C" fn tml_archive_list(
    path: *const c_char,
    max_archive: u64,
    max_total: u64,
    max_file: u64,
    max_entries: u32,
    max_name: u32,
    max_depth: u32,
    out_len: *mut u32,
) -> *mut u8 {
    let limits = ZipLimits {
        max_archive_bytes: max_archive,
        max_total_bytes: max_total,
        max_file_bytes: max_file,
        max_entries: max_entries as usize,
        max_name_bytes: max_name as usize,
        max_depth: max_depth as usize,
    };
    let Some(path) = cstr(path) else {
        return response_bytes(response_error("Invalid archive path"), out_len);
    };
    match list_entries(Path::new(path), &limits) {
        Ok(entries) => {
            let mut out = vec![0u8];
            write_le32(&mut out, entries.len() as u32);
            for entry in entries {
                put_string(&mut out, &entry.name);
                out.push(entry.directory as u8);
                write_le64(&mut out, entry.size);
                write_le64(&mut out, entry.compressed);
                write_le32(&mut out, entry.crc);
                write_le16(&mut out, entry.method);
            }
            response_bytes(out, out_len)
        }
        Err(error) => response_bytes(response_error(&error), out_len),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_archive_read_entries(
    path: *const c_char,
    names: *const *const c_char,
    count: u32,
    max_archive: u64,
    max_total: u64,
    max_file: u64,
    max_read: u64,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(path) = cstr(path) else {
        return response_bytes(response_error("Invalid archive path"), out_len);
    };
    if names.is_null() || count > 64 {
        return response_bytes(response_error("Invalid entry request"), out_len);
    }
    let mut requested = Vec::with_capacity(count as usize);
    for index in 0..count as usize {
        let pointer = *names.add(index);
        let Some(name) = cstr(pointer) else {
            return response_bytes(response_error("Invalid entry name"), out_len);
        };
        if name.is_empty() || name.contains('\n') || name.contains('\0') {
            return response_bytes(response_error("Invalid entry name"), out_len);
        }
        requested.push(name.to_string());
    }
    match read_entries(
        Path::new(path),
        &requested,
        max_archive,
        max_total,
        max_file,
        max_read,
    ) {
        Ok(entries) => {
            let mut out = vec![0u8];
            write_le32(&mut out, entries.len() as u32);
            for entry in entries {
                match entry {
                    Some(bytes) => {
                        out.push(1);
                        write_le64(&mut out, bytes.len() as u64);
                        out.extend_from_slice(&bytes);
                    }
                    None => out.push(0),
                }
            }
            response_bytes(out, out_len)
        }
        Err(error) => response_bytes(response_error(&error), out_len),
    }
}

fn run_progress(
    callback: Option<ArchiveProgressFn>,
    userdata: *mut c_void,
    stage: &str,
    current: usize,
    total: usize,
) -> Result<bool, String> {
    let Some(callback) = callback else {
        return Ok(true);
    };
    let stage = CString::new(stage.replace('\0', " "))
        .map_err(|_| "Unable to report archive progress".to_string())?;
    let rc = unsafe {
        callback(
            stage.as_ptr(),
            current.min(i32::MAX as usize) as c_int,
            total.min(i32::MAX as usize) as c_int,
            userdata,
        )
    };
    if rc < 0 {
        Err("Archive progress callback failed".to_string())
    } else if rc == 0 {
        Ok(false)
    } else {
        Ok(true)
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_archive_extract(
    archive: *const c_char,
    destination: *const c_char,
    prefix: *const c_char,
    save_only: c_int,
    sync_files: c_int,
    max_archive: u64,
    max_total: u64,
    max_file: u64,
    max_entries: u32,
    max_name: u32,
    max_depth: u32,
    progress_cb: Option<ArchiveProgressFn>,
    userdata: *mut c_void,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(archive) = cstr(archive) else {
        return response_bytes(response_error("Invalid archive path"), out_len);
    };
    let destination = if destination.is_null() {
        None
    } else {
        match cstr(destination) {
            Some(path) => Some(PathBuf::from(path)),
            None => return response_bytes(response_error("Invalid archive destination"), out_len),
        }
    };
    let prefix = if prefix.is_null() {
        None
    } else {
        match cstr(prefix) {
            Some(value) => Some(value.to_string()),
            None => return response_bytes(response_error("Invalid archive prefix"), out_len),
        }
    };
    let limits = ZipLimits {
        max_archive_bytes: max_archive,
        max_total_bytes: max_total,
        max_file_bytes: max_file,
        max_entries: max_entries as usize,
        max_name_bytes: max_name as usize,
        max_depth: max_depth as usize,
    };
    let mut progress = |stage: &str, current: usize, total: usize| {
        run_progress(progress_cb, userdata, stage, current, total)
    };
    match extract_archive(
        Path::new(archive),
        destination.as_deref(),
        prefix.as_deref(),
        save_only != 0,
        sync_files != 0,
        &limits,
        &mut progress,
    ) {
        Ok(ExtractOutcome::Completed(summary)) => {
            let mut out = vec![0u8];
            write_le64(&mut out, summary.entries);
            write_le64(&mut out, summary.files);
            write_le64(&mut out, summary.bytes);
            response_bytes(out, out_len)
        }
        Ok(ExtractOutcome::Cancelled) => response_bytes(vec![1u8], out_len),
        Err(error) => response_bytes(response_error(&error), out_len),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_archive_write_tree(
    source_root: *const c_char,
    destination: *const c_char,
    roots: *const *const c_char,
    root_count: u32,
    sync: c_int,
    max_total: u64,
    max_entries: u32,
    max_name: u32,
    max_depth: u32,
    progress_cb: Option<ArchiveProgressFn>,
    userdata: *mut c_void,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(source_root) = cstr(source_root) else {
        return response_bytes(response_error("Invalid source folder"), out_len);
    };
    let Some(destination) = cstr(destination) else {
        return response_bytes(response_error("Invalid archive destination"), out_len);
    };
    if roots.is_null() || root_count == 0 || root_count > 16 {
        return response_bytes(response_error("Invalid archive roots"), out_len);
    }
    let mut names = Vec::with_capacity(root_count as usize);
    for index in 0..root_count as usize {
        let pointer = *roots.add(index);
        let Some(name) = cstr(pointer) else {
            return response_bytes(response_error("Invalid archive root"), out_len);
        };
        names.push(name.to_string());
    }
    let limits = ZipLimits {
        max_total_bytes: max_total,
        max_file_bytes: max_total,
        max_entries: max_entries as usize,
        max_name_bytes: max_name as usize,
        max_depth: max_depth as usize,
        ..ZipLimits::default()
    };
    let mut progress = |stage: &str, current: usize, total: usize| {
        run_progress(progress_cb, userdata, stage, current, total)
    };
    match write_tree_archive(
        Path::new(source_root),
        Path::new(destination),
        &names,
        sync != 0,
        &limits,
        &mut progress,
    ) {
        Ok(ExtractOutcome::Completed(summary)) => {
            let mut out = vec![0u8];
            write_le64(&mut out, summary.entries);
            write_le64(&mut out, summary.files);
            write_le64(&mut out, summary.bytes);
            response_bytes(out, out_len)
        }
        Ok(ExtractOutcome::Cancelled) => response_bytes(vec![1u8], out_len),
        Err(error) => response_bytes(response_error(&error), out_len),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_archive_write_files(
    destination: *const c_char,
    paths: *const *const c_char,
    names: *const *const c_char,
    count: u32,
    sync: c_int,
    compress: c_int,
    max_total: u64,
    max_entries: u32,
    max_name: u32,
    max_depth: u32,
    progress_cb: Option<ArchiveProgressFn>,
    userdata: *mut c_void,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(destination) = cstr(destination) else {
        return response_bytes(response_error("Invalid archive destination"), out_len);
    };
    if paths.is_null()
        || names.is_null()
        || count == 0
        || count > 4096
        || count as u64 > max_entries as u64
    {
        return response_bytes(response_error("Invalid file list for archive"), out_len);
    }
    let mut files = Vec::with_capacity(count as usize);
    for index in 0..count as usize {
        let Some(path) = cstr(*paths.add(index)) else {
            return response_bytes(response_error("Invalid source file path"), out_len);
        };
        let Some(name) = cstr(*names.add(index)) else {
            return response_bytes(response_error("Invalid entry name"), out_len);
        };
        if path.is_empty() || name.is_empty() {
            return response_bytes(response_error("Invalid source file or entry name"), out_len);
        }
        files.push((name.to_string(), PathBuf::from(path)));
    }
    let limits = ZipLimits {
        max_total_bytes: max_total,
        max_file_bytes: max_total,
        max_entries: max_entries as usize,
        max_name_bytes: max_name as usize,
        max_depth: max_depth as usize,
        ..ZipLimits::default()
    };
    let mut progress = |stage: &str, current: usize, total: usize| {
        run_progress(progress_cb, userdata, stage, current, total)
    };
    match write_files_archive(
        Path::new(destination),
        &files,
        sync != 0,
        compress != 0,
        &limits,
        &mut progress,
    ) {
        Ok(ExtractOutcome::Completed(summary)) => {
            let mut out = vec![0u8];
            write_le64(&mut out, summary.entries);
            write_le64(&mut out, summary.files);
            write_le64(&mut out, summary.bytes);
            response_bytes(out, out_len)
        }
        Ok(ExtractOutcome::Cancelled) => response_bytes(vec![1u8], out_len),
        Err(error) => response_bytes(response_error(&error), out_len),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let path = std::env::temp_dir().join(format!(
            "tml-archive-{}-{}-{}",
            name,
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&path).unwrap();
        path
    }

    fn stored_zip(entries: &[(&str, &[u8], u32)]) -> Vec<u8> {
        let mut data = Vec::new();
        let mut central = Vec::new();
        for (name, body, mode) in entries {
            let offset = data.len() as u32;
            let crc = crc32_update(0, body);
            data.extend_from_slice(&LOCAL_SIGNATURE);
            data.extend_from_slice(&20u16.to_le_bytes());
            data.extend_from_slice(&UTF8_FLAG.to_le_bytes());
            data.extend_from_slice(&0u16.to_le_bytes());
            data.extend_from_slice(&0u16.to_le_bytes());
            data.extend_from_slice(&0u16.to_le_bytes());
            data.extend_from_slice(&crc.to_le_bytes());
            data.extend_from_slice(&(body.len() as u32).to_le_bytes());
            data.extend_from_slice(&(body.len() as u32).to_le_bytes());
            data.extend_from_slice(&(name.len() as u16).to_le_bytes());
            data.extend_from_slice(&0u16.to_le_bytes());
            data.extend_from_slice(name.as_bytes());
            data.extend_from_slice(body);
            central.extend_from_slice(&CENTRAL_SIGNATURE);
            central.extend_from_slice(&0x031Eu16.to_le_bytes());
            central.extend_from_slice(&20u16.to_le_bytes());
            central.extend_from_slice(&UTF8_FLAG.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&crc.to_le_bytes());
            central.extend_from_slice(&(body.len() as u32).to_le_bytes());
            central.extend_from_slice(&(body.len() as u32).to_le_bytes());
            central.extend_from_slice(&(name.len() as u16).to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&(mode << 16).to_le_bytes());
            central.extend_from_slice(&offset.to_le_bytes());
            central.extend_from_slice(name.as_bytes());
        }
        let central_offset = data.len() as u32;
        let central_size = central.len() as u32;
        data.extend_from_slice(&central);
        data.extend_from_slice(&EOCD_SIGNATURE);
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        data.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        data.extend_from_slice(&central_size.to_le_bytes());
        data.extend_from_slice(&central_offset.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data
    }

    #[test]
    fn writes_lists_reads_and_extracts_save_tree() {
        let root = temp_dir("roundtrip");
        let source = root.join("data");
        fs::create_dir_all(source.join("Players/sub")).unwrap();
        fs::write(source.join("Players/a.plr"), b"player").unwrap();
        fs::write(source.join("Players/sub/b.plr"), b"nested").unwrap();
        let archive = root.join("backup.zip");
        let limits = ZipLimits::default();
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        let result = write_tree_archive(
            &source,
            &archive,
            &["Players".into(), "Worlds".into()],
            true,
            &limits,
            &mut progress,
        )
        .unwrap();
        let ExtractOutcome::Completed(summary) = result else {
            panic!("cancelled");
        };
        assert_eq!(summary.entries, 4);
        assert_eq!(summary.files, 2);
        assert_eq!(summary.bytes, 6 + 6);
        let listed = list_entries(&archive, &limits).unwrap();
        assert!(listed.iter().any(|entry| entry.name == "Players/a.plr"));
        let read = read_entries(
            &archive,
            &["Players/a.plr".into(), "missing".into()],
            1024 * 1024,
            1024,
            1024 * 1024,
            1024,
        )
        .unwrap();
        assert_eq!(read[0].as_deref(), Some(&b"player"[..]));
        assert!(read[1].is_none());
        let output = root.join("out");
        let outcome = extract_archive(
            &archive,
            Some(&output),
            None,
            true,
            true,
            &limits,
            &mut progress,
        )
        .unwrap();
        assert!(matches!(outcome, ExtractOutcome::Completed(_)));
        assert_eq!(fs::read(output.join("Players/a.plr")).unwrap(), b"player");
        assert_eq!(
            fs::read(output.join("Players/sub/b.plr")).unwrap(),
            b"nested"
        );
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn rejects_traversal_duplicates_links_crc_and_oversized_entries() {
        let root = temp_dir("reject");
        let archive = root.join("bad.zip");
        for (name, blob) in [
            ("traversal", stored_zip(&[("../outside", b"x", 0x8000)])),
            (
                "duplicate",
                stored_zip(&[
                    ("Players/a.plr", b"a", 0x8000),
                    ("players/A.PLR", b"b", 0x8000),
                ]),
            ),
            ("link", stored_zip(&[("Players/link", b"x", 0xa000)])),
        ] {
            fs::write(&archive, blob).unwrap();
            assert!(
                list_entries(&archive, &ZipLimits::default()).is_err(),
                "{name}"
            );
        }
        let mut bad_crc = stored_zip(&[("Players/a.plr", b"hello", 0x8000)]);
        let crc_offset = 14usize;
        bad_crc[crc_offset] ^= 0xff;
        fs::write(&archive, &bad_crc).unwrap();
        let listed = list_entries(&archive, &ZipLimits::default()).unwrap();
        assert_eq!(listed.len(), 1);
        let output = root.join("out");
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        assert!(extract_archive(
            &archive,
            Some(&output),
            None,
            true,
            true,
            &ZipLimits::default(),
            &mut progress
        )
        .is_err());
        let small = ZipLimits {
            max_file_bytes: 4,
            ..ZipLimits::default()
        };
        fs::write(&archive, stored_zip(&[("Players/a.plr", b"hello", 0x8000)])).unwrap();
        assert!(list_entries(&archive, &small).is_err());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn cancellation_and_prefix_filtering_work() {
        let root = temp_dir("cancel");
        let source = root.join("data");
        fs::create_dir_all(source.join("Players")).unwrap();
        fs::write(source.join("Players/a.plr"), b"player").unwrap();
        let archive = root.join("backup.zip");
        let limits = ZipLimits::default();
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        write_tree_archive(
            &source,
            &archive,
            &["Players".into()],
            false,
            &limits,
            &mut progress,
        )
        .unwrap();
        let output = root.join("out");
        let mut cancel = |_: &str, _: usize, _: usize| Ok(false);
        assert!(matches!(
            extract_archive(
                &archive,
                Some(&output),
                None,
                true,
                false,
                &limits,
                &mut cancel
            )
            .unwrap(),
            ExtractOutcome::Cancelled
        ));
        let wrapped = root.join("wrapped.zip");
        fs::write(
            &wrapped,
            stored_zip(&[
                ("game/Players/a.plr", b"player", 0x8000),
                ("game/Mods/ignore.tmod", b"ignored", 0x8000),
            ]),
        )
        .unwrap();
        let filtered = root.join("filtered");
        let mut prefix = |_: &str, _: usize, _: usize| Ok(true);
        let outcome = extract_archive(
            &wrapped,
            Some(&filtered),
            Some("game"),
            true,
            false,
            &limits,
            &mut prefix,
        )
        .unwrap();
        assert!(matches!(outcome, ExtractOutcome::Completed(_)));
        assert_eq!(fs::read(filtered.join("Players/a.plr")).unwrap(), b"player");
        assert!(!filtered.join("Mods/ignore.tmod").exists());
        let missing = root.join("missing");
        assert!(extract_archive(
            &wrapped,
            Some(&missing),
            Some("other"),
            true,
            false,
            &limits,
            &mut prefix,
        )
        .is_err());
        fs::remove_dir_all(root).unwrap();
    }
    #[cfg(any(target_os = "android", feature = "host-zlib"))]
    const DEFLATED_FIXTURE: &[u8] = &[
        0x50, 0x4b, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x08, 0x00, 0x00, 0x00, 0x21, 0x00, 0x01,
        0x2a, 0x37, 0x31, 0x2a, 0x00, 0x00, 0x00, 0x40, 0x06, 0x00, 0x00, 0x0d, 0x00, 0x00, 0x00,
        0x50, 0x6c, 0x61, 0x79, 0x65, 0x72, 0x73, 0x2f, 0x61, 0x2e, 0x70, 0x6c, 0x72, 0xcb, 0x48,
        0xcd, 0xc9, 0xc9, 0x57, 0x48, 0x49, 0x4d, 0xcb, 0x49, 0x2c, 0x49, 0x4d, 0x51, 0x28, 0x4e,
        0x2c, 0x4b, 0x55, 0x48, 0x49, 0x2c, 0x49, 0x54, 0xc8, 0x18, 0x95, 0x18, 0x95, 0x18, 0x95,
        0x18, 0x95, 0x18, 0x95, 0x18, 0x95, 0xc0, 0x2d, 0x01, 0x00, 0x50, 0x4b, 0x03, 0x04, 0x14,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x21, 0x00, 0xf5, 0x25, 0x48, 0x84, 0x0c, 0x00,
        0x00, 0x00, 0x0c, 0x00, 0x00, 0x00, 0x0c, 0x00, 0x00, 0x00, 0x57, 0x6f, 0x72, 0x6c, 0x64,
        0x73, 0x2f, 0x62, 0x2e, 0x77, 0x6c, 0x64, 0x73, 0x74, 0x6f, 0x72, 0x65, 0x64, 0x20, 0x77,
        0x6f, 0x72, 0x6c, 0x64, 0x50, 0x4b, 0x01, 0x02, 0x14, 0x03, 0x14, 0x00, 0x00, 0x00, 0x08,
        0x00, 0x00, 0x00, 0x21, 0x00, 0x01, 0x2a, 0x37, 0x31, 0x2a, 0x00, 0x00, 0x00, 0x40, 0x06,
        0x00, 0x00, 0x0d, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x80,
        0x01, 0x00, 0x00, 0x00, 0x00, 0x50, 0x6c, 0x61, 0x79, 0x65, 0x72, 0x73, 0x2f, 0x61, 0x2e,
        0x70, 0x6c, 0x72, 0x50, 0x4b, 0x01, 0x02, 0x14, 0x03, 0x14, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x21, 0x00, 0xf5, 0x25, 0x48, 0x84, 0x0c, 0x00, 0x00, 0x00, 0x0c, 0x00, 0x00,
        0x00, 0x0c, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x80, 0x01,
        0x55, 0x00, 0x00, 0x00, 0x57, 0x6f, 0x72, 0x6c, 0x64, 0x73, 0x2f, 0x62, 0x2e, 0x77, 0x6c,
        0x64, 0x50, 0x4b, 0x05, 0x06, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x02, 0x00, 0x75, 0x00,
        0x00, 0x00, 0x8b, 0x00, 0x00, 0x00, 0x00, 0x00,
    ];

    #[cfg(any(target_os = "android", feature = "host-zlib"))]
    #[test]
    fn extracts_deflated_and_stored_entries_and_rejects_bad_streams() {
        let root = temp_dir("deflate");
        let archive = root.join("mixed.zip");
        fs::write(&archive, DEFLATED_FIXTURE).unwrap();
        let limits = ZipLimits::default();
        let listed = list_entries(&archive, &limits).unwrap();
        assert_eq!(listed.len(), 2);
        assert_eq!(listed[0].name, "Players/a.plr");
        assert_eq!(listed[0].method, 8);
        assert_eq!(listed[1].name, "Worlds/b.wld");
        assert_eq!(listed[1].method, 0);
        let read = read_entries(
            &archive,
            &["Players/a.plr".into(), "Worlds/b.wld".into()],
            1024 * 1024,
            1024 * 1024,
            1024 * 1024,
            1024 * 1024,
        )
        .unwrap();
        assert_eq!(
            read[0].as_deref(),
            Some(b"hello deflated save data ".repeat(64).as_slice())
        );
        assert_eq!(read[1].as_deref(), Some(&b"stored world"[..]));
        let output = root.join("out");
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        let summary = match extract_archive(
            &archive,
            Some(&output),
            None,
            true,
            true,
            &limits,
            &mut progress,
        )
        .unwrap()
        {
            ExtractOutcome::Completed(summary) => summary,
            ExtractOutcome::Cancelled => panic!("cancelled unexpectedly"),
        };
        assert_eq!(summary.entries, 2);
        assert_eq!(summary.files, 2);
        assert_eq!(
            fs::read(output.join("Players/a.plr")).unwrap(),
            b"hello deflated save data ".repeat(64)
        );
        assert_eq!(
            fs::read(output.join("Worlds/b.wld")).unwrap(),
            b"stored world"
        );

        let mut broken = DEFLATED_FIXTURE.to_vec();
        broken[50] ^= 0xff;
        fs::write(&archive, &broken).unwrap();
        let bad_output = root.join("bad");
        assert!(extract_archive(
            &archive,
            Some(&bad_output),
            None,
            true,
            true,
            &limits,
            &mut progress
        )
        .is_err());
        assert!(!bad_output.join("Players/a.plr").exists());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn writes_deflated_and_stored_file_lists_and_rejects_bad_inputs_before_creating() {
        let root = temp_dir("write-files");
        let src_a = root.join("a.tsv");
        let src_b = root.join("b.bin");
        let src_empty = root.join("empty.jsonl");
        fs::write(&src_a, "hello\tworld\n".repeat(500)).unwrap();
        fs::write(
            &src_b,
            (0..4096).map(|i| (i % 251) as u8).collect::<Vec<_>>(),
        )
        .unwrap();
        fs::write(&src_empty, b"").unwrap();
        let archive = root.join("out.zip");
        let limits = ZipLimits {
            max_file_bytes: 16 * 1024 * 1024,
            ..ZipLimits::default()
        };
        let files = vec![
            ("dictionaries/terms.tsv".to_string(), src_a.clone()),
            ("manifest.json".to_string(), src_b.clone()),
            (
                "corrections/translations.jsonl".to_string(),
                src_empty.clone(),
            ),
        ];
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        let outcome =
            write_files_archive(&archive, &files, true, true, &limits, &mut progress).unwrap();
        assert!(matches!(outcome, ExtractOutcome::Completed(_)));
        let listed = list_entries(&archive, &limits).unwrap();
        assert_eq!(listed.len(), 3);
        if deflate_write_available() {
            assert!(listed.iter().all(|e| e.method == 8));
        } else {
            assert!(listed.iter().all(|e| e.method == 0));
        }
        let read = read_entries(
            &archive,
            &[
                "dictionaries/terms.tsv".into(),
                "manifest.json".into(),
                "corrections/translations.jsonl".into(),
            ],
            1024 * 1024,
            16 * 1024 * 1024,
            16 * 1024 * 1024,
            16 * 1024 * 1024,
        )
        .unwrap();
        assert_eq!(
            read[0].as_deref(),
            Some("hello\tworld\n".repeat(500).as_bytes())
        );
        assert_eq!(read[2].as_deref(), Some(&b""[..]));
        let extract_out = root.join("extracted");
        assert!(matches!(
            extract_archive(
                &archive,
                Some(&extract_out),
                None,
                false,
                false,
                &limits,
                &mut progress
            )
            .unwrap(),
            ExtractOutcome::Completed(_)
        ));
        assert_eq!(
            fs::read(extract_out.join("dictionaries/terms.tsv")).unwrap(),
            b"hello\tworld\n".repeat(500)
        );

        for bad_files in [
            vec![
                ("a.txt".to_string(), src_a.clone()),
                ("A.TXT".to_string(), src_a.clone()),
            ],
            vec![("../bad.txt".to_string(), src_a.clone())],
            vec![
                ("ok".to_string(), src_a.clone()),
                ("ok/bad".to_string(), src_a.clone()),
            ],
            vec![("empty_dir".to_string(), root.clone())],
        ] {
            let bad_out = root.join("bad-out.zip");
            assert!(
                write_files_archive(&bad_out, &bad_files, false, true, &limits, &mut progress)
                    .is_err()
            );
            assert!(!bad_out.exists());
        }
        if deflate_write_available() {
            let mut cancel = |_: &str, _: usize, _: usize| Ok(false);
            assert!(matches!(
                write_files_archive(
                    &archive.with_extension("cancel.zip"),
                    &files,
                    false,
                    true,
                    &limits,
                    &mut cancel
                )
                .unwrap(),
                ExtractOutcome::Cancelled
            ));
            assert!(!archive.with_extension("cancel.zip").exists());
        }
        let links_root = root.join("links");
        fs::create_dir_all(&links_root).unwrap();
        std::os::unix::fs::symlink(&src_a, links_root.join("link.tsv")).unwrap();
        assert!(write_files_archive(
            &root.join("link-out.zip"),
            &[("link.tsv".to_string(), links_root.join("link.tsv"))],
            false,
            true,
            &limits,
            &mut progress
        )
        .is_err());
        assert!(!root.join("link-out.zip").exists());
        fs::remove_dir_all(root).unwrap();
    }

    #[cfg(any(target_os = "android", feature = "host-zlib"))]
    #[test]
    fn accepts_deflated_empty_directory_entries() {
        let root = temp_dir("deflated-dir");
        let archive = root.join("dir.zip");
        // Raw deflate of zero bytes is 0x03 0x00 (method 8, compressed=2, uncompressed=0, crc=0).
        let name = b"Players/";
        let mut data = Vec::new();
        data.extend_from_slice(&LOCAL_SIGNATURE);
        data.extend_from_slice(&20u16.to_le_bytes());
        data.extend_from_slice(&UTF8_FLAG.to_le_bytes());
        data.extend_from_slice(&8u16.to_le_bytes());
        data.extend_from_slice(&[0u8; 4]);
        data.extend_from_slice(&0u32.to_le_bytes());
        data.extend_from_slice(&2u32.to_le_bytes());
        data.extend_from_slice(&0u32.to_le_bytes());
        data.extend_from_slice(&(name.len() as u16).to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(name);
        data.extend_from_slice(&[0x03, 0x00]);
        let cd_offset = data.len() as u32;
        data.extend_from_slice(&CENTRAL_SIGNATURE);
        data.extend_from_slice(&0x0314u16.to_le_bytes());
        data.extend_from_slice(&20u16.to_le_bytes());
        data.extend_from_slice(&UTF8_FLAG.to_le_bytes());
        data.extend_from_slice(&8u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u32.to_le_bytes());
        data.extend_from_slice(&2u32.to_le_bytes());
        data.extend_from_slice(&0u32.to_le_bytes());
        data.extend_from_slice(&(name.len() as u16).to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0x41ed0000u32.to_le_bytes());
        data.extend_from_slice(&0u32.to_le_bytes());
        data.extend_from_slice(name);
        let cd_size = data.len() as u32 - cd_offset;
        data.extend_from_slice(&EOCD_SIGNATURE);
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        data.extend_from_slice(&1u16.to_le_bytes());
        data.extend_from_slice(&1u16.to_le_bytes());
        data.extend_from_slice(&cd_size.to_le_bytes());
        data.extend_from_slice(&cd_offset.to_le_bytes());
        data.extend_from_slice(&0u16.to_le_bytes());
        fs::write(&archive, &data).unwrap();
        let limits = ZipLimits::default();
        let listed = list_entries(&archive, &limits).unwrap();
        assert_eq!(listed.len(), 1);
        assert!(listed[0].directory);
        assert_eq!(listed[0].compressed, 2);
        let out = root.join("out");
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        assert!(matches!(
            extract_archive(
                &archive,
                Some(&out),
                None,
                false,
                false,
                &limits,
                &mut progress
            )
            .unwrap(),
            ExtractOutcome::Completed(_)
        ));
        assert!(out.join("Players").is_dir());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn rejects_truncated_oversized_and_limit_exceeding_archives() {
        let root = temp_dir("limits");
        let archive = root.join("archive.zip");
        let valid = stored_zip(&[("Players/a.plr", b"hello", 0x8000)]);
        fs::write(&archive, &valid).unwrap();
        for truncated in [&valid[..10], &valid[..valid.len() - 1]] {
            fs::write(&archive, truncated).unwrap();
            assert!(list_entries(&archive, &ZipLimits::default()).is_err());
            let mut progress = |_: &str, _: usize, _: usize| Ok(true);
            assert!(extract_archive(
                &archive,
                None,
                None,
                false,
                false,
                &ZipLimits::default(),
                &mut progress
            )
            .is_err());
        }
        fs::write(&archive, &valid).unwrap();
        let defaults = ZipLimits::default();
        for limits in [
            ZipLimits {
                max_archive_bytes: 20,
                ..defaults
            },
            ZipLimits {
                max_total_bytes: 4,
                ..defaults
            },
            ZipLimits {
                max_file_bytes: 4,
                ..defaults
            },
            ZipLimits {
                max_entries: 0,
                ..defaults
            },
            ZipLimits {
                max_name_bytes: 4,
                ..defaults
            },
            ZipLimits {
                max_depth: 0,
                ..defaults
            },
        ] {
            assert!(list_entries(&archive, &limits).is_err());
        }
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        assert!(extract_archive(
            &archive,
            None,
            None,
            false,
            false,
            &ZipLimits {
                max_total_bytes: 4,
                ..defaults
            },
            &mut progress
        )
        .is_err());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn write_tree_rejects_links_and_removes_partial_archives() {
        let root = temp_dir("write-reject");
        let source = root.join("data");
        fs::create_dir_all(source.join("Players")).unwrap();
        fs::write(source.join("Players/a.plr"), b"player").unwrap();
        let archive = root.join("backup.zip");
        let limits = ZipLimits::default();
        let mut progress = |_: &str, _: usize, _: usize| Ok(true);
        let mut cancel = |_: &str, _: usize, _: usize| Ok(false);
        assert!(matches!(
            write_tree_archive(
                &source,
                &archive,
                &["Players".into()],
                true,
                &limits,
                &mut cancel
            )
            .unwrap(),
            ExtractOutcome::Cancelled
        ));
        assert!(!archive.exists());

        let outside = root.join("outside.txt");
        fs::write(&outside, b"outside").unwrap();
        std::os::unix::fs::symlink(&outside, source.join("Players/link")).unwrap();
        assert!(write_tree_archive(
            &source,
            &archive,
            &["Players".into()],
            true,
            &limits,
            &mut progress
        )
        .is_err());
        assert!(!archive.exists());
        fs::remove_dir_all(root).unwrap();
    }
}
