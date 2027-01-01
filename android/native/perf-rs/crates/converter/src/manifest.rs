//! PE conversion inventory, control recipe binary, and texture cache verification.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};

use crate::digest::{sha256_hex, Sha256};
use crate::json::{
    parse_json, push_json_string, push_json_string_array, unique_object_keys, JsonValue,
};
use crate::preview::read_bounded_file;
use crate::{require, ConvResult};

const MAX_INVENTORY_JSON_BYTES: usize = 4 * 1024 * 1024;
const MAX_LAYOUT_BYTES: usize = 16 * 1024 * 1024;
const MAX_REPORT_BYTES: usize = 16 * 1024 * 1024;
const CACHE_REPORT_MAX_BYTES: usize = 512 * 1024;
const READY_MAX_BYTES: usize = 64 * 1024;
const TEXTURE_INDEX_MAX_BYTES: usize = 16 * 1024 * 1024;

fn allowed_asset_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b' ' | b'-')
}

/// Equivalent to MobileContent.checkPath: prefix + (Images|Sounds|Fonts) asset regex + no . or .. segments.
pub fn check_asset_path(name: &str, prefix: &str) -> ConvResult<()> {
    let valid = name.starts_with(prefix)
        && (name.starts_with("Images/")
            || name.starts_with("Sounds/")
            || name.starts_with("Fonts/"))
        && !name.contains('\0');
    require(valid, &format!("Invalid asset path: {name}"))?;
    let segments: Vec<&str> = name.split('/').collect();
    require(segments.len() >= 2, &format!("Invalid asset path: {name}"))?;
    for segment in &segments[..segments.len() - 1] {
        require(
            !segment.is_empty()
                && *segment != "."
                && *segment != ".."
                && segment.bytes().all(allowed_asset_byte),
            &format!("Invalid asset path: {name}"),
        )?;
    }
    let last = segments[segments.len() - 1];
    require(
        last.len() >= 5 && last.ends_with(".xnb") && last.bytes().all(allowed_asset_byte),
        &format!("Invalid asset path: {name}"),
    )?;
    Ok(())
}

fn is_legacy_splash(name: &str) -> bool {
    name.strip_prefix("Images/logo_")
        .and_then(|rest| rest.strip_suffix(".xnb"))
        .map(|digit| digit.len() == 1 && matches!(digit.as_bytes()[0], b'1'..=b'8'))
        .unwrap_or(false)
}

