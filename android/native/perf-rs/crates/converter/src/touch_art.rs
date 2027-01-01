//! Touch drawing recipe parsing and on-disk raw image cache maintenance.
//!
//! Recipes stay in Skia for SVG path rasterization so control artwork remains
//! pixel-identical, while JSON parsing, palette expansion, and file cache checks
//! move out of Kotlin.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::Write;
use std::path::Path;
use std::sync::{Arc, Mutex, OnceLock};

#[cfg(test)]
use crate::digest::sha256_hex;
use crate::digest::{hex_digest, sha256_bytes};
use crate::json::{parse_json, JsonValue};
use crate::{require, ConvResult};

const MAX_RECIPE_JSON_BYTES: usize = 64 * 1024 * 1024;
const MAX_RECIPES_PER_SET: usize = 4096;
const MAX_CANVAS_DIMENSION: i32 = 4096;

struct TouchRecipe {
    name: String,
    width: i32,
    height: i32,
    viewport_w: f32,
    viewport_h: f32,
    encoded_ops: Vec<u8>,
}

struct TouchSet {
    content_hash: [u8; 32],
    revision: String,
    recipes: Vec<TouchRecipe>,
    by_name: HashMap<String, usize>,
}

fn cache() -> &'static Mutex<HashMap<String, Arc<TouchSet>>> {
    static CACHE: OnceLock<Mutex<HashMap<String, Arc<TouchSet>>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn lock_cache() -> std::sync::MutexGuard<'static, HashMap<String, Arc<TouchSet>>> {
    cache()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn get_set(source_key: &str) -> ConvResult<Arc<TouchSet>> {
    require(!source_key.is_empty(), "Missing touch drawing source key")?;
    lock_cache()
        .get(source_key)
        .cloned()
        .ok_or_else(|| format!("Touch drawings not prepared: {source_key}"))
}

pub fn prepare_recipes(source_key: &str, json_bytes: &[u8]) -> ConvResult<String> {
    require(
        !source_key.is_empty()
            && json_bytes.len() <= MAX_RECIPE_JSON_BYTES
            && !json_bytes.is_empty(),
        "Invalid touch drawing recipe input",
    )?;
    let content_hash = sha256_bytes(json_bytes);
    {
        let guard = lock_cache();
        if let Some(existing) = guard.get(source_key) {
            if existing.content_hash == content_hash {
                return Ok(existing.revision.clone());
            }
        }
    }
    let parsed = parse_touch_set(content_hash, json_bytes)?;
    let revision = parsed.revision.clone();
    let mut guard = lock_cache();
    if guard.len() >= 16 && !guard.contains_key(source_key) {
        guard.clear();
    }
    guard.insert(source_key.to_string(), Arc::new(parsed));
    Ok(revision)
}

pub fn recipe_names(source_key: &str) -> ConvResult<Vec<String>> {
    Ok(get_set(source_key)?
        .recipes
        .iter()
        .map(|r| r.name.clone())
        .collect())
}

pub fn recipe_size(source_key: &str, name: &str) -> ConvResult<Option<[f32; 4]>> {
    let set = get_set(source_key)?;
    Ok(set.by_name.get(name).map(|&idx| {
        let recipe = &set.recipes[idx];
        [
            recipe.width as f32,
            recipe.height as f32,
            recipe.viewport_w,
            recipe.viewport_h,
        ]
    }))
}

pub fn recipe_ops(source_key: &str, name: &str) -> ConvResult<Option<Vec<u8>>> {
    let set = get_set(source_key)?;
    Ok(set
        .by_name
        .get(name)
        .map(|&idx| set.recipes[idx].encoded_ops.clone()))
}

pub fn game_dir_missing(source_key: &str, root_dir: &Path) -> ConvResult<Vec<String>> {
    let set = get_set(source_key)?;
    fs::create_dir_all(root_dir).map_err(|_| "Could not create touch drawing cache directory")?;
    require(
        root_dir.is_dir(),
        "Touch drawing cache path is not a directory",
    )?;
    let mut missing = Vec::new();
    for recipe in &set.recipes {
        let destination = root_dir.join(format!("{}.rawimg", recipe.name));
        let expected = 12u64 + (recipe.width as u64) * (recipe.height as u64) * 4;
        let valid = fs::metadata(&destination)
            .map(|meta| meta.is_file() && meta.len() == expected)
            .unwrap_or(false);
        if !valid {
            missing.push(recipe.name.clone());
        }
    }
    if missing.is_empty() {
        let marker = root_dir.join(".prepared");
        if !marker.is_file() {
            let _ = write_atomic(&marker, b"1");
        }
    }
    Ok(missing)
}

