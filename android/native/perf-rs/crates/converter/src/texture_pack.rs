use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

use crate::preview::{read_bounded_file, MAX_RAW_IMAGE_BYTES};
use crate::{require, ConvResult};

const INDEX_MAX_BYTES: usize = 4 * 1024 * 1024;
const MAX_INDEX_ENTRIES: usize = 16_000;
const PREVIEW_PREFIXES: [&str; 10] = [
    "Player_",
    "UI/Icon",
    "Item_",
    "Wings_",
    "Armor_",
    "Armor/Armor_",
    "Female_Body_",
    "Acc_",
    "Heart\t",
    "Mana\t",
];

#[derive(Clone, Copy)]
struct IndexEntry {
    offset: u64,
    stored: u32,
    raw: u32,
}

struct CachedIndex {
    directory: PathBuf,
    index_len: u64,
    index_modified: Option<SystemTime>,
    entries: Arc<HashMap<String, IndexEntry>>,
}

static INDEX_CACHE: Mutex<Option<CachedIndex>> = Mutex::new(None);

fn is_preview_entry(line: &str) -> bool {
    if !line.starts_with("Images/") {
        return false;
    }
    let rest = &line[7..];
    PREVIEW_PREFIXES
        .iter()
        .any(|prefix| rest.starts_with(prefix))
}

fn parse_index(bytes: &[u8]) -> ConvResult<HashMap<String, IndexEntry>> {
    let text = String::from_utf8_lossy(bytes);
    let mut entries = HashMap::new();
    for line in text.lines() {
        if !is_preview_entry(line) {
            continue;
        }
        let mut parts = line.split('\t');
        let Some(name) = parts.next() else {
            return Err("Invalid texture index".to_string());
        };
        let Some(offset) = parts.next().and_then(|value| value.parse::<u64>().ok()) else {
            return Err("Invalid texture index".to_string());
        };
        let Some(stored) = parts.next().and_then(|value| value.parse::<u32>().ok()) else {
            return Err("Invalid texture index".to_string());
        };
        let Some(raw) = parts.next().and_then(|value| value.parse::<u32>().ok()) else {
            return Err("Invalid texture index".to_string());
        };
        require(
            parts.next().is_none() && entries.len() < MAX_INDEX_ENTRIES,
            "Invalid texture index",
        )?;
        entries.insert(
            name.to_string(),
            IndexEntry {
                offset,
                stored,
                raw,
            },
        );
    }
    Ok(entries)
}

fn load_index(directory: &Path) -> ConvResult<Arc<HashMap<String, IndexEntry>>> {
    let index_path = directory.join("textures.tsv");
    let metadata =
        fs::symlink_metadata(&index_path).map_err(|_| "Texture index is missing".to_string())?;
    require(
        metadata.file_type().is_file(),
        "Texture index is not a file",
    )?;
    let index_len = metadata.len();
    require(
        index_len >= 1 && index_len <= INDEX_MAX_BYTES as u64,
        "Texture index exceeds the allowed size",
    )?;
    let modified = metadata.modified().ok();
    {
        let guard = INDEX_CACHE
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(cached) = guard.as_ref() {
            if cached.directory == directory
                && cached.index_len == index_len
                && cached.index_modified == modified
            {
                return Ok(cached.entries.clone());
            }
        }
    }
    let bytes = read_bounded_file(&index_path, INDEX_MAX_BYTES)?;
    let entries = Arc::new(parse_index(&bytes)?);
    {
        let mut guard = INDEX_CACHE
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = Some(CachedIndex {
            directory: directory.to_path_buf(),
            index_len,
            index_modified: modified,
            entries: entries.clone(),
        });
    }
    Ok(entries)
}

fn extend_length(input: &[u8], position: &mut usize, length: &mut usize) -> ConvResult<()> {
    if *length != 15 {
        return Ok(());
    }
    loop {
        let next = *input
            .get(*position)
            .ok_or_else(|| "Truncated LZ4 block".to_string())?;
        *position += 1;
        *length = length
            .checked_add(next as usize)
            .ok_or_else(|| "Invalid LZ4 length".to_string())?;
        if next != 255 {
            return Ok(());
        }
    }
}

