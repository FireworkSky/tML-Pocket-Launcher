//! Minimal RGBA PNG encoder (straight alpha, adaptive None/Sub/Up scanline filters).

use crate::{crc32_bytes, require, ConvResult};

#[cfg(any(target_os = "android", feature = "host-zlib"))]
mod zlib_backend {
    use super::*;
    use std::os::raw::{c_int, c_ulong};

    #[link(name = "z")]
    extern "C" {
        fn compressBound(source_len: c_ulong) -> c_ulong;
        fn compress2(
            dest: *mut u8,
            dest_len: *mut c_ulong,
            source: *const u8,
            source_len: c_ulong,
            level: c_int,
        ) -> c_int;
    }

    pub fn compress_zlib(data: &[u8]) -> ConvResult<Vec<u8>> {
        unsafe {
            let bound = compressBound(data.len() as c_ulong) as usize;
            require(bound > 0, "Invalid zlib output bound")?;
            let mut out = vec![0u8; bound];
            let mut out_len = bound as c_ulong;
            let rc = compress2(
                out.as_mut_ptr(),
                &mut out_len,
                data.as_ptr(),
                data.len() as c_ulong,
                6,
            );
            require(
                rc == 0 && (out_len as usize) <= out.len(),
                "PNG zlib compression failed",
            )?;
            out.truncate(out_len as usize);
            Ok(out)
        }
    }
}

#[cfg(not(any(target_os = "android", feature = "host-zlib")))]
mod zlib_backend {
    pub fn compress_zlib(data: &[u8]) -> super::ConvResult<Vec<u8>> {
        // Pure-Rust stored-block zlib stream (RFC 1950/1951) so host tests never need libz.
        let mut out = Vec::with_capacity(data.len() + data.len() / 65535 * 5 + 16);
        out.extend_from_slice(&[0x78, 0x01]);
        if data.is_empty() {
            out.extend_from_slice(&[1, 0, 0, 255, 255]);
        } else {
            let mut chunks = data.chunks(65535).peekable();
            while let Some(chunk) = chunks.next() {
                let last = chunks.peek().is_none();
                out.push(if last { 1 } else { 0 });
                let len = chunk.len() as u16;
                out.extend_from_slice(&len.to_le_bytes());
                out.extend_from_slice(&(!len).to_le_bytes());
                out.extend_from_slice(chunk);
            }
        }
        out.extend_from_slice(&super::adler32(data).to_be_bytes());
        Ok(out)
    }
}

#[cfg(not(any(target_os = "android", feature = "host-zlib")))]
fn adler32(data: &[u8]) -> u32 {
    let mut a = 1u32;
    let mut b = 0u32;
    for chunk in data.chunks(5552) {
        for &byte in chunk {
            a += byte as u32;
            b += a;
        }
        a %= 65521;
        b %= 65521;
    }
    (b << 16) | a
}

fn signed_abs_sum(bytes: &[u8]) -> u64 {
    bytes.iter().map(|&b| (b as i8).unsigned_abs() as u64).sum()
}

fn push_chunk(out: &mut Vec<u8>, kind: &[u8; 4], data: &[u8]) {
    out.extend_from_slice(&(data.len() as u32).to_be_bytes());
    out.extend_from_slice(kind);
    out.extend_from_slice(data);
    let mut crc_input = Vec::with_capacity(4 + data.len());
    crc_input.extend_from_slice(kind);
    crc_input.extend_from_slice(data);
    out.extend_from_slice(&crc32_bytes(&crc_input).to_be_bytes());
}