pub fn write_raw_image_atomic(
    destination: &Path,
    width: i32,
    height: i32,
    premul_rgba: &[u8],
) -> ConvResult<()> {
    let count = (width.max(0) as usize)
        .checked_mul(height.max(0) as usize)
        .ok_or_else(|| "Invalid touch drawing dimensions".to_string())?;
    require(
        width > 0 && height > 0 && premul_rgba.len() == count * 4,
        "Invalid touch drawing pixel data",
    )?;
    let mut bytes = Vec::with_capacity(12 + premul_rgba.len());
    bytes.extend_from_slice(&1u32.to_le_bytes());
    bytes.extend_from_slice(&(width as u32).to_le_bytes());
    bytes.extend_from_slice(&(height as u32).to_le_bytes());
    bytes.extend_from_slice(premul_rgba);
    write_atomic(destination, &bytes)
}

fn write_atomic(destination: &Path, data: &[u8]) -> ConvResult<()> {
    let parent = destination
        .parent()
        .ok_or_else(|| "Destination has no parent directory".to_string())?;
    fs::create_dir_all(parent).map_err(|e| format!("Could not create output directory: {e}"))?;
    static SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let seq = SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let temp = parent.join(format!(".draw-{}-{seq}.tmp", std::process::id()));
    let result = (|| -> ConvResult<()> {
        {
            let mut file =
                File::create(&temp).map_err(|e| format!("Could not create temp file: {e}"))?;
            file.write_all(data)
                .map_err(|e| format!("Could not write temp file: {e}"))?;
            file.flush()
                .map_err(|e| format!("Could not flush temp file: {e}"))?;
        }
        fs::rename(&temp, destination).map_err(|e| format!("Could not publish temp file: {e}"))?;
        Ok(())
    })();
    if result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    result
}

fn parse_color(value: &JsonValue) -> ConvResult<u32> {
    let text = value
        .as_str()
        .ok_or_else(|| "Drawing color must be a string".to_string())?;
    let hex = text
        .strip_prefix('#')
        .ok_or_else(|| format!("Invalid drawing color: {text}"))?;
    let hex_val = |range: &str| u32::from_str_radix(range, 16).ok();
    match hex.len() {
        6 if hex.is_ascii() => hex_val(hex)
            .map(|v| 0xff00_0000 | v)
            .ok_or_else(|| format!("Invalid drawing color: {text}")),
        8 if hex.is_ascii() => hex_val(hex).ok_or_else(|| format!("Invalid drawing color: {text}")),
        _ => Err(format!("Invalid drawing color: {text}")),
    }
}

fn base64_decode(text: &str) -> ConvResult<Vec<u8>> {
    let mut cleaned = Vec::with_capacity(text.len());
    for &b in text.as_bytes() {
        match b {
            b' ' | b'\t' | b'\r' | b'\n' => continue,
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'+' | b'/' | b'=' => cleaned.push(b),
            _ => return Err("Invalid base64 character in drawing pixels".to_string()),
        }
    }
    let pad = cleaned.iter().rev().take_while(|&&b| b == b'=').count();
    require(pad <= 2, "Invalid base64 padding")?;
    require(
        !cleaned[..cleaned.len() - pad].contains(&b'='),
        "Invalid base64 padding",
    )?;
    let trimmed = &cleaned[..cleaned.len() - pad];
    require(trimmed.len() % 4 != 1, "Invalid base64 length")?;
    let value_of = |b: u8| -> u32 {
        match b {
            b'A'..=b'Z' => (b - b'A') as u32,
            b'a'..=b'z' => (b - b'a' + 26) as u32,
            b'0'..=b'9' => (b - b'0' + 52) as u32,
            b'+' => 62,
            _ => 63,
        }
    };
    let mut out = Vec::with_capacity(trimmed.len() * 3 / 4 + 3);
    let mut acc = 0u32;
    let mut bits = 0u32;
    for &b in trimmed {
        acc = (acc << 6) | value_of(b);
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((acc >> bits) & 0xff) as u8);
        }
    }
    if pad > 0 {
        require(
            (trimmed.len() % 4 == 3 && pad == 1)
                || (trimmed.len() % 4 == 2 && pad == 2)
                || (trimmed.len() % 4 == 0),
            "Invalid base64 padding alignment",
        )?;
    }
    Ok(out)
}