pub fn prepare_workspace(
    workspace: &Path,
    layout_tsv: &[u8],
    inventory_json: &[u8],
    control_sprites_json: &[u8],
) -> ConvResult<String> {
    require(
        layout_tsv.len() <= MAX_LAYOUT_BYTES
            && inventory_json.len() <= MAX_INVENTORY_JSON_BYTES
            && control_sprites_json.len() <= MAX_INVENTORY_JSON_BYTES,
        "Profile manifest exceeds size limit",
    )?;
    let layout_text = std::str::from_utf8(layout_tsv)
        .map_err(|_| "Invalid texture manifest encoding".to_string())?;
    let mut lines = layout_text.lines();
    let header_line = lines
        .next()
        .ok_or_else(|| "Invalid texture manifest.".to_string())?;
    let header_line = header_line.strip_prefix('\u{feff}').unwrap_or(header_line);
    let headers: Vec<&str> = header_line.split('\t').collect();
    let col_of = |name: &str| -> ConvResult<usize> {
        headers
            .iter()
            .position(|h| *h == name)
            .ok_or_else(|| "Invalid texture manifest.".to_string())
    };
    let path_col = col_of("Path")?;
    let width_col = col_of("Width")?;
    let height_col = col_of("Height")?;
    let max_col = path_col.max(width_col).max(height_col);

    let mut inventory: BTreeMap<String, (i32, i32)> = BTreeMap::new();
    for line in lines {
        if line.trim().is_empty() {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        require(fields.len() > max_col, "Invalid texture manifest row")?;
        let name = format!("{}.xnb", fields[path_col]);
        check_asset_path(&name, "Images/")?;
        if is_legacy_splash(&name)
            || (name.starts_with("Images/UI/Minimap/") && name.contains("/MinimapButton_"))
        {
            continue;
        }
        let width = fields[width_col]
            .parse::<i32>()
            .map_err(|_| "Invalid texture width".to_string())?;
        let height = fields[height_col]
            .parse::<i32>()
            .map_err(|_| "Invalid texture height".to_string())?;
        require(width > 0 && height > 0, "Invalid texture size")?;
        inventory.insert(name, (width, height));
    }

    inventory.insert("Images/UI/ModPackLocation.xnb".to_string(), (14, 14));
    let metadata = parse_json(inventory_json)?;
    if let Some(sounds) = metadata.get("soundsAndFonts").and_then(JsonValue::as_array) {
        for item in sounds {
            let name = item
                .as_str()
                .ok_or_else(|| "Invalid soundsAndFonts entry".to_string())?
                .to_string();
            let prefix = if name.starts_with("Sounds/") {
                "Sounds/"
            } else {
                "Fonts/"
            };
            check_asset_path(&name, prefix)?;
            inventory.insert(name, (0, 0));
        }
    }
    let mut tml_textures = Vec::new();
    if let Some(textures) = metadata.get("tmlTextures").and_then(JsonValue::as_array) {
        for item in textures {
            let name = item
                .as_str()
                .ok_or_else(|| "Invalid tmlTextures entry".to_string())?
                .to_string();
            check_asset_path(&name, "Images/")?;
            require(
                inventory.remove(&name).is_some(),
                &format!("Invalid tModLoader texture in profile: {name}"),
            )?;
            tml_textures.push(name);
        }
    }
    let mut generated: BTreeMap<String, (i32, i32)> = BTreeMap::new();
    if let Some(textures) = metadata.get("uiTextures").and_then(JsonValue::as_array) {
        for item in textures {
            let name = item
                .as_str()
                .ok_or_else(|| "Invalid uiTextures entry".to_string())?
                .to_string();
            check_asset_path(&name, "Images/UI/")?;
            let size = inventory
                .remove(&name)
                .ok_or_else(|| format!("Invalid generated UI texture: {name}"))?;
            generated.insert(name, size);
        }
    }
    require(!inventory.is_empty(), "The asset manifest is empty.")?;

    let mut inventory_tsv = String::new();
    for (name, (w, h)) in &inventory {
        inventory_tsv.push_str(&format!("{name}\t{w}\t{h}\n"));
    }
    fs::write(workspace.join("inventory.tsv"), inventory_tsv.as_bytes())
        .map_err(|e| format!("Could not write inventory.tsv: {e}"))?;

    let control_root = parse_json(control_sprites_json)?;
    let assets = control_root
        .get("assets")
        .and_then(JsonValue::as_object)
        .ok_or_else(|| "Invalid control sprite asset index".to_string())?;
    let names = unique_object_keys(assets);
    require(
        names.len() <= 1024,
        "Control sprite recipe count exceeds limit",
    )?;
    let mut control_bytes = Vec::with_capacity(names.len() * 64);
    put_u32(&mut control_bytes, 1);
    put_u32(&mut control_bytes, names.len() as u32);
    for name in &names {
        require(
            !name.is_empty() && name.is_ascii() && !name.contains('\0') && name.len() <= 512,
            "Invalid control sprite recipe name",
        )?;
        control_bytes.extend_from_slice(name.as_bytes());
        control_bytes.push(0);
        let recipe = find_object_entry(assets, name)
            .filter(|v| v.as_object().is_some())
            .ok_or_else(|| "Invalid control sprite recipe object".to_string())?;
        let recipe_obj = recipe.as_object().unwrap();
        write_coordinates(&mut control_bytes, recipe_obj, "size", 2, 0)?;
        let palette = recipe.get("palette").and_then(JsonValue::as_array);
        let layers: Vec<&JsonValue> = match recipe.get("layers").and_then(JsonValue::as_array) {
            Some(arr) => arr.iter().collect(),
            None => vec![recipe],
        };
        require(
            layers.len() >= 1 && layers.len() <= 255,
            "Invalid control sprite layer count",
        )?;
        let flags = (if recipe.opt_bool("flip_y") { 1 } else { 0 })
            | (if palette.is_some() { 2 } else { 0 })
            | (if recipe.opt_bool("gold_contour") {
                4
            } else {
                0
            })
            | (if recipe.opt_bool("iris") { 8 } else { 0 });
        control_bytes.push(flags);
        control_bytes.push(layers.len() as u8);
        for layer in layers {
            let layer_obj = layer
                .as_object()
                .ok_or_else(|| "Invalid control sprite layer".to_string())?;
            let sprite_hex = find_object_entry(layer_obj, "sprite")
                .and_then(JsonValue::as_str)
                .ok_or_else(|| "Control sprite layer sprite hash missing".to_string())?;
            let sprite_hash =
                u32::from_str_radix(sprite_hex.strip_prefix('+').unwrap_or(sprite_hex), 16)
                    .map_err(|_| "Invalid control sprite hash".to_string())?;
            put_u32(&mut control_bytes, sprite_hash);
            write_coordinates(&mut control_bytes, layer_obj, "crop", 4, 0)?;
            write_coordinates(&mut control_bytes, layer_obj, "frame", 2, 0)?;
            write_coordinates(&mut control_bytes, layer_obj, "at", 2, -1)?;
        }
        if let Some(palette_items) = palette {
            require(palette_items.len() == 2, "Invalid control sprite palette")?;
            for color in palette_items {
                let channels = color
                    .as_array()
                    .ok_or_else(|| "Invalid control sprite color".to_string())?;
                require(channels.len() == 4, "Invalid control sprite color channels")?;
                for channel in channels {
                    let value = channel
                        .as_i32()
                        .ok_or_else(|| "Invalid control sprite channel value".to_string())?;
                    control_bytes.push((value & 0xff) as u8);
                }
            }
        }
    }
    fs::write(workspace.join("control-recipes"), &control_bytes)
        .map_err(|e| format!("Could not write control-recipes: {e}"))?;

    let generated_names: Vec<String> = generated.keys().cloned().collect();
    let mut generated_requests = String::new();
    for (name, (w, h)) in &generated {
        generated_requests.push_str(&format!("{name}\t{w}\t{h}\n"));
    }
    let mut out = String::from("{\"controlSprites\":");
    push_json_string_array(&mut out, &names);
    out.push_str(",\"tmlTextures\":");
    push_json_string_array(&mut out, &tml_textures);
    out.push_str(",\"generatedUiTextures\":");
    push_json_string_array(&mut out, &generated_names);
    out.push_str(",\"generatedRequests\":");
    push_json_string(&mut out, &generated_requests);
    out.push('}');
    Ok(out)
}

fn find_object_entry<'a>(entries: &'a [(String, JsonValue)], key: &str) -> Option<&'a JsonValue> {
    entries.iter().rev().find(|(k, _)| k == key).map(|(_, v)| v)
}

