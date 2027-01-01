//! Workshop title normalization, search scoring, and stable ranking.
use super::WorkshopCardItem;
use std::cmp::Ordering;

mod nfkc;

fn normalize(text: &str) -> String {
    nfkc::normalize(text)
        .to_lowercase()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn compact(text: &str) -> String {
    text.chars()
        .filter(|&ch| !ch.is_whitespace() && !nfkc::is_punctuation(ch))
        .collect()
}

fn remove_ci_block(mut text: String, prefix: &str, suffix: &str) -> String {
    let prefix = prefix.to_ascii_lowercase();
    let suffix = suffix.to_ascii_lowercase();
    loop {
        let lower = text.to_ascii_lowercase();
        let Some(start) = lower.find(&prefix) else {
            break;
        };
        let search_from = start + prefix.len();
        let Some(relative) = lower[search_from..].find(&suffix) else {
            break;
        };
        let end = search_from + relative + suffix.len();
        text.replace_range(start..end, "");
    }
    text
}

fn remove_item_tags(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'[' && i + 1 < bytes.len() {
            let kind = bytes[i + 1].to_ascii_lowercase();
            if kind == b'i' || kind == b'g' {
                let mut colon = i + 2;
                if colon < bytes.len() && bytes[colon] == b'/' {
                    let mut scan = colon + 1;
                    while scan < bytes.len() && bytes[scan] != b':' && bytes[scan] != b']' {
                        scan += 1;
                    }
                    if scan < bytes.len() && bytes[scan] == b':' {
                        colon = scan;
                    }
                }
                if colon < bytes.len() && bytes[colon] == b':' {
                    let mut end = colon + 1;
                    while end < bytes.len() && bytes[end] != b']' {
                        end += 1;
                    }
                    if end < bytes.len() && end > colon + 1 {
                        i = end + 1;
                        continue;
                    }
                }
            }
        }
        let ch = text[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn unwrap_named_tags(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'[' && i + 2 < bytes.len() && bytes[i + 2] == b':' {
            let kind = bytes[i + 1].to_ascii_lowercase();
            if kind == b'n' || kind == b'a' {
                if let Some(relative) = bytes[i + 3..].iter().position(|&byte| byte == b']') {
                    let end = i + 3 + relative;
                    out.push_str(&text[i + 3..end]);
                    i = end + 1;
                    continue;
                }
            }
        }
        let ch = text[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn color_open_len(chars: &[char], start: usize) -> Option<usize> {
    if chars.get(start) != Some(&'[')
        || chars.get(start + 1).map(|c| c.to_ascii_lowercase()) != Some('c')
        || chars.get(start + 2) != Some(&'/')
    {
        return None;
    }
    let mut digits = 0;
    while chars
        .get(start + 3 + digits)
        .is_some_and(|c| c.is_ascii_hexdigit())
    {
        digits += 1;
    }
    if (digits == 6 || digits == 8) && chars.get(start + 3 + digits) == Some(&':') {
        Some(3 + digits + 1)
    } else {
        None
    }
}

const BB_TAGS: [&str; 19] = [
    "strike", "spoiler", "noparse", "olist", "quote", "table", "code", "list", "h1", "h2", "h3",
    "url", "b", "i", "u", "*", "tr", "th", "td",
];
const BB_EXTRA_TAGS: [&str; 1] = ["hr"];

fn bb_tag_len(chars: &[char], start: usize) -> Option<(bool, &'static str, usize)> {
    if chars.get(start) != Some(&'[') {
        return None;
    }
    let mut pos = start + 1;
    let closing = chars.get(pos) == Some(&'/');
    if closing {
        pos += 1;
    }
    let begins: String = chars[pos..].iter().take(8).collect();
    let lower = begins.to_ascii_lowercase();
    let mut matched: Option<&'static str> = None;
    for tag in BB_TAGS.iter().chain(BB_EXTRA_TAGS.iter()) {
        if lower.starts_with(tag)
            && matched
                .map(|existing| tag.len() > existing.len())
                .unwrap_or(true)
        {
            matched = Some(tag);
        }
    }
    let tag = matched?;
    let after_tag = pos + tag.chars().count();
    match chars.get(after_tag) {
        Some(']') => Some((closing, tag, after_tag + 1 - start)),
        Some('=') => {
            let mut end = after_tag + 1;
            while end < chars.len() && chars[end] != ']' {
                end += 1;
            }
            if end < chars.len() {
                Some((closing, tag, end + 1 - start))
            } else {
                None
            }
        }
        _ => None,
    }
}

fn append_char(out: &mut String, consecutive_newlines: &mut usize, ch: char) {
    if ch == '\n' {
        if out.is_empty() || *consecutive_newlines >= 2 {
            return;
        }
        *consecutive_newlines += 1;
        out.push('\n');
    } else {
        *consecutive_newlines = 0;
        out.push(ch);
    }
}

fn append_text(out: &mut String, consecutive_newlines: &mut usize, text: &str) {
    for ch in text.chars() {
        append_char(out, consecutive_newlines, ch);
    }
}

fn strip_terraria_and_bb_code(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    let text = raw.replace("\r\n", "\n").replace('\r', "\n");
    let text = remove_ci_block(
        text,
        "[quote=GithubActions(Don't Modify)]Version Summary:",
        "[/quote]",
    );
    let text = remove_ci_block(text, "[img]", "[/img]");
    let text = remove_item_tags(&text);
    let text = unwrap_named_tags(&text);
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut consecutive_newlines = 0usize;
    let mut color_depth = 0usize;
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if ch == '\\' && i + 1 < chars.len() && (chars[i + 1] == ']' || chars[i + 1] == '[') {
            append_char(&mut out, &mut consecutive_newlines, chars[i + 1]);
            i += 2;
            continue;
        }
        if ch == '[' {
            if let Some(len) = color_open_len(&chars, i) {
                color_depth += 1;
                i += len;
                continue;
            }
            if let Some((closing, tag, len)) = bb_tag_len(&chars, i) {
                match tag {
                    "*" => {
                        if !out.is_empty() && consecutive_newlines == 0 {
                            append_char(&mut out, &mut consecutive_newlines, '\n');
                        }
                        append_text(&mut out, &mut consecutive_newlines, "• ");
                    }
                    "hr" => {
                        if !closing {
                            if !out.is_empty() && consecutive_newlines == 0 {
                                append_char(&mut out, &mut consecutive_newlines, '\n');
                            }
                            append_text(&mut out, &mut consecutive_newlines, "────────");
                            append_char(&mut out, &mut consecutive_newlines, '\n');
                        }
                    }
                    "b" | "i" | "u" | "strike" | "h1" | "h2" | "h3" | "url" | "code" => {
                        let heading = tag.starts_with('h');
                        if heading && !out.is_empty() && consecutive_newlines == 0 {
                            append_char(&mut out, &mut consecutive_newlines, '\n');
                        }
                    }
                    "tr" => {
                        if closing && !out.is_empty() && consecutive_newlines == 0 {
                            append_char(&mut out, &mut consecutive_newlines, '\n');
                        }
                    }
                    "td" | "th" => {
                        if closing {
                            append_text(&mut out, &mut consecutive_newlines, "  ");
                        }
                    }
                    _ => {}
                }
                i += len;
                continue;
            }
        }
        if ch == ']' && color_depth > 0 {
            color_depth -= 1;
            i += 1;
            continue;
        }
        append_char(&mut out, &mut consecutive_newlines, ch);
        i += 1;
    }
    out.trim_end().to_string()
}

pub(super) fn score_workshop_match(
    raw_title: &str,
    raw_internal_name: &str,
    subs: i64,
    votes: i64,
    query: &str,
) -> f64 {
    let term = normalize(&strip_terraria_and_bb_code(query));
    if term.is_empty() {
        return 0.0;
    }
    let key = compact(&term);
    let terms: Vec<&str> = term.split(' ').filter(|part| !part.is_empty()).collect();
    let title = normalize(&strip_terraria_and_bb_code(raw_title));
    let name = compact(&title);
    let internal = normalize(raw_internal_name);
    let internal_compact = compact(&internal);
    let safe_subs = subs.max(0) as f64;
    let safe_votes = votes.max(0) as f64;
    let title_score =
        if title == term || (!key.is_empty() && (name == key || internal_compact == key)) {
            50.0
        } else if !key.is_empty()
            && (name.starts_with(&key)
                || title.starts_with(&term)
                || internal_compact.starts_with(&key))
        {
            40.0
        } else if !terms.is_empty() && terms.iter().all(|part| title.contains(part)) {
            30.0
        } else if !key.is_empty() && (name.contains(&key) || internal_compact.contains(&key)) {
            20.0
        } else {
            0.0
        };
    title_score + (1.0 + safe_subs).ln() * 3.5 + (1.0 + safe_votes).ln() * 1.5
}

pub(super) fn rank_workshop_indices(
    items: &[WorkshopCardItem],
    query: &str,
    keep_server_sort: bool,
) -> Vec<usize> {
    let order: Vec<usize> = (0..items.len()).collect();
    if query.trim().is_empty() || keep_server_sort {
        return order;
    }
    let mut scored: Vec<(usize, f64, i64)> = items
        .iter()
        .enumerate()
        .map(|(index, item)| {
            let subs = item.subscriptions.max(0);
            (
                index,
                score_workshop_match(
                    &item.rank_title,
                    &item.rank_internal_name,
                    item.subscriptions,
                    item.votes_up,
                    query,
                ),
                subs,
            )
        })
        .collect();
    scored.sort_by(|left, right| {
        right
            .1
            .partial_cmp(&left.1)
            .unwrap_or(Ordering::Equal)
            .then_with(|| right.2.cmp(&left.2))
    });
    scored.into_iter().map(|(index, _, _)| index).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn locale_fixture(key: &str) -> String {
        include_str!("../../../../../../app/src/test/resources/i18n/launcher.properties")
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .expect("locale fixture key")
            .to_string()
    }

    fn card(id: &str, title: &str, internal: &str, subs: i64, votes: i64) -> WorkshopCardItem {
        WorkshopCardItem {
            id: id.into(),
            workshop_name: internal.into(),
            title: title.into(),
            rank_title: title.into(),
            rank_internal_name: internal.into(),
            subscriptions: subs,
            votes_up: votes,
            ..Default::default()
        }
    }

    #[test]
    fn scoring_matches_kotlin_unicode_and_markup_fixtures() {
        let query = "  Magic\t Storage  ";
        assert_eq!(
            score_workshop_match("[b]ＭＡＧＩＣ[/b]  storage", "", 0, 0, query),
            50.0
        );
        assert_eq!(
            score_workshop_match(
                &locale_fixture("workshopName"),
                "Magic_Storage",
                0,
                0,
                query
            ),
            50.0
        );
        assert_eq!(
            score_workshop_match("Magic-Storage Plus", "", 0, 0, query),
            40.0
        );
        assert_eq!(
            score_workshop_match("Storage for Magic", "", 0, 0, query),
            30.0
        );
        assert_eq!(score_workshop_match("Unrelated", "", 0, 0, query), 0.0);
        assert_eq!(
            score_workshop_match("Magic\u{2010}Storage", "", 0, 0, query),
            50.0
        );
        assert_eq!(score_workshop_match("\u{FB01}le", "", 0, 0, "file"), 50.0);
        assert_eq!(
            score_workshop_match(&format!("Cafe\u{0301} Mod"), "", 0, 0, "caf\u{00E9}"),
            40.0
        );
    }

    #[test]
    fn scoring_ranks_flagship_mods_and_internal_names() {
        let fake_clone = score_workshop_match("Calamity", "", 0, 0, "calamity");
        let unrelated_giant =
            score_workshop_match("Unrelated Giant Mod", "", 2_000_000, 40_000, "calamity");
        let real_calamity = score_workshop_match(
            "[c/FF4444:Calamity Mod]",
            "CalamityMod",
            3_000_000,
            80_000,
            "calamity",
        );
        let wrath = score_workshop_match(
            "Calamity: Wrath of the Gods",
            "NoxusBoss",
            1_500_000,
            25_000,
            "calamity",
        );
        assert!(real_calamity > fake_clone);
        assert!(real_calamity > unrelated_giant);
        assert!(wrath > unrelated_giant);
        let wrath_by_internal = score_workshop_match(
            "Calamity: Wrath of the Gods",
            "NoxusBoss",
            1_500_000,
            25_000,
            "NoxusBoss",
        );
        let calamity_by_internal = score_workshop_match(
            "Calamity Mod",
            "CalamityMod",
            3_000_000,
            80_000,
            "NoxusBoss",
        );
        assert!(wrath_by_internal > calamity_by_internal);
    }

    #[test]
    fn ranking_preserves_server_order_and_stable_ties() {
        let items = vec![
            card("other", "Other", "", 0, 0),
            card("magic", "Magic", "", 0, 0),
            card("magic-tied", "Magic", "", 0, 0),
        ];
        assert_eq!(rank_workshop_indices(&items, "Magic", true), vec![0, 1, 2]);
        assert_eq!(rank_workshop_indices(&items, "   ", false), vec![0, 1, 2]);
        assert_eq!(rank_workshop_indices(&items, "Magic", false), vec![1, 2, 0]);
        assert_eq!(
            score_workshop_match("[b]Magic[/b]", "", 0, 0, "magic"),
            50.0
        );
        assert_eq!(
            score_workshop_match(
                "[i:123]Magic [n:Player] [url=x]Storage[/url]",
                "",
                0,
                0,
                "magic storage"
            ),
            30.0
        );
    }
}
