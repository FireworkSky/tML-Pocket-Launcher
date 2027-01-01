use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

use crate::{crc32_update, require, ConvResult};

const EOCD_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x05, 0x06];
const ZIP64_LOCATOR_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x06, 0x07];
const ZIP64_EOCD_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x06, 0x06];
const CENTRAL_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x01, 0x02];
const LOCAL_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x03, 0x04];
const MAX_CENTRAL_DIRECTORY_BYTES: u64 = 64 * 1024 * 1024;
const IO_CHUNK: usize = 256 * 1024;

#[derive(Clone, Copy)]
struct ZipEntry {
    method: u16,
    crc: u32,
    compressed: u64,
    uncompressed: u64,
    local_offset: u64,
}

pub enum ExtractStatus {
    Missing,
    Extracted,
    Cancelled,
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

fn read_exact_at(file: &mut File, offset: u64, buffer: &mut [u8]) -> ConvResult<()> {
    file.seek(SeekFrom::Start(offset))
        .map_err(|_| "Unable to seek archive".to_string())?;
    file.read_exact(buffer)
        .map_err(|_| "Unable to read archive".to_string())?;
    Ok(())
}

struct Directory {
    offset: u64,
    size: u64,
    entries: u64,
}

fn find_directory(file: &mut File, file_len: u64) -> ConvResult<Directory> {
    require(file_len >= 22, "Invalid ZIP archive")?;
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
        require(
            disk == 0 && cd_disk == 0 && entries_disk == entries,
            "Multi-disk ZIP archives are unsupported",
        )?;
        return Ok(Directory {
            offset,
            size,
            entries,
        });
    }
    let eocd_absolute = tail_start + position as u64;
    require(eocd_absolute >= 20, "Invalid ZIP64 archive")?;
    let mut locator = [0u8; 20];
    read_exact_at(file, eocd_absolute - 20, &mut locator)?;
    require(
        locator[0..4] == ZIP64_LOCATOR_SIGNATURE
            && read_u32(&locator, 4) == 0
            && read_u32(&locator, 16) == 1,
        "Invalid ZIP64 locator",
    )?;
    let zip64_offset = read_u64(&locator, 8);
    let mut record = [0u8; 56];
    read_exact_at(file, zip64_offset, &mut record)?;
    require(
        record[0..4] == ZIP64_EOCD_SIGNATURE
            && read_u64(&record, 4) >= 44
            && read_u32(&record, 16) == 0
            && read_u32(&record, 20) == 0,
        "Invalid ZIP64 directory",
    )?;
    Ok(Directory {
        offset: read_u64(&record, 48),
        size: read_u64(&record, 40),
        entries: read_u64(&record, 32),
    })
}

fn parse_entry_extra(
    extra: &[u8],
    method: u16,
    crc: u32,
    mut uncompressed: u64,
    mut compressed: u64,
    mut local_offset: u64,
    disk: u16,
) -> ConvResult<ZipEntry> {
    let need_uncompressed = uncompressed == 0xffff_ffff;
    let need_compressed = compressed == 0xffff_ffff;
    let need_offset = local_offset == 0xffff_ffff;
    let need_disk = disk == 0xffff;
    require(
        !need_disk && disk == 0,
        "Multi-disk ZIP entry is unsupported",
    )?;
    if need_uncompressed || need_compressed || need_offset {
        let mut position = 0usize;
        let mut found = false;
        while position + 4 <= extra.len() {
            let id = read_u16(extra, position);
            let size = read_u16(extra, position + 2) as usize;
            position += 4;
            require(position + size <= extra.len(), "Invalid ZIP extra field")?;
            if id == 0x0001 && !found {
                let data = &extra[position..position + size];
                let mut cursor = 0usize;
                if need_uncompressed {
                    require(cursor + 8 <= data.len(), "Invalid ZIP64 extra field")?;
                    uncompressed = read_u64(data, cursor);
                    cursor += 8;
                }
                if need_compressed {
                    require(cursor + 8 <= data.len(), "Invalid ZIP64 extra field")?;
                    compressed = read_u64(data, cursor);
                    cursor += 8;
                }
                if need_offset {
                    require(cursor + 8 <= data.len(), "Invalid ZIP64 extra field")?;
                    local_offset = read_u64(data, cursor);
                }
                found = true;
            }
            position += size;
        }
        require(
            found
                && uncompressed != 0xffff_ffff
                && compressed != 0xffff_ffff
                && local_offset != 0xffff_ffff,
            "Invalid ZIP64 extra field",
        )?;
    }
    Ok(ZipEntry {
        method,
        crc,
        compressed,
        uncompressed,
        local_offset,
    })
}