fn put_u32(out: &mut Vec<u8>, value: u32) {
    out.extend_from_slice(&value.to_le_bytes());
}

fn write_coordinates(
    out: &mut Vec<u8>,
    object: &[(String, JsonValue)],
    key: &str,
    size: usize,
    absent: i32,
) -> ConvResult<()> {
    let array = find_object_entry(object, key).and_then(JsonValue::as_array);
    if let Some(items) = array {
        require(
            items.len() == size,
            "Control recipe coordinate length mismatch",
        )?;
    }
    for i in 0..size {
        let value = match array {
            Some(items) => items[i]
                .as_i32()
                .ok_or_else(|| "Control recipe coordinate must be an integer")?,
            None => absent,
        };
        out.extend_from_slice(&value.to_le_bytes());
    }
    Ok(())
}

pub fn texture_cache_dir(report_path: &Path, no_backup_dir: &Path) -> Option<PathBuf> {
    let bytes = read_bounded_file(report_path, CACHE_REPORT_MAX_BYTES).ok()?;
    let report = parse_json(&bytes).ok()?;
    let schema = report.get("texture_cache_schema")?.as_str()?;
    let profile = report.get("texture_profile")?.as_str()?;
    let source_apk = report.get("source_apk")?.as_str()?;
    let key = sha256_hex(format!("{schema}\n{profile}\n{source_apk}").as_bytes());
    let dir = no_backup_dir.join("pe-textures").join(key);
    if fs::metadata(dir.join("ready.json"))
        .map(|m| m.is_file())
        .unwrap_or(false)
    {
        Some(dir)
    } else {
        None
    }
}