pub fn decode_lz4_block(input: &[u8], expected: usize) -> ConvResult<Vec<u8>> {
    let mut output = Vec::with_capacity(expected);
    let mut position = 0usize;
    while position < input.len() {
        let token = input[position];
        position += 1;
        let mut literal_length = (token >> 4) as usize;
        extend_length(input, &mut position, &mut literal_length)?;
        if literal_length > 0 {
            require(
                literal_length <= expected - output.len(),
                "Invalid LZ4 literal length",
            )?;
            let end = position
                .checked_add(literal_length)
                .ok_or_else(|| "Invalid LZ4 literal length".to_string())?;
            require(end <= input.len(), "Truncated LZ4 literals")?;
            output.extend_from_slice(&input[position..end]);
            position = end;
        }
        if position == input.len() {
            break;
        }
        require(
            position + 2 <= input.len() && output.len() < expected,
            "Truncated LZ4 match",
        )?;
        let offset = u16::from_le_bytes([input[position], input[position + 1]]) as usize;
        position += 2;
        require(
            offset >= 1 && offset <= output.len(),
            "Invalid LZ4 back-reference",
        )?;
        let mut match_length = (token & 15) as usize;
        extend_length(input, &mut position, &mut match_length)?;
        match_length += 4;
        require(
            match_length <= expected - output.len(),
            "Invalid LZ4 match length",
        )?;
        for _ in 0..match_length {
            let byte = output[output.len() - offset];
            output.push(byte);
        }
    }
    require(output.len() == expected, "Incomplete LZ4 block")?;
    Ok(output)
}

pub fn read_packed_texture(directory: &Path, name: &str) -> ConvResult<Option<Vec<u8>>> {
    let index = load_index(directory)?;
    let Some(entry) = index.get(name).copied() else {
        return Ok(None);
    };
    require(
        entry.raw as usize >= 16
            && entry.raw as usize <= MAX_RAW_IMAGE_BYTES
            && entry.stored >= 1
            && entry.stored <= entry.raw,
        "Invalid packed texture entry",
    )?;
    let pack_path = directory.join("textures.bin");
    let metadata =
        fs::symlink_metadata(&pack_path).map_err(|_| "Texture pack is missing".to_string())?;
    require(metadata.file_type().is_file(), "Texture pack is not a file")?;
    let pack_len = metadata.len();
    require(
        entry.offset <= pack_len && entry.stored as u64 <= pack_len - entry.offset,
        "Packed texture range is invalid",
    )?;
    let mut file = File::open(&pack_path).map_err(|_| "Unable to open texture pack".to_string())?;
    file.seek(SeekFrom::Start(entry.offset))
        .map_err(|_| "Unable to seek texture pack".to_string())?;
    let mut data = vec![0u8; entry.stored as usize];
    file.read_exact(&mut data)
        .map_err(|_| "Unable to read packed texture".to_string())?;
    if entry.stored == entry.raw {
        return Ok(Some(data));
    }
    decode_lz4_block(&data, entry.raw as usize).map(Some)
}

