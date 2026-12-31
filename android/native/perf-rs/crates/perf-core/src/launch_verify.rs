//! Launch-time integrity helpers: streaming SHA-256, manifest verification,
//! package tree scanning and ELF alignment checks. Zero external dependencies.

use std::ffi::{c_char, CStr};
use std::fs::{self, File};
use std::io::{self, Read};
use std::path::{Path, PathBuf};

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

const SHA256_IV: [u32; 8] = [
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
];

pub struct Sha256 {
    state: [u32; 8],
    buffer: [u8; 64],
    buffered: usize,
    bytes: u64,
}

impl Sha256 {
    pub fn new() -> Self {
        Self {
            state: SHA256_IV,
            buffer: [0u8; 64],
            buffered: 0,
            bytes: 0,
        }
    }

    pub fn update(&mut self, mut data: &[u8]) {
        self.bytes = self.bytes.wrapping_add(data.len() as u64);
        if self.buffered > 0 {
            let take = (64 - self.buffered).min(data.len());
            self.buffer[self.buffered..self.buffered + take].copy_from_slice(&data[..take]);
            self.buffered += take;
            data = &data[take..];
            if self.buffered == 64 {
                let block = self.buffer;
                compress(&mut self.state, &block);
                self.buffered = 0;
            }
        }
        while data.len() >= 64 {
            let block: &[u8; 64] = data[..64].try_into().unwrap();
            compress(&mut self.state, block);
            data = &data[64..];
        }
        if !data.is_empty() {
            self.buffer[..data.len()].copy_from_slice(data);
            self.buffered = data.len();
        }
    }

    pub fn finalize(mut self) -> [u8; 32] {
        let bits = self.bytes.wrapping_mul(8);
        self.buffer[self.buffered] = 0x80;
        self.buffered += 1;
        if self.buffered > 56 {
            self.buffer[self.buffered..64].fill(0);
            let block = self.buffer;
            compress(&mut self.state, &block);
            self.buffered = 0;
        }
        self.buffer[self.buffered..56].fill(0);
        self.buffer[56..64].copy_from_slice(&bits.to_be_bytes());
        let block = self.buffer;
        compress(&mut self.state, &block);
        let mut out = [0u8; 32];
        for (i, word) in self.state.iter().enumerate() {
            out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
        }
        out
    }
}

impl Default for Sha256 {
    fn default() -> Self {
        Self::new()
    }
}

fn compress(state: &mut [u32; 8], block: &[u8; 64]) {
    let mut w = [0u32; 64];
    for i in 0..16 {
        w[i] = u32::from_be_bytes(block[i * 4..i * 4 + 4].try_into().unwrap());
    }
    for i in 16..64 {
        let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
        let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16]
            .wrapping_add(s0)
            .wrapping_add(w[i - 7])
            .wrapping_add(s1);
    }
    let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut h] = *state;
    for i in 0..64 {
        let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
        let ch = (e & f) ^ (!e & g);
        let temp1 = h
            .wrapping_add(s1)
            .wrapping_add(ch)
            .wrapping_add(SHA256_K[i])
            .wrapping_add(w[i]);
        let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
        let maj = (a & b) ^ (a & c) ^ (b & c);
        let temp2 = s0.wrapping_add(maj);
        h = g;
        g = f;
        f = e;
        e = d.wrapping_add(temp1);
        d = c;
        c = b;
        b = a;
        a = temp1.wrapping_add(temp2);
    }
    state[0] = state[0].wrapping_add(a);
    state[1] = state[1].wrapping_add(b);
    state[2] = state[2].wrapping_add(c);
    state[3] = state[3].wrapping_add(d);
    state[4] = state[4].wrapping_add(e);
    state[5] = state[5].wrapping_add(f);
    state[6] = state[6].wrapping_add(g);
    state[7] = state[7].wrapping_add(h);
}

pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let mut digest = Sha256::new();
    digest.update(data);
    digest.finalize()
}