pub fn texture_cache_ready(directory: &Path) -> bool {
    (|| -> Option<bool> {
        let stamp_bytes = read_bounded_file(&directory.join("ready.json"), READY_MAX_BYTES).ok()?;
        let stamp = parse_json(&stamp_bytes).ok()?;
        let bytes = stamp.get("bytes")?.as_u64()?;
        let expected_index = stamp.get("index")?.as_str()?;
        if bytes == 0 {
            return Some(false);
        }
        let pack_len = fs::metadata(directory.join("textures.bin")).ok()?.len();
        if pack_len != bytes {
            return Some(false);
        }
        let index_bytes =
            read_bounded_file(&directory.join("textures.tsv"), TEXTURE_INDEX_MAX_BYTES).ok()?;
        Some(sha256_hex(&index_bytes) == expected_index)
    })()
    .unwrap_or(false)
}

struct PeStaticMeta {
    names: Vec<String>,
    aliases: Vec<(String, String)>,
    extra_names: Vec<String>,
}

fn pe_meta_cache() -> &'static Mutex<HashMap<[u8; 32], Arc<PeStaticMeta>>> {
    static CACHE: OnceLock<Mutex<HashMap<[u8; 32], Arc<PeStaticMeta>>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn valid_art_key(key: &str) -> bool {
    !key.is_empty()
        && !key.contains('\0')
        && !key.contains('\t')
        && !key.contains('\n')
        && !key.contains('\r')
        && !key.split('/').any(|s| s == "..")
}

fn pe_static_meta(
    control_json: &[u8],
    aliases_json: &[u8],
    extras_json: &[u8],
) -> ConvResult<Arc<PeStaticMeta>> {
    require(
        control_json.len() <= MAX_INVENTORY_JSON_BYTES
            && aliases_json.len() <= MAX_INVENTORY_JSON_BYTES
            && extras_json.len() <= MAX_INVENTORY_JSON_BYTES,
        "PE interface metadata exceeds size limit",
    )?;
    let mut hasher = Sha256::new();
    hasher.update(control_json);
    hasher.update(&[0xff]);
    hasher.update(aliases_json);
    hasher.update(&[0xff]);
    hasher.update(extras_json);
    let mut digest = [0u8; 32];
    digest.copy_from_slice(&hasher.finalize());
    if let Some(cached) = pe_meta_cache()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .get(&digest)
    {
        return Ok(cached.clone());
    }

    let control = parse_json(control_json)?;
    let assets = control
        .get("assets")
        .and_then(JsonValue::as_object)
        .ok_or_else(|| "Invalid PE control sprite asset index".to_string())?;
    let names = unique_object_keys(assets);
    require(
        names.iter().all(|n| valid_art_key(n)),
        "Invalid PE sprite name",
    )?;

    let alias_root = parse_json(aliases_json)?;
    let alias_obj = alias_root
        .as_object()
        .ok_or_else(|| "Invalid PE asset aliases".to_string())?;
    let mut ordered_aliases: Vec<(String, String)> = Vec::with_capacity(alias_obj.len());
    let mut ordered_seen = HashSet::new();
    for (alias, _) in alias_obj {
        if ordered_seen.insert(alias.clone()) {
            let target = alias_target(alias_obj, alias)?;
            require(
                valid_art_key(alias) && valid_art_key(&target),
                "Invalid PE asset alias",
            )?;
            ordered_aliases.push((alias.clone(), target));
        }
    }

    let extras_root = parse_json(extras_json)?;
    let extras_obj = extras_root
        .as_object()
        .ok_or_else(|| "Invalid PE extra drawings".to_string())?;
    let extra_names = unique_object_keys(extras_obj);
    require(
        extra_names.iter().all(|n| valid_art_key(n)),
        "Invalid PE extra name",
    )?;

    let meta = Arc::new(PeStaticMeta {
        names,
        aliases: ordered_aliases,
        extra_names,
    });
    let mut guard = pe_meta_cache().lock().unwrap_or_else(|p| p.into_inner());
    if guard.len() >= 8 && !guard.contains_key(&digest) {
        guard.clear();
    }
    guard.insert(digest, meta.clone());
    Ok(meta)
}