fn number_at<'a>(items: &'a [JsonValue], index: usize, field: &str) -> ConvResult<&'a JsonValue> {
    items
        .get(index)
        .ok_or_else(|| format!("Missing {field} in drawing recipe"))
}

fn parse_recipe(name: String, entry: &JsonValue) -> ConvResult<TouchRecipe> {
    let tuple = entry
        .as_array()
        .ok_or_else(|| "Drawing recipe must be an array".to_string())?;
    require(
        tuple.len() == 3,
        "Drawing recipe must have size, viewport and ops",
    )?;
    let size = tuple[0]
        .as_array()
        .ok_or_else(|| "Invalid drawing size".to_string())?;
    let viewport = tuple[1]
        .as_array()
        .ok_or_else(|| "Invalid drawing viewport".to_string())?;
    let ops = tuple[2]
        .as_array()
        .ok_or_else(|| "Invalid drawing ops".to_string())?;
    let width = number_at(size, 0, "size")?
        .as_i32()
        .ok_or_else(|| "Invalid drawing width".to_string())?;
    let height = number_at(size, 1, "size")?
        .as_i32()
        .ok_or_else(|| "Invalid drawing height".to_string())?;
    let viewport_w = number_at(viewport, 0, "viewport")?
        .as_f64()
        .map(|v| v as f32)
        .filter(|v| v.is_finite() && *v > 0.0)
        .ok_or_else(|| "Invalid drawing viewport width".to_string())?;
    let viewport_h = number_at(viewport, 1, "viewport")?
        .as_f64()
        .map(|v| v as f32)
        .filter(|v| v.is_finite() && *v > 0.0)
        .ok_or_else(|| "Invalid drawing viewport height".to_string())?;
    let pixel_count = (width.max(0) as usize)
        .checked_mul(height.max(0) as usize)
        .unwrap_or(usize::MAX);
    require(
        width > 0
            && height > 0
            && width <= MAX_CANVAS_DIMENSION
            && height <= MAX_CANVAS_DIMENSION
            && pixel_count <= 16_000_000,
        "Drawing dimensions exceed limits",
    )?;

    let mut encoded = Vec::with_capacity(ops.len() * 64);
    encoded.extend_from_slice(&(ops.len() as u32).to_le_bytes());
    for op in ops {
        let items = op
            .as_array()
            .ok_or_else(|| "Drawing op must be an array".to_string())?;
        let kind = number_at(items, 0, "op kind")?
            .as_str()
            .ok_or_else(|| "Drawing op kind must be a string".to_string())?;
        if kind == "pixels" {
            let w = number_at(items, 1, "pixels width")?
                .as_i32()
                .ok_or_else(|| "Invalid pixels width".to_string())?;
            let h = number_at(items, 2, "pixels height")?
                .as_i32()
                .ok_or_else(|| "Invalid pixels height".to_string())?;
            let palette_items = number_at(items, 3, "palette")?
                .as_array()
                .ok_or_else(|| "Invalid pixels palette".to_string())?;
            require(
                w > 0
                    && h > 0
                    && (w as usize) <= 4096
                    && (h as usize) <= 4096
                    && (w as usize) * (h as usize) <= 16_000_000
                    && (1..=256).contains(&palette_items.len()),
                "Invalid pixels dimensions or palette",
            )?;
            let palette: Vec<u32> = palette_items
                .iter()
                .map(parse_color)
                .collect::<ConvResult<_>>()?;
            let b64 = number_at(items, 4, "pixels data")?
                .as_str()
                .ok_or_else(|| "Invalid pixels base64 string".to_string())?;
            let indices = base64_decode(b64)?;
            require(
                indices.len() == (w as usize) * (h as usize),
                "Pixels data length does not match dimensions",
            )?;
            encoded.push(1);
            encoded.extend_from_slice(&w.to_le_bytes());
            encoded.extend_from_slice(&h.to_le_bytes());
            for &idx in &indices {
                let argb = *palette
                    .get(idx as usize)
                    .ok_or_else(|| "Pixel palette index out of range".to_string())?;
                encoded.extend_from_slice(&argb.to_le_bytes());
            }
        } else if kind == "svgPath" {
            let d = number_at(items, 1, "svgPath")?
                .as_str()
                .ok_or_else(|| "svgPath data must be a string".to_string())?;
            require(d.len() <= 4 * 1024 * 1024, "svgPath data too large")?;
            let fill = items
                .get(2)
                .filter(|v| !matches!(v, JsonValue::Null))
                .map(parse_color)
                .transpose()?;
            let stroke = items
                .get(3)
                .filter(|v| !matches!(v, JsonValue::Null))
                .map(parse_color)
                .transpose()?;
            let stroke_width = if stroke.is_some() {
                number_at(items, 4, "strokeWidth")?
                    .as_f64()
                    .map(|v| v as f32)
                    .filter(|v| v.is_finite() && *v >= 0.0)
                    .ok_or_else(|| "Invalid strokeWidth".to_string())?
            } else {
                0.0
            };
            encoded.push(2);
            encoded.extend_from_slice(&(d.len() as u32).to_le_bytes());
            encoded.extend_from_slice(d.as_bytes());
            let mut flags = 0u32;
            if fill.is_some() {
                flags |= 1;
            }
            if stroke.is_some() {
                flags |= 2;
            }
            encoded.extend_from_slice(&flags.to_le_bytes());
            if let Some(color) = fill {
                encoded.extend_from_slice(&color.to_le_bytes());
            }
            if let Some(color) = stroke {
                encoded.extend_from_slice(&color.to_le_bytes());
                encoded.extend_from_slice(&stroke_width.to_bits().to_le_bytes());
            }
        } else {
            return Err(format!("Unsupported drawing op: {kind}"));
        }
    }

    Ok(TouchRecipe {
        name,
        width,
        height,
        viewport_w,
        viewport_h,
        encoded_ops: encoded,
    })
}

