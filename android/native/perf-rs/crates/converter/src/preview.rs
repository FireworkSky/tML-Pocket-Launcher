use std::fs::File;
use std::io::Read;
use std::path::Path;

use crate::lzx_decode::decode_xnb_lzx;
use crate::require;
use crate::texture_pack::read_packed_texture;
use crate::ConvResult;

pub const MAX_RAW_IMAGE_BYTES: usize = 4 * 1024 * 1024 + 12;
const MAX_XNB_FILE_BYTES: usize = 4 * 1024 * 1024 + 512;

#[derive(Clone)]
pub struct PreviewImage {
    pub width: i32,
    pub height: i32,
    pub pixels: Vec<u32>,
}

fn read_u32_le(bytes: &[u8]) -> Option<u32> {
    let slice: [u8; 4] = bytes.get(..4)?.try_into().ok()?;
    Some(u32::from_le_bytes(slice))
}

fn read_integer(body: &[u8], position: &mut usize) -> ConvResult<i32> {
    let value = read_u32_le(
        body.get(*position..)
            .ok_or_else(|| "Truncated XNB payload".to_string())?,
    )
    .ok_or_else(|| "Truncated XNB payload".to_string())?;
    *position += 4;
    Ok(value as i32)
}

fn read_seven_bit(body: &[u8], position: &mut usize) -> ConvResult<u32> {
    let mut value = 0u32;
    for shift in (0..=28).step_by(7) {
        let next = *body
            .get(*position)
            .ok_or_else(|| "Truncated XNB payload".to_string())?;
        *position += 1;
        value |= ((next & 127) as u32) << shift;
        if next & 128 == 0 {
            return Ok(value);
        }
    }
    Err("Invalid XNB integer".to_string())
}

fn checked_product(width: i32, height: i32) -> Option<usize> {
    if width <= 0 || height <= 0 {
        return None;
    }
    (width as usize).checked_mul(height as usize)
}

fn pixels_from_rgba(
    raw: &[u8],
    width: i32,
    rows: i32,
    strip_world_frame: bool,
) -> ConvResult<Vec<u32>> {
    let count = checked_product(width, rows).ok_or_else(|| "Invalid image size".to_string())?;
    require(raw.len() >= 12 + count * 4, "Truncated image pixels")?;
    let mut pixels = Vec::with_capacity(count);
    for index in 0..count {
        let offset = 12 + index * 4;
        let r = raw[offset];
        let g = raw[offset + 1];
        let b = raw[offset + 2];
        let a = raw[offset + 3];
        if a == 0 || (strip_world_frame && a <= 102 && r == g && g == b) {
            pixels.push(0);
            continue;
        }
        let alpha = a as u32;
        let unpremultiply = |channel: u8| -> u32 { ((channel as u32 * 255) / alpha).min(255) };
        pixels.push(
            (alpha << 24) | (unpremultiply(r) << 16) | (unpremultiply(g) << 8) | unpremultiply(b),
        );
    }
    Ok(pixels)
}

pub fn decode_sprite_pixels(
    raw: &[u8],
    max_width: i32,
    max_rows: i32,
    strip_world_frame: bool,
) -> ConvResult<PreviewImage> {
    require(raw.len() >= 12, "Truncated raw image header")?;
    require(read_u32_le(raw) == Some(1), "Unsupported raw image format")?;
    let width = read_u32_le(&raw[4..]).unwrap() as i32;
    let height = read_u32_le(&raw[8..]).unwrap() as i32;
    require(
        width >= 1
            && width <= max_width
            && height >= 1
            && height <= 2048
            && raw.len() - 12 == (width as usize) * (height as usize) * 4,
        "Invalid raw image dimensions",
    )?;
    let rows = height.min(max_rows.max(1));
    let pixels = pixels_from_rgba(raw, width, rows, strip_world_frame)?;
    Ok(PreviewImage {
        width,
        height: rows,
        pixels,
    })
}