pub fn verify_texture_index(
    workspace: &Path,
    index_path: &Path,
    pack_path: &Path,
) -> ConvResult<()> {
    let inventory = fs::read_to_string(workspace.join("inventory.tsv"))
        .map_err(|_| "Resource inventory is missing".to_string())?;
    let mut remaining: HashMap<String, i64> = HashMap::new();
    for line in inventory.lines() {
        if !line.starts_with("Images/") {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        require(fields.len() == 3, "Invalid resource inventory")?;
        let width: i32 = fields[1]
            .parse()
            .map_err(|_| "Invalid resource inventory".to_string())?;
        let height: i32 = fields[2]
            .parse()
            .map_err(|_| "Invalid resource inventory".to_string())?;
        let name = fields[0].strip_suffix(".xnb").unwrap_or(fields[0]);
        remaining.insert(name.to_string(), 12 + 4i64 * width as i64 * height as i64);
    }
    require(!remaining.is_empty(), "Resource inventory is empty")?;

    let index_metadata =
        fs::symlink_metadata(index_path).map_err(|_| "Invalid PE texture index".to_string())?;
    require(
        index_metadata.file_type().is_file(),
        "Invalid PE texture index",
    )?;
    let index_bytes = read_bounded_file(index_path, INDEX_MAX_BYTES)?;
    let index_text = String::from_utf8_lossy(&index_bytes);
    let mut end = 0i64;
    for line in index_text.lines() {
        let fields: Vec<&str> = line.split('\t').collect();
        require(fields.len() == 4, "Invalid PE texture index")?;
        let (name, offset, stored, raw) = (
            fields[0],
            fields[1]
                .parse::<i64>()
                .map_err(|_| "Invalid PE texture index".to_string())?,
            fields[2]
                .parse::<i64>()
                .map_err(|_| "Invalid PE texture index".to_string())?,
            fields[3]
                .parse::<i64>()
                .map_err(|_| "Invalid PE texture index".to_string())?,
        );
        require(
            remaining.remove(name) == Some(raw) && offset == end && stored >= 1 && stored <= raw,
            &format!("Invalid PE texture index: {name}"),
        )?;
        end = end
            .checked_add(stored)
            .ok_or_else(|| "Invalid PE texture index".to_string())?;
    }
    let pack_metadata = fs::symlink_metadata(pack_path)
        .map_err(|_| "Incomplete Terraria PE texture cache".to_string())?;
    require(
        remaining.is_empty()
            && pack_metadata.file_type().is_file()
            && end == pack_metadata.len() as i64,
        "Incomplete Terraria PE texture cache",
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_lz4_literals_and_overlapping_matches() {
        assert_eq!(
            decode_lz4_block(&[0x30, b'a', b'b', b'c'], 3).unwrap(),
            b"abc"
        );
        assert_eq!(
            decode_lz4_block(&[0x1b, b'a', 1, 0], 16).unwrap(),
            vec![b'a'; 16]
        );
        assert!(decode_lz4_block(&[0x30, b'a', b'b', b'c'], 4).is_err());
    }

    #[test]
    fn verifies_texture_index_and_rejects_mismatches() {
        let root = std::env::temp_dir().join(format!(
            "tml-converter-index-test-{}",
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("inventory.tsv"), "Images/Test.xnb\t8\t1\n").unwrap();
        fs::write(root.join("textures.tsv"), "Images/Test\t0\t17\t44\n").unwrap();
        fs::write(root.join("textures.bin"), vec![0u8; 17]).unwrap();
        verify_texture_index(
            &root,
            &root.join("textures.tsv"),
            &root.join("textures.bin"),
        )
        .unwrap();
        fs::write(root.join("textures.bin"), vec![0u8; 16]).unwrap();
        assert!(verify_texture_index(
            &root,
            &root.join("textures.tsv"),
            &root.join("textures.bin")
        )
        .is_err());
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn reads_packed_lz4_texture_using_tsv_index() {
        let root = std::env::temp_dir().join(format!(
            "tml-converter-pack-test-{}",
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&root).unwrap();
        fs::write(
            root.join("textures.tsv"),
            "Images/Player_Test\t0\t4\t16\nImages/Other\t0\t4\t16\n",
        )
        .unwrap();
        fs::write(root.join("textures.bin"), [0x1bu8, b'a', 1, 0]).unwrap();
        let data = read_packed_texture(&root, "Images/Player_Test")
            .unwrap()
            .unwrap();
        assert_eq!(data, vec![b'a'; 16]);
        assert!(read_packed_texture(&root, "Images/Other")
            .unwrap()
            .is_none());
        let _ = fs::remove_dir_all(root);
    }
}