fn parse_touch_set(content_hash: [u8; 32], json_bytes: &[u8]) -> ConvResult<TouchSet> {
    let root = parse_json(json_bytes)?;
    let entries = root
        .as_object()
        .ok_or_else(|| "Touch drawing recipes root must be an object".to_string())?;
    require(
        !entries.is_empty() && entries.len() <= MAX_RECIPES_PER_SET,
        "Invalid touch drawing recipe count",
    )?;
    let mut seen = HashSet::with_capacity(entries.len());
    let mut recipes = Vec::with_capacity(entries.len());
    let mut by_name = HashMap::with_capacity(entries.len());
    for (key, value) in entries {
        if !seen.insert(key.clone()) {
            continue;
        }
        require(
            !key.is_empty() && !key.contains('\0') && !key.contains('\n') && !key.contains('\r'),
            "Invalid drawing recipe name",
        )?;
        let recipe = parse_recipe(key.clone(), value)?;
        by_name.insert(key.clone(), recipes.len());
        recipes.push(recipe);
    }
    let revision = hex_digest(&content_hash)[..24].to_string();
    Ok(TouchSet {
        content_hash,
        revision,
        recipes,
        by_name,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    fn temp_dir() -> PathBuf {
        static N: AtomicU64 = AtomicU64::new(0);
        let id = N.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!("tml-touch-{}-{id}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn sample_json(color: &str) -> Vec<u8> {
        format!(
            r##"{{"MobileControls/Pad": [[4, 2], [8, 8], [
                ["pixels", 2, 1, ["{color}"], "AAA="],
                ["svgPath", "M0 0L4 4", "#ff0000", null],
                ["svgPath", "M1 1L3 3", null, "#80112233", 1.5]
            ]]}}"##
        )
        .into_bytes()
    }

    #[test]
    fn parses_and_encodes_recipes_without_json_in_kotlin() {
        let bytes = sample_json("#ff00ff00");
        let rev = prepare_recipes("test-set-1", &bytes).unwrap();
        assert_eq!(rev.len(), 24);
        assert_eq!(rev, prepare_recipes("test-set-1", &bytes).unwrap());
        let names = recipe_names("test-set-1").unwrap();
        assert_eq!(names, vec!["MobileControls/Pad".to_string()]);
        let size = recipe_size("test-set-1", "MobileControls/Pad")
            .unwrap()
            .unwrap();
        assert_eq!(size[0], 4.0);
        assert_eq!(size[2], 8.0);
        assert!(recipe_size("test-set-1", "Missing").unwrap().is_none());

        let ops = recipe_ops("test-set-1", "MobileControls/Pad")
            .unwrap()
            .unwrap();
        assert_eq!(u32::from_le_bytes(ops[0..4].try_into().unwrap()), 3);
        assert_eq!(ops[4], 1); // pixels tag
        assert_eq!(i32::from_le_bytes(ops[5..9].try_into().unwrap()), 2);
        assert_eq!(i32::from_le_bytes(ops[9..13].try_into().unwrap()), 1);
        let px = u32::from_le_bytes(ops[13..17].try_into().unwrap());
        assert_eq!(px, 0xff00ff00);
    }

    #[test]
    fn verifies_raw_cache_and_writes_atomically() {
        let bytes = sample_json("#ff00ff00");
        prepare_recipes("test-set-cache", &bytes).unwrap();
        let dir = temp_dir();
        let root = dir.join("drawn-cache/rev");
        let missing = game_dir_missing("test-set-cache", &root).unwrap();
        assert_eq!(missing, vec!["MobileControls/Pad".to_string()]);
        assert!(!root.join(".prepared").exists());

        let dest = root.join("MobileControls/Pad.rawimg");
        let pixels = vec![0x7fu8; 4 * 2 * 4];
        write_raw_image_atomic(&dest, 4, 2, &pixels).unwrap();
        assert_eq!(fs::read(&dest).unwrap().len(), 12 + 32);
        assert!(game_dir_missing("test-set-cache", &root)
            .unwrap()
            .is_empty());
        assert!(root.join(".prepared").is_file());

        // Corrupted length is detected and .prepared is left alone until repaired.
        fs::write(&dest, b"short").unwrap();
        assert_eq!(game_dir_missing("test-set-cache", &root).unwrap().len(), 1);
        assert!(write_raw_image_atomic(&dest, 3, 2, &pixels).is_err());

        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn base64_rejects_invalid_alphabet_and_bad_palettes() {
        assert!(base64_decode("AA==").is_ok());
        assert_eq!(base64_decode("AQI=").unwrap(), vec![1, 2]);
        assert!(base64_decode("A").is_err());
        assert!(base64_decode("A!====").is_err());
        let bad = sample_json("not-a-color");
        assert!(prepare_recipes("test-set-bad-color", &bad).is_err());
    }
}

