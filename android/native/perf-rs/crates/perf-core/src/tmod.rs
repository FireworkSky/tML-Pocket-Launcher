//! TMOD metadata and icon reader. Pure Rust with a raw-DEFLATE shim supplied by libmain.

use std::ffi::{c_char, c_int, CStr};
use std::fs::File;
use std::io::{BufReader, Read, Seek, SeekFrom};

const MAX_STRING_BYTES: usize = 262_144;
const MAX_ICON_BYTES: usize = 512 * 1024;
const MAX_INFO_BYTES: usize = 1024 * 1024;
const MAX_TABLE_ENTRIES: i32 = 100_000;

const ICON_NAMES: [&str; 9] = [
    "icon_workshop.gif",
    "icon.gif",
    "icon_small.gif",
    "icon_workshop.webp",
    "icon.webp",
    "icon_small.webp",
    "icon_workshop.png",
    "icon.png",
    "icon_small.png",
];

extern "C" {
    fn tml_inflate_raw(
        input: *const u8,
        input_len: c_int,
        output: *mut u8,
        output_capacity: c_int,
        output_len: *mut c_int,
    ) -> c_int;
}

pub struct TmodMetadata {
    pub name: String,
    pub version: String,
    pub loader_version: String,
    pub title: String,
    pub author: String,
    pub description: String,
    pub side: u8,
    pub size: u64,
    pub dependencies: Vec<String>,
    pub optional_dependencies: Vec<String>,
}

pub struct TmodIcon {
    pub id: String,
    pub mime: String,
    pub bytes: Vec<u8>,
}

fn put_u32(out: &mut Vec<u8>, value: u32) {
    out.extend_from_slice(&value.to_le_bytes());
}

fn put_str(out: &mut Vec<u8>, value: &str) {
    put_u32(out, value.len() as u32);
    out.extend_from_slice(value.as_bytes());
}

fn encode_error(message: &str) -> Vec<u8> {
    let mut out = vec![1u8];
    put_str(&mut out, message);
    out
}

fn encode_metadata(meta: &TmodMetadata) -> Vec<u8> {
    let mut out = vec![0u8];
    put_str(&mut out, &meta.name);
    put_str(&mut out, &meta.version);
    put_str(&mut out, &meta.loader_version);
    put_str(&mut out, &meta.title);
    put_str(&mut out, &meta.author);
    put_str(&mut out, &meta.description);
    out.push(meta.side);
    out.extend_from_slice(&meta.size.to_le_bytes());
    put_u32(&mut out, meta.dependencies.len() as u32);
    for item in &meta.dependencies {
        put_str(&mut out, item);
    }
    put_u32(&mut out, meta.optional_dependencies.len() as u32);
    for item in &meta.optional_dependencies {
        put_str(&mut out, item);
    }
    out
}

fn encode_name(name: &str) -> Vec<u8> {
    let mut out = vec![0u8];
    put_str(&mut out, name);
    out
}

fn encode_icon(icon: &TmodIcon) -> Vec<u8> {
    let mut out = vec![0u8];
    put_str(&mut out, &icon.id);
    put_str(&mut out, &icon.mime);
    put_u32(&mut out, icon.bytes.len() as u32);
    out.extend_from_slice(&icon.bytes);
    out
}

fn encode_none() -> Vec<u8> {
    vec![2u8]
}

struct Reader<R: Read + Seek> {
    inner: R,
    file_len: u64,
}

impl<R: Read + Seek> Reader<R> {
    fn new(inner: R) -> Result<Self, String> {
        let mut inner = inner;
        let file_len = inner
            .seek(SeekFrom::End(0))
            .map_err(|error| format!("Could not inspect the mod file: {error}"))?;
        inner
            .seek(SeekFrom::Start(0))
            .map_err(|error| format!("Could not inspect the mod file: {error}"))?;
        Ok(Self { inner, file_len })
    }

    fn position(&mut self) -> Result<u64, String> {
        self.inner
            .stream_position()
            .map_err(|error| format!("Could not read the mod file: {error}"))
    }