fn find_entry(
    file: &mut File,
    file_len: u64,
    directory: &Directory,
    name: &str,
) -> ConvResult<Option<ZipEntry>> {
    require(
        directory.size <= MAX_CENTRAL_DIRECTORY_BYTES
            && directory.offset <= file_len
            && directory.size <= file_len - directory.offset
            && directory.entries <= 1_000_000,
        "Invalid ZIP directory",
    )?;
    let mut data = vec![0u8; directory.size as usize];
    read_exact_at(file, directory.offset, &mut data)?;
    let mut position = 0usize;
    for _ in 0..directory.entries {
        require(position + 46 <= data.len(), "Truncated ZIP directory")?;
        require(
            data[position..position + 4] == CENTRAL_SIGNATURE,
            "Invalid ZIP directory entry",
        )?;
        let method = read_u16(&data, position + 10);
        let crc = read_u32(&data, position + 16);
        let compressed32 = read_u32(&data, position + 20) as u64;
        let uncompressed32 = read_u32(&data, position + 24) as u64;
        let name_length = read_u16(&data, position + 28) as usize;
        let extra_length = read_u16(&data, position + 30) as usize;
        let comment_length = read_u16(&data, position + 32) as usize;
        let disk = read_u16(&data, position + 34);
        let local32 = read_u32(&data, position + 42) as u64;
        let entry_size = 46usize
            .checked_add(name_length)
            .and_then(|value| value.checked_add(extra_length))
            .and_then(|value| value.checked_add(comment_length))
            .ok_or_else(|| "Invalid ZIP directory entry".to_string())?;
        require(
            position + entry_size <= data.len(),
            "Truncated ZIP directory entry",
        )?;
        let entry_name = &data[position + 46..position + 46 + name_length];
        if entry_name == name.as_bytes() {
            let extra =
                &data[position + 46 + name_length..position + 46 + name_length + extra_length];
            let entry = parse_entry_extra(
                extra,
                method,
                crc,
                uncompressed32,
                compressed32,
                local32,
                disk,
            )?;
            return Ok(Some(entry));
        }
        position += entry_size;
    }
    Ok(None)
}

fn open_output(destination: &Path) -> ConvResult<File> {
    if let Some(parent) = destination.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .map_err(|_| "Unable to create archive output directory".to_string())?;
        }
    }
    File::create(destination).map_err(|_| "Unable to create extracted asset".to_string())
}

fn extract_stored(
    archive: &mut File,
    data_offset: u64,
    entry: &ZipEntry,
    output: &mut File,
    progress: &mut dyn FnMut() -> ConvResult<bool>,
) -> ConvResult<bool> {
    require(
        entry.compressed == entry.uncompressed,
        "Invalid stored ZIP entry",
    )?;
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
    require(crc == entry.crc, "ZIP entry checksum mismatch")?;
    Ok(true)
}

#[cfg(target_os = "android")]
mod deflate {
    use std::ffi::c_void;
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

    #[cfg(all(target_pointer_width = "64", unix))]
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