#[cfg(test)]
mod real_asset_tests {
    use super::*;
    use std::path::Path;

    #[test]
    fn bundled_touch_drawings_parse_and_match_sha256_revisions() {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../../..");
        for (key, rel) in [
            (
                "drawn-touch-v1",
                "android/app/src/main/assets/launcher/touch-drawings.json",
            ),
            (
                "pe-touch-v1",
                "android/app/src/main/assets/mobile-controls/pe-extras.json",
            ),
            (
                "calamity-touch-v1",
                "android/app/src/main/assets/launcher/calamity-drawings.json",
            ),
            (
                "fargo-touch-v1",
                "android/app/src/main/assets/launcher/fargo-drawings.json",
            ),
        ] {
            let bytes = std::fs::read(root.join(rel)).unwrap();
            let expected_rev = sha256_hex(&bytes)[..24].to_string();
            let revision = prepare_recipes(key, &bytes).unwrap();
            assert_eq!(revision, expected_rev, "revision mismatch for {key}");
            let names = recipe_names(key).unwrap();
            assert!(!names.is_empty());
            for name in &names {
                let size = recipe_size(key, name).unwrap().expect("size exists");
                assert!(size[0] > 0.0 && size[1] > 0.0);
                let ops = recipe_ops(key, name).unwrap().expect("ops exist");
                assert!(ops.len() >= 4);
            }
        }
    }
}