    fn seek(&mut self, position: u64) -> Result<(), String> {
        self.inner
            .seek(SeekFrom::Start(position))
            .map(|_| ())
            .map_err(|error| format!("Could not seek in the mod file: {error}"))
    }

    fn read_exact(&mut self, buffer: &mut [u8]) -> Result<(), String> {
        self.inner
            .read_exact(buffer)
            .map_err(|error| format!("The mod file has an incorrect length or is damaged: {error}"))
    }

    fn read_u8(&mut self) -> Result<u8, String> {
        let mut byte = [0u8; 1];
        self.read_exact(&mut byte)?;
        Ok(byte[0])
    }

    fn read_i32_le(&mut self) -> Result<i32, String> {
        let mut bytes = [0u8; 4];
        self.read_exact(&mut bytes)?;
        Ok(i32::from_le_bytes(bytes))
    }

    fn read_string_bytes(&mut self) -> Result<Vec<u8>, String> {
        let mut size = 0usize;
        let mut shift = 0u32;
        loop {
            let next = self.read_u8()? as u32;
            if shift >= 28 && (next & 0x7f) > 7 {
                return Err("Invalid string length in the mod.".to_string());
            }
            size |= ((next & 0x7f) as usize) << shift;
            if next & 0x80 == 0 {
                break;
            }
            shift += 7;
            if shift > 28 {
                return Err("Invalid string length in the mod.".to_string());
            }
        }
        if size > MAX_STRING_BYTES {
            return Err("A string in the mod is too long.".to_string());
        }
        let mut bytes = vec![0u8; size];
        if size > 0 {
            self.read_exact(&mut bytes)?;
        }
        Ok(bytes)
    }

    fn read_string(&mut self) -> Result<String, String> {
        let bytes = self.read_string_bytes()?;
        String::from_utf8(bytes).map_err(|_| "A string in the mod is not valid UTF-8.".to_string())
    }

    fn read_string_length(&mut self) -> Result<usize, String> {
        let mut size = 0usize;
        let mut shift = 0u32;
        loop {
            let next = self.read_u8()? as u32;
            if shift >= 28 && (next & 0x7f) > 7 {
                return Err("Invalid string length in the mod.".to_string());
            }
            size |= ((next & 0x7f) as usize) << shift;
            if next & 0x80 == 0 {
                break;
            }
            shift += 7;
            if shift > 28 {
                return Err("Invalid string length in the mod.".to_string());
            }
        }
        if size > MAX_STRING_BYTES {
            return Err("A string in the mod is too long.".to_string());
        }
        Ok(size)
    }

    fn read_path_is_info(&mut self) -> Result<bool, String> {
        let size = self.read_string_length()?;
        if size == 4 {
            let mut bytes = [0u8; 4];
            self.read_exact(&mut bytes)?;
            Ok(&bytes == b"Info")
        } else {
            self.skip_bytes(size as u64)?;
            Ok(false)
        }
    }

    fn skip_bytes(&mut self, mut count: u64) -> Result<(), String> {
        let mut buffer = [0u8; 8192];
        while count > 0 {
            let take = (count as usize).min(buffer.len());
            self.read_exact(&mut buffer[..take])?;
            count -= take as u64;
        }
        Ok(())
    }
}

fn read_magic_and_loader<R: Read + Seek>(reader: &mut Reader<R>) -> Result<String, String> {
    let mut magic = [0u8; 4];
    reader.read_exact(&mut magic)?;
    if &magic != b"TMOD" {
        return Err("Invalid mod format.".to_string());
    }
    reader.read_string()
}

fn read_header<R: Read + Seek>(
    reader: &mut Reader<R>,
) -> Result<(String, [u8; 20], u64, i64), String> {
    let loader = read_magic_and_loader(reader)?;
    let mut hash = [0u8; 20];
    reader.read_exact(&mut hash)?;
    reader.skip_bytes(256)?;
    let length = reader.read_i32_le()?;
    let hash_start = reader.position()?;
    if length < 0 || reader.file_len.saturating_sub(hash_start) != length as u64 {
        return Err("The mod file has an incorrect length or is damaged.".to_string());
    }
    Ok((loader, hash, hash_start, length as i64))
}