fn alias_target(alias_obj: &[(String, JsonValue)], key: &str) -> ConvResult<String> {
    Ok(alias_obj
        .iter()
        .rev()
        .find(|(k, _)| k == key)
        .and_then(|(_, v)| v.as_str())
        .ok_or_else(|| "PE asset alias target must be a string".to_string())?
        .to_string())
}

pub fn pe_art_index(
    root_dir: &Path,
    extra_root_dir: &Path,
    control_json: &[u8],
    aliases_json: &[u8],
    extras_json: &[u8],
) -> ConvResult<String> {
    let meta = pe_static_meta(control_json, aliases_json, extras_json)?;
    let mut excluded: HashSet<String> = HashSet::new();
    let report_path = root_dir
        .parent()
        .unwrap_or_else(|| Path::new(""))
        .join("conversion-report.json");
    if let Ok(report_bytes) = read_bounded_file(&report_path, MAX_REPORT_BYTES) {
        if let Ok(report) = parse_json(&report_bytes) {
            for field in ["drawn_control_sprites", "missing_control_sprites"] {
                if let Some(items) = report.get(field).and_then(JsonValue::as_array) {
                    for item in items {
                        excluded.insert(
                            item.as_str()
                                .ok_or_else(|| "Invalid excluded sprite entry")?
                                .to_string(),
                        );
                    }
                }
            }
        }
    }

    let mut files: HashMap<String, PathBuf> = HashMap::with_capacity(meta.names.len() + 64);
    for name in &meta.names {
        if excluded.contains(name) {
            continue;
        }
        let path = root_dir.join(format!("{name}.rawimg"));
        let long_enough = fs::metadata(&path).map(|m| m.len() > 12).unwrap_or(false);
        if long_enough {
            files.insert(name.clone(), path);
        }
    }
    for name in &meta.extra_names {
        if !files.contains_key(name) {
            files.insert(name.clone(), extra_root_dir.join(format!("{name}.rawimg")));
        }
    }
    for (alias, target) in &meta.aliases {
        if !files.contains_key(alias) {
            if let Some(path) = files.get(target).cloned() {
                files.insert(alias.clone(), path);
            }
        }
    }
    for name in &meta.names {
        if files.contains_key(name) {
            continue;
        }
        let leaf = name
            .split_once('/')
            .map(|(_, r)| r)
            .unwrap_or(name.as_str());
        let fallback = if leaf.ends_with("Panel") || leaf.ends_with("Popup") {
            "MobileHud/EmotePanel"
        } else if leaf.contains("Slot") || leaf.starts_with("Tool") {
            "MobileHud/EmoteSlot"
        } else if leaf.ends_with("Button") || leaf.ends_with("Row") || leaf.ends_with("Title") {
            "MobileHud/EmoteHeader"
        } else if leaf.ends_with("Circle") || leaf == "JoystickPad" {
            "MobileControls/PhoneTealCircle"
        } else {
            "MobileControls/PhoneUnboundGlyph"
        };
        let resolved = files
            .get(fallback)
            .or_else(|| files.get("MobileMenu/Missing"))
            .cloned()
            .ok_or_else(|| "MobileMenu/Missing PE placeholder is unavailable".to_string())?;
        files.insert(name.clone(), resolved);
    }
    for (alias, target) in &meta.aliases {
        let target_path = files
            .get(target)
            .cloned()
            .ok_or_else(|| format!("Missing PE alias target: {target}"))?;
        files.entry(alias.clone()).or_insert(target_path);
    }

    let mut sorted: Vec<(&String, &PathBuf)> = files.iter().collect();
    sorted.sort_by(|a, b| a.0.cmp(b.0));
    let mut out = String::with_capacity(sorted.len() * 64);
    for (name, path) in sorted {
        let path_str = path.to_string_lossy();
        require(
            !path_str.contains('\t') && !path_str.contains('\n') && !path_str.contains('\r'),
            "Invalid PE art path",
        )?;
        out.push_str(name);
        out.push('\t');
        out.push_str(&path_str);
        out.push('\n');
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    fn temp_dir() -> PathBuf {
        static N: AtomicU64 = AtomicU64::new(0);
        let id = N.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!("tml-manifest-{}-{id}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn asset_path_matches_domain_rules() {
        assert!(check_asset_path("Images/UI/Slot.xnb", "Images/").is_ok());
        assert!(check_asset_path("Images/a b-c_1.xnb", "Images/").is_ok());
        assert!(check_asset_path("Images/../a.xnb", "Images/").is_err());
        assert!(check_asset_path("Images/./a.xnb", "Images/").is_err());
        assert!(check_asset_path("Images//a.xnb", "Images/").is_err());
        assert!(check_asset_path("Images/.xnb", "Images/").is_err());
        assert!(check_asset_path("Images/é.xnb", "Images/").is_err());
        assert!(check_asset_path("Images/a.rawimg", "Images/").is_err());
    }

    #[test]
    fn builds_inventory_tsv_control_recipes_and_generated_requests() {
        let dir = temp_dir();
        let tsv = "\u{feff}Path\tWidth\tHeight\nImages/Item_1\t32\t32\nImages/UI/TestPanel\t64\t64\nImages/logo_2\t128\t128\nImages/UI/Minimap/Default/MinimapButton_ZoomIn\t20\t20\n";
        let inv = br#"{"soundsAndFonts":["Sounds/Custom/Pop.xnb"],"tmlTextures":["Images/Item_1.xnb"],"uiTextures":["Images/UI/TestPanel.xnb"]}"#;
        let cs = br#"{"assets":{"MobileHud/Test":{"size":[16,16],"layers":[{"sprite":"1a2b","crop":[1,2,3,4],"at":[0,0]}],"optional":true}}}"#;
        let summary = prepare_workspace(&dir, tsv.as_bytes(), inv, cs).unwrap();
        let parsed = parse_json(summary.as_bytes()).unwrap();
        assert_eq!(
            parsed
                .get("controlSprites")
                .unwrap()
                .as_array()
                .unwrap()
                .len(),
            1
        );
        let gen_req = parsed.get("generatedRequests").unwrap().as_str().unwrap();
        assert_eq!(gen_req, "Images/UI/TestPanel.xnb\t64\t64\n");
        let inv_out = fs::read_to_string(dir.join("inventory.tsv")).unwrap();
        assert!(!inv_out.contains("Images/ModPackLocation\t"));
        assert!(inv_out.contains("Images/UI/ModPackLocation.xnb\t14\t14\n"));
        assert!(inv_out.contains("Sounds/Custom/Pop.xnb\t0\t0\n"));
        assert!(!inv_out.contains("Item_1"));
        assert!(!inv_out.contains("logo_2"));
        assert!(!inv_out.contains("MinimapButton"));

        let cr = fs::read(dir.join("control-recipes")).unwrap();
        assert_eq!(u32::from_le_bytes(cr[0..4].try_into().unwrap()), 1);
        assert_eq!(u32::from_le_bytes(cr[4..8].try_into().unwrap()), 1);
        assert_eq!(&cr[8..8 + 15], b"MobileHud/Test\0");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn verifies_texture_cache_and_resolves_pe_art_with_exclusions_and_aliases() {
        let dir = temp_dir();
        let no_backup = dir.join("no_backup");
        let root = dir.join("pe/mobile-controls");
        fs::create_dir_all(&root).unwrap();
        fs::write(
            dir.join("pe/conversion-report.json"),
            br#"{"texture_cache_schema":"s","texture_profile":"p","source_apk":"apk","missing_control_sprites":["MobileHud/Skip"]}"#,
        )
        .unwrap();
        let key = sha256_hex(b"s\np\napk");
        let cache_dir = no_backup.join("pe-textures").join(&key);
        fs::create_dir_all(&cache_dir).unwrap();
        assert!(texture_cache_dir(&dir.join("pe/conversion-report.json"), &no_backup).is_none());
        fs::write(cache_dir.join("textures.bin"), b"12345").unwrap();
        fs::write(cache_dir.join("textures.tsv"), b"idx").unwrap();
        let index_hash = sha256_hex(b"idx");
        fs::write(
            cache_dir.join("ready.json"),
            format!("{{\"bytes\":5,\"index\":\"{index_hash}\"}}"),
        )
        .unwrap();
        assert!(texture_cache_ready(&cache_dir));
        assert_eq!(
            texture_cache_dir(&dir.join("pe/conversion-report.json"), &no_backup),
            Some(cache_dir.clone())
        );
        fs::write(cache_dir.join("textures.bin"), b"wrong-size").unwrap();
        assert!(!texture_cache_ready(&cache_dir));
        fs::write(cache_dir.join("textures.bin"), b"12345").unwrap();

        fs::create_dir_all(root.join("MobileHud")).unwrap();
        fs::write(root.join("MobileHud/A.rawimg"), vec![0u8; 20]).unwrap();
        fs::write(root.join("MobileHud/Skip.rawimg"), vec![0u8; 20]).unwrap();
        fs::create_dir_all(root.join("MobileMenu")).unwrap();
        fs::write(root.join("MobileMenu/Missing.rawimg"), vec![0u8; 20]).unwrap();
        let cs = br#"{"assets":{"MobileHud/A":{},"MobileHud/Skip":{},"MobileHud/BPopup":{},"MobileMenu/Missing":{}}}"#;
        let aliases = br#"{"MobileHud/AliasA":"MobileHud/A"}"#;
        let extras = br#"{"Extra/One":{}}"#;
        let tsv = pe_art_index(&root, &root.join("extras"), cs, aliases, extras).unwrap();
        assert!(tsv.contains("MobileHud/A\t"));
        let skip_line = tsv
            .lines()
            .find(|l| l.starts_with("MobileHud/Skip\t"))
            .unwrap();
        assert!(
            skip_line.ends_with("/MobileMenu/Missing.rawimg"),
            "excluded sprite must use fallback, got {skip_line}"
        );
        assert!(tsv.contains("Extra/One\t"));
        assert!(tsv.contains("MobileHud/AliasA\t"));
        assert!(tsv.contains("MobileHud/BPopup\t"));
        fs::remove_dir_all(dir).unwrap();
    }
}

#[cfg(test)]
mod real_asset_tests {
    use super::*;

    #[test]
    fn bundled_manifests_prepare_workspace_and_pe_index() {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../../..");
        let layout =
            fs::read(root.join("android/app/src/main/res/raw/pe_texture_layout.tsv")).unwrap();
        let inv = fs::read(root.join("android/app/src/main/res/raw/pe_conversion_inventory.json"))
            .unwrap();
        let cs =
            fs::read(root.join("managed/MobileLauncher.Gameplay/Assets/APK-SPRITES.json")).unwrap();
        let aliases =
            fs::read(root.join("managed/MobileLauncher.Gameplay/Assets/asset-aliases.json"))
                .unwrap();
        let extras =
            fs::read(root.join("android/app/src/main/assets/mobile-controls/pe-extras.json"))
                .unwrap();

        let dir = std::env::temp_dir().join(format!("tml-real-manifest-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let summary = prepare_workspace(&dir, &layout, &inv, &cs).unwrap();
        let parsed = parse_json(summary.as_bytes()).unwrap();
        let control_names = parsed.get("controlSprites").unwrap().as_array().unwrap();
        assert_eq!(control_names.len(), 282);
        assert_eq!(
            parsed
                .get("generatedUiTextures")
                .unwrap()
                .as_array()
                .unwrap()
                .len(),
            63
        );
        let cr = fs::read(dir.join("control-recipes")).unwrap();
        assert_eq!(u32::from_le_bytes(cr[0..4].try_into().unwrap()), 1);
        assert_eq!(u32::from_le_bytes(cr[4..8].try_into().unwrap()), 282);

        // PE art index should build without panicking or missing fallback keys.
        let pe_root = dir.join("pe/mobile-controls");
        fs::create_dir_all(&pe_root).unwrap();
        // Even with empty art root, extras and Missing must supply paths without error once
        // MobileMenu/Missing is backed by an extra drawing in pe-extras.json.
        fs::create_dir_all(pe_root.join("MobileMenu")).unwrap();
        fs::write(pe_root.join("MobileMenu/Missing.rawimg"), vec![0u8; 20]).unwrap();
        let tsv = pe_art_index(&pe_root, &dir.join("extras"), &cs, &aliases, &extras).unwrap();
        assert!(tsv.lines().count() >= 282);
        fs::remove_dir_all(dir).unwrap();
    }
}