pub fn encode_png_argb(width: i32, height: i32, argb: &[u32]) -> ConvResult<Vec<u8>> {
    let pixels = (width.max(0) as usize)
        .checked_mul(height.max(0) as usize)
        .ok_or_else(|| "Invalid PNG dimensions".to_string())?;
    require(
        width > 0 && height > 0 && width <= 8192 && height <= 8192 && argb.len() == pixels,
        "Invalid PNG pixel buffer",
    )?;
    let stride = width as usize * 4;
    let mut filtered = Vec::with_capacity((stride + 1) * height as usize);
    let mut raw = vec![0u8; stride];
    let mut candidate_sub = vec![0u8; stride];
    let mut candidate_up = vec![0u8; stride];
    for y in 0..height as usize {
        for x in 0..width as usize {
            let px = argb[y * width as usize + x];
            raw[x * 4] = ((px >> 16) & 0xff) as u8;
            raw[x * 4 + 1] = ((px >> 8) & 0xff) as u8;
            raw[x * 4 + 2] = (px & 0xff) as u8;
            raw[x * 4 + 3] = ((px >> 24) & 0xff) as u8;
        }
        for i in 0..stride {
            let left = if i >= 4 { raw[i - 4] } else { 0 };
            candidate_sub[i] = raw[i].wrapping_sub(left);
            candidate_up[i] = raw[i];
        }
        if y > 0 {
            let prev = &filtered[(y - 1) * (stride + 1) + 1..y * (stride + 1)];
            for i in 0..stride {
                candidate_up[i] = raw[i].wrapping_sub(prev[i]);
            }
        }
        let score_none = signed_abs_sum(&raw);
        let score_sub = signed_abs_sum(&candidate_sub);
        let score_up = signed_abs_sum(&candidate_up);
        if score_sub <= score_none && score_sub <= score_up {
            filtered.push(1);
            filtered.extend_from_slice(&candidate_sub);
        } else if score_up < score_none {
            filtered.push(2);
            filtered.extend_from_slice(&candidate_up);
        } else {
            filtered.push(0);
            filtered.extend_from_slice(&raw);
        }
    }

    let compressed = zlib_backend::compress_zlib(&filtered)?;
    let mut out = Vec::with_capacity(compressed.len() + 64);
    out.extend_from_slice(&[137, 80, 78, 71, 13, 10, 26, 10]);
    let mut ihdr = Vec::with_capacity(13);
    ihdr.extend_from_slice(&(width as u32).to_be_bytes());
    ihdr.extend_from_slice(&(height as u32).to_be_bytes());
    ihdr.extend_from_slice(&[8, 6, 0, 0, 0]);
    push_chunk(&mut out, b"IHDR", &ihdr);
    push_chunk(&mut out, b"IDAT", &compressed);
    push_chunk(&mut out, b"IEND", &[]);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn decode_zlib_for_test(zlib: &[u8]) -> Vec<u8> {
        // On host-zlib builds we only assert header framing; stored streams decode below.
        assert_eq!(zlib[0], 0x78);
        assert_eq!(u16::from_be_bytes([zlib[0], zlib[1]]) % 31, 0); // FCHECK
        let payload = &zlib[2..zlib.len() - 4];
        if cfg!(feature = "host-zlib") {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut pos = 0usize;
        loop {
            let hdr = payload[pos];
            pos += 1;
            let len = u16::from_le_bytes([payload[pos], payload[pos + 1]]) as usize;
            let nlen = u16::from_le_bytes([payload[pos + 2], payload[pos + 3]]);
            assert_eq!(!len as u16, nlen);
            pos += 4;
            out.extend_from_slice(&payload[pos..pos + len]);
            pos += len;
            if hdr & 1 != 0 {
                break;
            }
        }
        out
    }

    #[test]
    fn encodes_valid_png_chunks_and_crcs() {
        let argb = vec![
            0xffff0000u32,
            0xff00ff00,
            0xff0000ff,
            0x80000000,
            0x10ffffffu32,
            0x20aabbcc,
            0x30ddeeff,
            0x40a0b0c0,
        ];
        let png = encode_png_argb(4, 2, &argb).unwrap();
        assert_eq!(&png[..8], &[137, 80, 78, 71, 13, 10, 26, 10]);
        let ihdr_len = u32::from_be_bytes(png[8..12].try_into().unwrap()) as usize;
        assert_eq!(&png[12..16], b"IHDR");
        assert_eq!(ihdr_len, 13);
        assert_eq!(&png[16..20], &4u32.to_be_bytes());
        assert_eq!(&png[20..24], &2u32.to_be_bytes());
        assert_eq!(png[24], 8);
        assert_eq!(png[25], 6);

        // Walk chunks and verify CRC32.
        let mut pos = 8usize;
        let mut idat = Vec::new();
        while pos < png.len() {
            let len = u32::from_be_bytes(png[pos..pos + 4].try_into().unwrap()) as usize;
            let kind = &png[pos + 4..pos + 8];
            let data = &png[pos + 8..pos + 8 + len];
            let expected_crc =
                u32::from_be_bytes(png[pos + 8 + len..pos + 12 + len].try_into().unwrap());
            let mut crc_input = kind.to_vec();
            crc_input.extend_from_slice(data);
            assert_eq!(crc32_bytes(&crc_input), expected_crc);
            if kind == b"IDAT" {
                idat.extend_from_slice(data);
            }
            pos += 12 + len;
        }
        assert!(pos == png.len() && !idat.is_empty());
        if !cfg!(feature = "host-zlib") {
            let decoded = decode_zlib_for_test(&idat);
            assert_eq!(decoded.len(), 2 * (1 + 16));
        }
    }
}