fn inflate_expected(raw: &[u8], expected: usize, error: &str) -> Result<Vec<u8>, String> {
    if raw.len() == expected {
        return Ok(raw.to_vec());
    }
    let mut out = vec![0u8; expected + 1];
    let mut out_len = 0i32;
    let rc = unsafe {
        tml_inflate_raw(
            raw.as_ptr(),
            raw.len() as c_int,
            out.as_mut_ptr(),
            out.len() as c_int,
            &mut out_len,
        )
    };
    if rc != 0 || out_len as usize != expected {
        return Err(error.to_string());
    }
    out.truncate(expected);
    Ok(out)
}

fn decode_info(raw: &[u8], expected: usize) -> Result<Vec<u8>, String> {
    inflate_expected(
        raw,
        expected,
        "The extracted mod Info length does not match.",
    )
}

fn decode_icon(raw: &[u8], expected: usize) -> Result<Vec<u8>, String> {
    inflate_expected(
        raw,
        expected,
        "The extracted mod icon length does not match.",
    )
}

struct InfoReader<'a> {
    bytes: &'a [u8],
    position: usize,
}

impl<'a> InfoReader<'a> {
    fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, position: 0 }
    }

    fn read_u8(&mut self) -> Result<u8, String> {
        if self.position >= self.bytes.len() {
            return Err("The mod Info entry is truncated.".to_string());
        }
        let byte = self.bytes[self.position];
        self.position += 1;
        Ok(byte)
    }

    fn read_string(&mut self) -> Result<String, String> {
        let mut size = 0usize;
        let mut shift = 0u32;
        loop {
            let next = self.read_u8()? as u32;
            if shift >= 28 && (next & 0x7f) > 7 {
                return Err("Invalid string length in the mod.".to_string());
            }
            size |= ((next & 0x7f) as usize) << shift;
            if next & 0x80 == 0 {
                break;
            }
            shift += 7;
            if shift > 28 {
                return Err("Invalid string length in the mod.".to_string());
            }
        }
        if size > MAX_STRING_BYTES || self.position + size > self.bytes.len() {
            return Err("A string in the mod is too long.".to_string());
        }
        let text = String::from_utf8(self.bytes[self.position..self.position + size].to_vec())
            .map_err(|_| "A string in the mod is not valid UTF-8.".to_string())?;
        self.position += size;
        Ok(text)
    }
}

fn parse_info(
    info: &[u8],
    loader: String,
    name: String,
    version: String,
    size: u64,
) -> Result<TmodMetadata, String> {
    let mut reader = InfoReader::new(info);
    let mut title = name.clone();
    let mut author = String::new();
    let mut description = String::new();
    let mut side = 0u8;
    let mut deps = Vec::new();
    let mut optional_deps = Vec::new();
    loop {
        let tag = reader.read_string()?;
        if tag.is_empty() {
            break;
        }
        match tag.as_str() {
            "displayName" => title = reader.read_string()?,
            "author" => author = reader.read_string()?,
            "description" => description = reader.read_string()?,
            "side" => side = reader.read_u8()?,
            "dllReferences" | "modReferences" | "weakReferences" | "sortBefore" | "sortAfter" => {
                let mut entry = reader.read_string()?;
                let mut items = 0usize;
                while !entry.is_empty() {
                    items += 1;
                    if items > 4096 {
                        return Err("The mod dependency list is too long.".to_string());
                    }
                    if tag == "modReferences" {
                        deps.push(entry.clone());
                    } else if tag == "weakReferences" {
                        optional_deps.push(entry.clone());
                    }
                    entry = reader.read_string()?;
                }
            }
            "version" | "homepage" | "eacPath" | "buildVersion" | "modSource" => {
                reader.read_string()?;
            }
            "noCompile" | "!playableOnPreview" | "translationMod" | "!hideCode"
            | "!hideResources" | "includeSource" => {}
            _ => {
                return Err(format!(
                    "Unknown mod metadata field: {tag}. Update the launcher."
                ));
            }
        }
    }
    Ok(TmodMetadata {
        name,
        version,
        loader_version: loader,
        title,
        author,
        description,
        side,
        size,
        dependencies: deps,
        optional_dependencies: optional_deps,
    })
}