    pub fn extract_deflated(
        archive: &mut File,
        data_offset: u64,
        entry: &ZipEntry,
        output: &mut File,
        progress: &mut dyn FnMut() -> ConvResult<bool>,
    ) -> ConvResult<bool> {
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
        require(initialized == Z_OK, "Unable to initialize ZIP inflater")?;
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
                require(
                    total_out <= entry.uncompressed,
                    "ZIP entry exceeds its declared size",
                )?;
                crc = crc32_update(crc, &output_buffer[..produced]);
                output
                    .write_all(&output_buffer[..produced])
                    .map_err(|_| "Unable to write extracted asset".to_string())?;
                if !progress()? {
                    return Ok(false);
                }
            }
            if status == Z_STREAM_END {
                require(
                    guard.stream.avail_in == 0 && remaining_compressed == 0,
                    "ZIP entry has trailing compressed data",
                )?;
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
        require(total_out == entry.uncompressed, "Incomplete ZIP entry")?;
        require(crc == entry.crc, "ZIP entry checksum mismatch")?;
        Ok(true)
    }
}

#[cfg(not(target_os = "android"))]
mod deflate {
    use super::*;

    pub fn extract_deflated(
        _archive: &mut File,
        _data_offset: u64,
        _entry: &ZipEntry,
        _output: &mut File,
        _progress: &mut dyn FnMut() -> ConvResult<bool>,
    ) -> ConvResult<bool> {
        Err("ZIP deflate is unavailable on this host".to_string())
    }
}

pub fn extract_zip_entry(
    archive_path: &Path,
    entry_name: &str,
    destination: &Path,
    max_bytes: u64,
    progress: &mut dyn FnMut() -> ConvResult<bool>,
) -> ConvResult<ExtractStatus> {
    let result = (|| -> ConvResult<ExtractStatus> {
        let metadata =
            fs::symlink_metadata(archive_path).map_err(|_| "Archive is missing".to_string())?;
        require(
            metadata.file_type().is_file(),
            "Archive is not a regular file",
        )?;
        let file_len = metadata.len();
        let mut archive =
            File::open(archive_path).map_err(|_| "Unable to open archive".to_string())?;
        let directory = find_directory(&mut archive, file_len)?;
        let Some(entry) = find_entry(&mut archive, file_len, &directory, entry_name)? else {
            return Ok(ExtractStatus::Missing);
        };
        require(
            entry.uncompressed >= 1
                && entry.uncompressed <= max_bytes
                && entry.compressed <= file_len,
            "Invalid Unity asset size",
        )?;
        let mut local = [0u8; 30];
        read_exact_at(&mut archive, entry.local_offset, &mut local)?;
        require(local[0..4] == LOCAL_SIGNATURE, "Invalid ZIP local header")?;
        let name_length = read_u16(&local, 26) as u64;
        let extra_length = read_u16(&local, 28) as u64;
        let data_offset = entry
            .local_offset
            .checked_add(30)
            .and_then(|value| value.checked_add(name_length))
            .and_then(|value| value.checked_add(extra_length))
            .ok_or_else(|| "Invalid ZIP local header".to_string())?;
        require(
            data_offset <= file_len && entry.compressed <= file_len - data_offset,
            "Truncated ZIP entry",
        )?;
        if !progress()? {
            return Ok(ExtractStatus::Cancelled);
        }
        let mut output = open_output(destination)?;
        let completed = match entry.method {
            0 => extract_stored(&mut archive, data_offset, &entry, &mut output, progress)?,
            8 => {
                deflate::extract_deflated(&mut archive, data_offset, &entry, &mut output, progress)?
            }
            _ => return Err("Unsupported ZIP compression method".to_string()),
        };
        if !completed {
            return Ok(ExtractStatus::Cancelled);
        }
        output
            .flush()
            .map_err(|_| "Unable to flush extracted asset".to_string())?;
        Ok(ExtractStatus::Extracted)
    })();
    if !matches!(result, Ok(ExtractStatus::Extracted)) {
        let _ = fs::remove_file(destination);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_missing_archive() {
        let result = extract_zip_entry(
            Path::new("/tmp/tml-no-such-archive.zip"),
            "entry",
            Path::new("/tmp/tml-no-such-output"),
            1024,
            &mut || Ok(true),
        );
        assert!(result.is_err());
    }

    #[test]
    fn crc32_update_matches_single_pass() {
        let data = b"Terraria mobile asset";
        assert_eq!(
            crc32_update(crc32_update(0, &data[..8]), &data[8..]),
            crate::crc32_bytes(data)
        );
    }
}