pub fn hex_digest(digest: &[u8; 32]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(64);
    for byte in digest {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

fn parse_digest(text: &str) -> Option<[u8; 32]> {
    let bytes = text.as_bytes();
    if bytes.len() != 64 {
        return None;
    }
    let mut out = [0u8; 32];
    for (index, pair) in bytes.chunks_exact(2).enumerate() {
        let high = hex_nibble(pair[0])?;
        let low = hex_nibble(pair[1])?;
        out[index] = (high << 4) | low;
    }
    Some(out)
}

fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

fn sha256_file(path: &Path, buffer: &mut [u8]) -> io::Result<[u8; 32]> {
    let mut file = File::open(path)?;
    let mut digest = Sha256::new();
    loop {
        let count = file.read(buffer)?;
        if count == 0 {
            break;
        }
        digest.update(&buffer[..count]);
    }
    Ok(digest.finalize())
}

fn parse_manifest(manifest: &str) -> Result<Vec<(String, [u8; 32])>, String> {
    let mut entries = Vec::new();
    for raw in manifest.lines() {
        let line = raw.trim_end_matches('\r');
        if line.is_empty() {
            continue;
        }
        let Some((digest_text, path)) = line.split_once('\t') else {
            return Err("invalid manifest entry".to_string());
        };
        let Some(digest) = parse_digest(digest_text.trim()) else {
            return Err("invalid manifest digest".to_string());
        };
        if path.is_empty() || path.starts_with('/') || path.contains('\\') {
            return Err("unsafe manifest path".to_string());
        }
        if path
            .split('/')
            .any(|part| part.is_empty() || part == "." || part == "..")
        {
            return Err("unsafe manifest path".to_string());
        }
        entries.push((path.to_string(), digest));
    }
    Ok(entries)
}

fn verify_entry(
    root: &Path,
    relative: &str,
    expected: &[u8; 32],
    buffer: &mut [u8],
    crypto_relative: Option<&str>,
    packaged_digest: Option<&[u8; 32]>,
    require_patched_crypto: bool,
) -> Option<String> {
    let path = root.join(relative);
    let metadata = match fs::metadata(&path) {
        Ok(metadata) if metadata.is_file() => metadata,
        Ok(_) => return Some(format!("missing:{relative}")),
        Err(_) => return Some(format!("missing:{relative}")),
    };
    let _ = metadata;
    let actual = match sha256_file(&path, buffer) {
        Ok(digest) => digest,
        Err(error) => return Some(format!("error:{relative}:{error}")),
    };
    if crypto_relative == Some(relative) {
        if let Some(packaged) = packaged_digest {
            if actual == *packaged {
                return None;
            }
            if require_patched_crypto {
                return Some(format!("mismatch:{relative}"));
            }
        }
    }
    if actual == *expected {
        None
    } else {
        Some(format!("mismatch:{relative}"))
    }
}

pub fn verify_manifest(
    root: &Path,
    manifest: &str,
    crypto_relative: Option<&str>,
    packaged_digest: Option<&str>,
    require_patched_crypto: bool,
) -> String {
    let entries = match parse_manifest(manifest) {
        Ok(entries) => entries,
        Err(error) => return format!("error:{error}"),
    };
    if entries.is_empty() {
        return "error:empty manifest".to_string();
    }
    if !root.is_dir() {
        return "error:root missing".to_string();
    }
    let packaged = match packaged_digest {
        Some(text) => match parse_digest(text.trim()) {
            Some(digest) => Some(digest),
            None => return "error:invalid packaged digest".to_string(),
        },
        None => None,
    };
    let workers = if entries.len() >= 8 {
        std::thread::available_parallelism()
            .map(|value| value.get())
            .unwrap_or(1)
            .min(4)
            .min(entries.len())
    } else {
        1
    };
    let failure = std::thread::scope(|scope| {
        let mut handles = Vec::with_capacity(workers);
        for worker in 0..workers {
            let entries = &entries;
            let root = root;
            handles.push(scope.spawn(move || {
                let mut buffer = vec![0u8; 256 * 1024];
                let mut index = worker;
                while index < entries.len() {
                    let (relative, expected) = &entries[index];
                    if let Some(failure) = verify_entry(
                        root,
                        relative,
                        expected,
                        &mut buffer,
                        crypto_relative,
                        packaged.as_ref(),
                        require_patched_crypto,
                    ) {
                        return Some(failure);
                    }
                    index += workers;
                }
                None
            }));
        }
        for handle in handles {
            match handle.join() {
                Ok(Some(failure)) => return Some(failure),
                Ok(None) => {}
                Err(_) => return Some("error:worker".to_string()),
            }
        }
        None
    });
    failure.unwrap_or_else(|| "ok".to_string())
}

const MAX_TREE_ENTRIES: usize = 200_000;

pub fn scan_tree(root: &Path) -> Result<Vec<u8>, String> {
    let root_meta =
        fs::symlink_metadata(root).map_err(|_| "Package directory is missing".to_string())?;
    if root_meta.file_type().is_symlink() {
        return Err(format!(
            "Symbolic links are unsupported in package storage: {}",
            root.display()
        ));
    }
    if !root_meta.is_dir() {
        return Err("Package directory is missing".to_string());
    }
    let mut entries: Vec<(PathBuf, String, bool, u64)> = Vec::new();
    let mut stack: Vec<(PathBuf, String)> = vec![(root.to_path_buf(), String::new())];
    while let Some((directory, prefix)) = stack.pop() {
        let read_dir = fs::read_dir(&directory)
            .map_err(|error| format!("Package directory unreadable: {error}"))?;
        let mut children = Vec::new();
        for item in read_dir {
            let item = item.map_err(|error| format!("Package directory unreadable: {error}"))?;
            children.push(item);
        }
        children.sort_by_key(|item| item.file_name());
        let mut next_dirs = Vec::new();
        for child in children {
            let name = child.file_name().to_string_lossy().into_owned();
            let relative = if prefix.is_empty() {
                name
            } else {
                format!("{prefix}/{name}")
            };
            let path = child.path();
            let meta = fs::symlink_metadata(&path)
                .map_err(|error| format!("Package entry unreadable: {error}"))?;
            if meta.file_type().is_symlink() {
                return Err(format!(
                    "Symbolic links are unsupported in package storage: {}",
                    path.display()
                ));
            }
            if meta.is_dir() {
                entries.push((path.clone(), relative.clone(), true, 0));
                next_dirs.push((path, relative));
            } else if meta.is_file() {
                entries.push((path, relative, false, meta.len()));
            } else {
                return Err(format!("Unsupported package entry: {}", path.display()));
            }
            if entries.len() > MAX_TREE_ENTRIES {
                return Err("Oversized installation".to_string());
            }
        }
        for directory in next_dirs.into_iter().rev() {
            stack.push(directory);
        }
    }
    let mut out = Vec::with_capacity(16 + entries.len() * 48);
    out.push(0u8);
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for (_, relative, is_dir, size) in entries {
        out.push(if is_dir { 1 } else { 0 });
        out.extend_from_slice(&size.to_le_bytes());
        out.extend_from_slice(&(relative.len() as u32).to_le_bytes());
        out.extend_from_slice(relative.as_bytes());
    }
    Ok(out)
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
pub unsafe extern "C" fn tml_launch_sha256_file(path: *const c_char, out_hex: *mut u8) -> i32 {
    let Some(path) = c_str(path) else {
        return 0;
    };
    let mut buffer = vec![0u8; 256 * 1024];
    let Ok(digest) = sha256_file(Path::new(path), &mut buffer) else {
        return 0;
    };
    if out_hex.is_null() {
        return 0;
    }
    let hex = hex_digest(&digest);
    std::ptr::copy_nonoverlapping(hex.as_ptr(), out_hex, 64);
    1
}

#[no_mangle]
pub unsafe extern "C" fn tml_launch_sha256_bytes(
    data: *const u8,
    len: i32,
    out_hex: *mut u8,
) -> i32 {
    if data.is_null() || len < 0 || out_hex.is_null() {
        return 0;
    }
    let slice = core::slice::from_raw_parts(data, len as usize);
    let hex = hex_digest(&sha256_bytes(slice));
    std::ptr::copy_nonoverlapping(hex.as_ptr(), out_hex, 64);
    1
}

#[no_mangle]
pub unsafe extern "C" fn tml_launch_verify_manifest(
    root: *const c_char,
    manifest: *const c_char,
    crypto_relative: *const c_char,
    packaged_digest: *const c_char,
    require_patched_crypto: i32,
    out_len: *mut u32,
) -> *mut u8 {
    let Some(root) = c_str(root) else {
        return bytes_result(b"error:invalid root".to_vec(), out_len);
    };
    let Some(manifest) = c_str(manifest) else {
        return bytes_result(b"error:invalid manifest".to_vec(), out_len);
    };
    let crypto_relative = c_str(crypto_relative).filter(|value| !value.is_empty());
    let packaged_digest = c_str(packaged_digest).filter(|value| !value.is_empty());
    let status = verify_manifest(
        Path::new(root),
        manifest,
        crypto_relative,
        packaged_digest,
        require_patched_crypto != 0,
    );
    bytes_result(status.into_bytes(), out_len)
}

#[no_mangle]
pub unsafe extern "C" fn tml_launch_scan_tree(root: *const c_char, out_len: *mut u32) -> *mut u8 {
    let Some(root) = c_str(root) else {
        let mut error = vec![1u8];
        let message = b"Package directory is missing";
        error.extend_from_slice(&(message.len() as u32).to_le_bytes());
        error.extend_from_slice(message);
        return bytes_result(error, out_len);
    };
    match scan_tree(Path::new(root)) {
        Ok(data) => bytes_result(data, out_len),
        Err(message) => {
            let mut error = vec![1u8];
            error.extend_from_slice(&(message.len() as u32).to_le_bytes());
            error.extend_from_slice(message.as_bytes());
            bytes_result(error, out_len)
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_launch_free_bytes(ptr: *mut u8, len: u32) {
    if ptr.is_null() {
        return;
    }
    let slice = std::ptr::slice_from_raw_parts_mut(ptr, len as usize);
    drop(Box::from_raw(slice));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha256_matches_known_vectors() {
        assert_eq!(
            hex_digest(&sha256_bytes(b"")),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
        assert_eq!(
            hex_digest(&sha256_bytes(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(
            hex_digest(&sha256_bytes(
                b"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
            )),
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"
        );
    }

    #[test]
    fn parses_hex_digests() {
        assert_eq!(
            parse_digest("ba7816BF8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
            Some(sha256_bytes(b"abc"))
        );
        assert_eq!(parse_digest("bad"), None);
    }
}