fn sha1(data: &[u8]) -> [u8; 20] {
    let mut h0: u32 = 0x67452301;
    let mut h1: u32 = 0xefcdab89;
    let mut h2: u32 = 0x98badcfe;
    let mut h3: u32 = 0x10325476;
    let mut h4: u32 = 0xc3d2e1f0;
    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut message = data.to_vec();
    message.push(0x80);
    while message.len() % 64 != 56 {
        message.push(0);
    }
    message.extend_from_slice(&bit_len.to_be_bytes());
    for chunk in message.chunks_exact(64) {
        let mut w = [0u32; 80];
        for (index, word) in w.iter_mut().take(16).enumerate() {
            *word = u32::from_be_bytes(chunk[index * 4..index * 4 + 4].try_into().unwrap());
        }
        for index in 16..80 {
            w[index] = (w[index - 3] ^ w[index - 8] ^ w[index - 14] ^ w[index - 16]).rotate_left(1);
        }
        let (mut a, mut b, mut c, mut d, mut e) = (h0, h1, h2, h3, h4);
        for (index, word) in w.iter().enumerate() {
            let (f, k) = match index {
                0..=19 => ((b & c) | ((!b) & d), 0x5a827999u32),
                20..=39 => (b ^ c ^ d, 0x6ed9eba1u32),
                40..=59 => ((b & c) | (b & d) | (c & d), 0x8f1bbcdcu32),
                _ => (b ^ c ^ d, 0xca62c1d6u32),
            };
            let temp = a
                .rotate_left(5)
                .wrapping_add(f)
                .wrapping_add(e)
                .wrapping_add(k)
                .wrapping_add(*word);
            e = d;
            d = c;
            c = b.rotate_left(30);
            b = a;
            a = temp;
        }
        h0 = h0.wrapping_add(a);
        h1 = h1.wrapping_add(b);
        h2 = h2.wrapping_add(c);
        h3 = h3.wrapping_add(d);
        h4 = h4.wrapping_add(e);
    }
    let mut out = [0u8; 20];
    out[0..4].copy_from_slice(&h0.to_be_bytes());
    out[4..8].copy_from_slice(&h1.to_be_bytes());
    out[8..12].copy_from_slice(&h2.to_be_bytes());
    out[12..16].copy_from_slice(&h3.to_be_bytes());
    out[16..20].copy_from_slice(&h4.to_be_bytes());
    out
}

fn verify_sha1<R: Read + Seek>(
    reader: &mut Reader<R>,
    hash_start: u64,
    expected: &[u8; 20],
) -> Result<(), String> {
    reader.seek(hash_start)?;
    let remaining = reader.file_len - hash_start;
    let mut bytes = Vec::with_capacity(remaining as usize);
    reader
        .inner
        .read_to_end(&mut bytes)
        .map_err(|error| format!("The mod failed SHA-1 verification: {error}"))?;
    if bytes.len() as u64 != remaining {
        return Err("The mod file has an incorrect length or is damaged.".to_string());
    }
    let actual = sha1(&bytes);
    if &actual != expected {
        return Err("The mod failed SHA-1 verification.".to_string());
    }
    Ok(())
}

pub fn read_name(path: &str) -> Result<String, String> {
    let file = File::open(path).map_err(|error| format!("Could not read the mod file: {error}"))?;
    let mut reader = Reader::new(BufReader::new(file))?;
    let file_len_before = reader.file_len;
    if file_len_before < 4 {
        return Err("The mod file has an incorrect length or is damaged.".to_string());
    }
    read_magic_and_loader(&mut reader)?;
    reader.skip_bytes(280)?;
    reader.read_string()
}