pub fn decode_raw_pixels(
    raw: &[u8],
    max_width: i32,
    max_height: i32,
    max_pixels: i32,
    strip_world_frame: bool,
) -> ConvResult<PreviewImage> {
    require(raw.len() >= 12, "Truncated raw image header")?;
    require(read_u32_le(raw) == Some(1), "Unsupported raw image format")?;
    let width = read_u32_le(&raw[4..]).unwrap() as i32;
    let height = read_u32_le(&raw[8..]).unwrap() as i32;
    let count =
        checked_product(width, height).ok_or_else(|| "Invalid raw image dimensions".to_string())?;
    require(
        width <= max_width
            && height <= max_height
            && count <= max_pixels as usize
            && raw.len() - 12 == count * 4,
        "Invalid raw image dimensions",
    )?;
    let pixels = pixels_from_rgba(raw, width, height, strip_world_frame)?;
    Ok(PreviewImage {
        width,
        height,
        pixels,
    })
}

pub fn decode_xnb_preview(bytes: &[u8]) -> ConvResult<Vec<u8>> {
    require(
        bytes.len() >= 10 && bytes.len() <= MAX_XNB_FILE_BYTES,
        "Invalid XNB file size",
    )?;
    require(
        bytes[0] == b'X' && bytes[1] == b'N' && bytes[2] == b'B',
        "Invalid XNB header",
    )?;
    require(bytes[4] == 5, "Unsupported XNB version")?;
    let flags = bytes[5];
    require(flags & 0x40 == 0, "Unsupported XNB profile")?;
    require(
        read_u32_le(&bytes[6..]) == Some(bytes.len() as u32),
        "Invalid XNB length",
    )?;
    let body = if flags & 0x80 != 0 {
        let size =
            read_u32_le(&bytes[10..]).ok_or_else(|| "Truncated XNB header".to_string())? as usize;
        require(
            size >= 1 && size <= MAX_XNB_FILE_BYTES,
            "Invalid XNB content size",
        )?;
        decode_xnb_lzx(bytes, 14, size)?
    } else {
        bytes[10..].to_vec()
    };

    let mut position = 0usize;
    require(
        read_seven_bit(&body, &mut position)? == 1,
        "Invalid XNB reader count",
    )?;
    let reader_length = read_seven_bit(&body, &mut position)? as usize;
    require(
        reader_length >= 1 && reader_length <= 1024 && reader_length <= body.len() - position,
        "Invalid XNB reader name",
    )?;
    let reader = String::from_utf8_lossy(&body[position..position + reader_length]);
    require(
        reader
            .split(',')
            .next()
            .unwrap_or("")
            .ends_with("Texture2DReader"),
        "Unsupported XNB reader",
    )?;
    position += reader_length;
    require(
        read_integer(&body, &mut position)? == 0
            && read_seven_bit(&body, &mut position)? == 0
            && read_seven_bit(&body, &mut position)? == 1,
        "Invalid XNB shared resource header",
    )?;
    require(
        read_integer(&body, &mut position)? == 0,
        "Unsupported XNB surface format",
    )?;
    let width = read_integer(&body, &mut position)?;
    let height = read_integer(&body, &mut position)?;
    let count =
        checked_product(width, height).ok_or_else(|| "Invalid XNB texture size".to_string())?;
    require(
        width <= 2048 && height <= 2048 && count <= 1_048_576,
        "Invalid XNB texture size",
    )?;
    require(
        read_integer(&body, &mut position)? == 1,
        "Unsupported XNB mip count",
    )?;
    let length = read_integer(&body, &mut position)?;
    require(
        length >= 0 && length as usize == count * 4 && body.len() - position == length as usize,
        "Invalid XNB pixel data",
    )?;
    let mut output = Vec::with_capacity(12 + length as usize);
    output.extend_from_slice(&1u32.to_le_bytes());
    output.extend_from_slice(&(width as u32).to_le_bytes());
    output.extend_from_slice(&(height as u32).to_le_bytes());
    output.extend_from_slice(&body[position..]);
    Ok(output)
}