pub fn read_metadata(path: &str, verify_hash: bool) -> Result<TmodMetadata, String> {
    let file = File::open(path).map_err(|error| format!("Could not read the mod file: {error}"))?;
    let mut reader = Reader::new(BufReader::new(file))?;
    let (loader, hash, hash_start, length) = read_header(&mut reader)?;
    let name = reader.read_string()?;
    let version = reader.read_string()?;
    let count = reader.read_i32_le()?;
    if !(1..=MAX_TABLE_ENTRIES).contains(&count) {
        return Err("The mod file table exceeds the limit.".to_string());
    }
    let mut info: Option<(i32, i32, u64)> = None;
    let mut offset = 0u64;
    for _ in 0..count {
        let is_info = reader.read_path_is_info()?;
        let unpacked = reader.read_i32_le()?;
        let packed = reader.read_i32_le()?;
        if unpacked < 0 || packed < 0 {
            return Err("Invalid mod file length.".to_string());
        }
        if is_info {
            if info.is_some() {
                return Err("The mod must contain exactly one Info metadata entry.".to_string());
            }
            info = Some((unpacked, packed, offset));
        }
        offset = offset
            .checked_add(packed as u64)
            .ok_or_else(|| "The mod file table extends past the end of the file.".to_string())?;
        if offset > length as u64 {
            return Err("The mod file table extends past the end of the file.".to_string());
        }
    }
    let data_start = reader.position()?;
    if data_start + offset != reader.file_len {
        return Err("The mod data is incomplete.".to_string());
    }
    let Some((unpacked, packed, info_offset)) = info else {
        return Err("The mod must contain exactly one Info metadata entry.".to_string());
    };
    if unpacked as usize > MAX_INFO_BYTES || packed as usize > MAX_INFO_BYTES {
        return Err("Mod metadata is too large.".to_string());
    }
    if verify_hash {
        verify_sha1(&mut reader, hash_start, &hash)?;
    }
    reader.seek(data_start + info_offset)?;
    let mut raw = vec![0u8; packed as usize];
    if !raw.is_empty() {
        reader.read_exact(&mut raw)?;
    }
    let info_bytes = decode_info(&raw, unpacked as usize)?;
    parse_info(&info_bytes, loader, name, version, reader.file_len)
}

pub fn read_icon(path: &str, requested: &[String]) -> Result<Option<TmodIcon>, String> {
    let file = File::open(path).map_err(|error| format!("Could not read the mod file: {error}"))?;
    let mut reader = Reader::new(BufReader::new(file))?;
    let (_, _, _, length) = read_header(&mut reader)?;
    let id = reader.read_string()?;
    if !requested.iter().any(|item| item == &id) {
        return Ok(None);
    }
    let _version = reader.read_string()?;
    let count = reader.read_i32_le()?;
    if !(1..=MAX_TABLE_ENTRIES).contains(&count) {
        return Err("The mod file table exceeds the limit.".to_string());
    }
    let mut best: Option<(usize, i32, i32, u64)> = None;
    let mut offset = 0u64;
    for _ in 0..count {
        let name_len = reader.read_string_length()?;
        if name_len <= 64 {
            let mut name_bytes = vec![0u8; name_len];
            if name_len > 0 {
                reader.read_exact(&mut name_bytes)?;
            }
            if let Ok(name_text) = std::str::from_utf8(&name_bytes) {
                if let Some(priority) = ICON_NAMES
                    .iter()
                    .position(|candidate| candidate.eq_ignore_ascii_case(name_text))
                {
                    let unpacked = reader.read_i32_le()?;
                    let packed = reader.read_i32_le()?;
                    if unpacked < 0 || packed < 0 {
                        return Err("Invalid mod file length.".to_string());
                    }
                    if unpacked > 0
                        && unpacked as usize <= MAX_ICON_BYTES
                        && packed > 0
                        && packed as usize <= MAX_ICON_BYTES
                        && best.map_or(true, |(current, _, _, _)| priority < current)
                    {
                        best = Some((priority, unpacked, packed, offset));
                    }
                    offset = offset.checked_add(packed as u64).ok_or_else(|| {
                        "The mod file table extends past the end of the file.".to_string()
                    })?;
                    if offset > length as u64 {
                        return Err(
                            "The mod file table extends past the end of the file.".to_string()
                        );
                    }
                    continue;
                }
            }
        } else {
            reader.skip_bytes(name_len as u64)?;
        }
        let unpacked = reader.read_i32_le()?;
        let packed = reader.read_i32_le()?;
        if unpacked < 0 || packed < 0 {
            return Err("Invalid mod file length.".to_string());
        }
        offset = offset
            .checked_add(packed as u64)
            .ok_or_else(|| "The mod file table extends past the end of the file.".to_string())?;
        if offset > length as u64 {
            return Err("The mod file table extends past the end of the file.".to_string());
        }
    }
    let data_start = reader.position()?;
    if data_start + offset != reader.file_len {
        return Err("The mod data is incomplete.".to_string());
    }
    let Some((_, unpacked, packed, icon_offset)) = best else {
        return Ok(None);
    };
    reader.seek(data_start + icon_offset)?;
    let mut raw = vec![0u8; packed as usize];
    if !raw.is_empty() {
        reader.read_exact(&mut raw)?;
    }
    let bytes = decode_icon(&raw, unpacked as usize)?;
    let mime = if bytes.starts_with(b"GIF8") {
        "image/gif"
    } else if bytes.len() >= 12 && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.starts_with(&[0x89, 0x50, 0x4e, 0x47]) {
        "image/png"
    } else {
        return Ok(None);
    };
    Ok(Some(TmodIcon {
        id,
        mime: mime.to_string(),
        bytes,
    }))
}

fn bytes_result(data: Vec<u8>, out_len: *mut u32) -> *mut u8 {
    let boxed = data.into_boxed_slice();
    let len = boxed.len();
    let ptr = Box::into_raw(boxed) as *mut u8;
    unsafe {
        if !out_len.is_null() {
            *out_len = len as u32;
        }
    }
    ptr
}

unsafe fn c_str<'a>(ptr: *const c_char) -> Option<&'a str> {
    if ptr.is_null() {
        return None;
    }
    CStr::from_ptr(ptr).to_str().ok()
}

#[no_mangle]
pub unsafe extern "C" fn tml_tmod_read_name(path: *const c_char, out_len: *mut u32) -> *mut u8 {
    let Some(path) = c_str(path) else {
        return bytes_result(encode_error("Invalid mod path."), out_len);
    };
    let data = match read_name(path) {
        Ok(name) => encode_name(&name),
        Err(error) => encode_error(&error),
    };
    bytes_result(data, out_len)
}

#[no_mangle]
pub unsafe extern "C" fn tml_tmod_read_metadata(
    path: *const c_char,
    verify_hash: i32,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(path) = c_str(path) else {
        return bytes_result(encode_error("Invalid mod path."), out_len);
    };
    let data = match read_metadata(path, verify_hash != 0) {
        Ok(meta) => encode_metadata(&meta),
        Err(error) => encode_error(&error),
    };
    bytes_result(data, out_len)
}

#[no_mangle]
pub unsafe extern "C" fn tml_tmod_read_icon(
    path: *const c_char,
    requested: *const c_char,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(path) = c_str(path) else {
        return bytes_result(encode_error("Invalid mod path."), out_len);
    };
    let requested = c_str(requested).unwrap_or("");
    let names: Vec<String> = requested
        .split('\n')
        .filter(|item| !item.is_empty())
        .map(str::to_owned)
        .collect();
    let data = match read_icon(path, &names) {
        Ok(Some(icon)) => encode_icon(&icon),
        Ok(None) => encode_none(),
        Err(error) => encode_error(&error),
    };
    bytes_result(data, out_len)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha1_known_vector() {
        let digest = sha1(b"abc");
        let hex: String = digest.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, "a9993e364706816aba3e25717850c26c9cd0d89d");
    }
}