pub fn read_bounded_file(path: &Path, max_bytes: usize) -> ConvResult<Vec<u8>> {
    let metadata =
        std::fs::symlink_metadata(path).map_err(|_| "Image file is missing".to_string())?;
    require(
        metadata.file_type().is_file(),
        "Image path is not a regular file",
    )?;
    let size = metadata.len();
    require(
        size >= 1 && size <= max_bytes as u64,
        "Image file exceeds the allowed size",
    )?;
    let mut file = File::open(path).map_err(|_| "Unable to open image file".to_string())?;
    let mut bytes = vec![0u8; size as usize];
    file.read_exact(&mut bytes)
        .map_err(|_| "Unable to read image file".to_string())?;
    Ok(bytes)
}

pub fn decode_raw_image_file(
    path: &Path,
    max_width: i32,
    max_height: i32,
    max_pixels: i32,
    max_file_bytes: usize,
    strip_world_frame: bool,
) -> ConvResult<PreviewImage> {
    let bytes = read_bounded_file(path, max_file_bytes)?;
    decode_raw_pixels(&bytes, max_width, max_height, max_pixels, strip_world_frame)
}

pub fn load_sprite(
    content: Option<&Path>,
    cache: Option<&Path>,
    name: &str,
    max_width: i32,
    max_rows: i32,
    strip_world_frame: bool,
) -> ConvResult<Option<PreviewImage>> {
    let mut raw: Option<Vec<u8>> = None;
    if let Some(content) = content {
        if let Ok(bytes) =
            read_bounded_file(&content.join(format!("{name}.rawimg")), MAX_RAW_IMAGE_BYTES)
        {
            raw = Some(bytes);
        }
        if raw.is_none() {
            if let Ok(bytes) =
                read_bounded_file(&content.join(format!("{name}.xnb")), MAX_XNB_FILE_BYTES)
            {
                if let Ok(decoded) = decode_xnb_preview(&bytes) {
                    raw = Some(decoded);
                }
            }
        }
    }
    if raw.is_none() {
        if let Some(cache) = cache {
            if let Ok(Some(bytes)) = read_packed_texture(cache, name) {
                raw = Some(bytes);
            }
        }
    }
    let Some(raw) = raw else {
        return Ok(None);
    };
    decode_sprite_pixels(&raw, max_width, max_rows, strip_world_frame).map(Some)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_raw_image_with_unpremultiplied_alpha() {
        let mut raw = Vec::new();
        raw.extend_from_slice(&1u32.to_le_bytes());
        raw.extend_from_slice(&2u32.to_le_bytes());
        raw.extend_from_slice(&1u32.to_le_bytes());
        raw.extend_from_slice(&[64, 32, 16, 128]);
        raw.extend_from_slice(&[10, 20, 30, 0]);
        let image = decode_raw_pixels(&raw, 1024, 2048, 1_048_576, false).unwrap();
        assert_eq!(image.width, 2);
        assert_eq!(image.height, 1);
        assert_eq!(image.pixels[0], 0x807f_3f1f);
        assert_eq!(image.pixels[1], 0);
    }

    #[test]
    fn strips_world_frame_only_when_enabled() {
        let mut raw = Vec::new();
        raw.extend_from_slice(&1u32.to_le_bytes());
        raw.extend_from_slice(&1u32.to_le_bytes());
        raw.extend_from_slice(&1u32.to_le_bytes());
        raw.extend_from_slice(&[40, 40, 40, 80]);
        let kept = decode_raw_pixels(&raw, 1024, 2048, 1_048_576, false).unwrap();
        let stripped = decode_raw_pixels(&raw, 1024, 2048, 1_048_576, true).unwrap();
        assert_ne!(kept.pixels[0], 0);
        assert_eq!(stripped.pixels[0], 0);
    }

    #[test]
    fn rejects_truncated_raw_image() {
        let raw = [1u8, 0, 0, 0, 4, 0, 0, 0, 4, 0, 0, 0];
        assert!(decode_raw_pixels(&raw, 1024, 2048, 1_048_576, false).is_err());
    }

    #[test]
    fn decodes_tall_player_sheet_across_xnb_frames() {
        let pixels: Vec<u8> = (0..40 * 784 * 4).map(|i| (i % 251) as u8).collect();
        let reader = b"Microsoft.Xna.Framework.Content.Texture2DReader";
        let mut body = Vec::new();
        body.push(1);
        body.push(reader.len() as u8);
        body.extend_from_slice(reader);
        body.extend_from_slice(&0u32.to_le_bytes());
        body.push(0);
        body.push(1);
        body.extend_from_slice(&0u32.to_le_bytes());
        body.extend_from_slice(&40u32.to_le_bytes());
        body.extend_from_slice(&784u32.to_le_bytes());
        body.extend_from_slice(&1u32.to_le_bytes());
        body.extend_from_slice(&(pixels.len() as u32).to_le_bytes());
        body.extend_from_slice(&pixels);

        let mut frames = Vec::new();
        let mut offset = 0usize;
        while offset < body.len() {
            let count = 32_768usize.min(body.len() - offset);
            let prefix = if offset == 0 {
                let bits = (3u32 << 28) | ((body.len() as u32) << 4);
                let mut prefix = Vec::new();
                prefix.extend_from_slice(&((bits >> 16) as u16).to_le_bytes());
                prefix.extend_from_slice(&(bits as u16).to_le_bytes());
                for _ in 0..3 {
                    prefix.extend_from_slice(&1u32.to_le_bytes());
                }
                prefix
            } else {
                Vec::new()
            };
            let size = prefix.len() + count;
            frames.push(0xff);
            frames.extend_from_slice(&(count as u16).to_be_bytes());
            frames.extend_from_slice(&(size as u16).to_be_bytes());
            frames.extend_from_slice(&prefix);
            frames.extend_from_slice(&body[offset..offset + count]);
            offset += count;
        }
        frames.extend_from_slice(&[0u8; 5]);

        let mut xnb = Vec::new();
        xnb.extend_from_slice(b"XNBw");
        xnb.extend_from_slice(&[5, 0x80]);
        xnb.extend_from_slice(&((14 + frames.len()) as u32).to_le_bytes());
        xnb.extend_from_slice(&(body.len() as u32).to_le_bytes());
        xnb.extend_from_slice(&frames);
        let image = decode_xnb_preview(&xnb).unwrap();
        assert_eq!(&image[0..4], &1u32.to_le_bytes());
        assert_eq!(&image[4..8], &40u32.to_le_bytes());
        assert_eq!(&image[8..12], &784u32.to_le_bytes());
        assert_eq!(&image[12..], pixels.as_slice());
        let last = xnb.len() - 1;
        xnb[last] = 1;
        assert!(decode_xnb_preview(&xnb).is_err());
    }

    #[test]
    fn rejects_xnb_reader_mismatch() {
        let mut body = Vec::new();
        body.push(1);
        let reader = b"Microsoft.Xna.Framework.Content.SpriteFontReader";
        body.push(reader.len() as u8);
        body.extend_from_slice(reader);
        body.extend_from_slice(&0u32.to_le_bytes());
        body.extend_from_slice(&[0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0]);
        let mut xnb = Vec::new();
        xnb.extend_from_slice(b"XNBw");
        xnb.extend_from_slice(&[5, 1]);
        xnb.extend_from_slice(&((10 + body.len()) as u32).to_le_bytes());
        xnb.extend_from_slice(&body);
        assert!(decode_xnb_preview(&xnb).is_err());
    }
}
