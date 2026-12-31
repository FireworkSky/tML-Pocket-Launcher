//! Settings search matching and diagnostic log classification.
use super::{SettingBlock, SettingBtn, SettingPanel};

pub(super) const SEARCH_GATE_DECK_POCKET: u8 = 1;
pub(super) const SEARCH_GATE_MODERN_SDK: u8 = 2;
pub(super) const SEARCH_GATE_MULTIPLE_RUNTIMES: u8 = 3;

#[derive(Clone, Debug, Default)]
pub(super) struct SearchHit {
    pub source_title: String,
    pub source_desc: String,
    pub source_keywords: String,
    pub title: String,
    pub desc: String,
    pub keywords: String,
    pub section: String,
    pub section_label: String,
    pub flag: String,
    pub gate: u8,
}

#[derive(Clone, Copy, Debug, Default)]
pub(super) struct SearchPlatform {
    pub deck_pocket: bool,
    pub modern_sdk: bool,
    pub multiple_runtimes: bool,
}

fn gate_allows(gate: u8, platform: SearchPlatform) -> bool {
    match gate {
        SEARCH_GATE_DECK_POCKET => platform.deck_pocket,
        SEARCH_GATE_MODERN_SDK => platform.modern_sdk,
        SEARCH_GATE_MULTIPLE_RUNTIMES => platform.multiple_runtimes,
        _ => true,
    }
}

fn contains_case_insensitive(haystack: &str, needle_lower: &str) -> bool {
    if needle_lower.is_empty() {
        return true;
    }
    haystack.to_lowercase().contains(needle_lower)
}

fn search_hit_matches(
    hit: &SearchHit,
    query_lower: &str,
    platform: SearchPlatform,
    language_label_lower: &str,
) -> bool {
    if !gate_allows(hit.gate, platform) {
        return false;
    }
    if hit.source_title == "System language"
        && contains_case_insensitive(language_label_lower, query_lower)
    {
        return true;
    }
    [
        hit.source_title.as_str(),
        hit.source_desc.as_str(),
        hit.source_keywords.as_str(),
        hit.title.as_str(),
        hit.desc.as_str(),
        hit.keywords.as_str(),
    ]
    .iter()
    .any(|text| contains_case_insensitive(text, query_lower))
}

pub(super) fn build_search_panel(
    query: &str,
    hits: &[SearchHit],
    platform: SearchPlatform,
    language_label: &str,
    results_title: String,
    no_matches: String,
    empty_label: String,
) -> SettingPanel {
    let query_lower = query.to_lowercase();
    let language_label_lower = language_label.to_lowercase();
    let mut panel = SettingPanel {
        title: results_title,
        ..Default::default()
    };
    let matched: Vec<&SearchHit> = hits
        .iter()
        .filter(|hit| search_hit_matches(hit, &query_lower, platform, &language_label_lower))
        .collect();
    if matched.is_empty() {
        panel.blocks.push(SettingBlock::Banner {
            text: no_matches,
            tone: 0,
            btn_label: empty_label,
            btn_action: "settings.clearSearch".into(),
        });
    } else {
        for hit in matched {
            let action = if hit.flag.is_empty() {
                format!("settings.cat:{}", hit.section)
            } else {
                format!("settings.cat:{}|{}", hit.section, hit.flag)
            };
            panel.blocks.push(SettingBlock::ActionRow {
                title: hit.title.clone(),
                detail: hit.desc.clone(),
                icon: 255,
                badge: String::new(),
                buttons: vec![SettingBtn {
                    label: hit.section_label.clone(),
                    action,
                    style: 2,
                    enabled: true,
                }],
            });
        }
    }
    panel
}

fn regex_whitespace(byte: u8) -> bool {
    matches!(byte, b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r')
}

fn contains_spaced_letter(lower: &str, letter: u8) -> bool {
    let bytes = lower.as_bytes();
    bytes.windows(3).any(|window| {
        window[1] == letter && regex_whitespace(window[0]) && regex_whitespace(window[2])
    })
}

fn contains_bracket_wildcard(lower: &str, tail: &str) -> bool {
    for (start, _) in lower.match_indices('[') {
        let after = &lower[start + 1..];
        let mut chars = after.chars();
        if let Some(ch) = chars.next() {
            if ch != '\n' && ch != '\r' && after[ch.len_utf8()..].starts_with(tail) {
                return true;
            }
        }
    }
    false
}

pub(super) fn classify_log_line(line: &str) -> u8 {
    let lower = line.to_ascii_lowercase();
    if lower.contains("exception")
        || lower.contains("[error]")
        || lower.contains("[fatal]")
        || lower.contains("[assert]")
        || contains_spaced_letter(&lower, b'e')
        || contains_spaced_letter(&lower, b'f')
        || lower.contains("[sdl error]")
        || contains_bracket_wildcard(&lower, "net error]")
        || lower.contains("[stderr]")
        || lower.contains("[crash]")
    {
        return 3;
    }
    if lower.contains("[warn]")
        || lower.contains("[warning]")
        || contains_spaced_letter(&lower, b'w')
        || lower.contains("[sdl warning]")
    {
        return 2;
    }
    if lower.contains("[info]")
        || contains_spaced_letter(&lower, b'i')
        || lower.contains("[sdl]")
        || contains_bracket_wildcard(&lower, "net]")
        || lower.contains("[stdout]")
        || lower.contains("[startup]")
    {
        return 1;
    }
    if lower.contains("[debug]")
        || lower.contains("[trace]")
        || lower.contains("[verbose]")
        || contains_spaced_letter(&lower, b'd')
        || contains_spaced_letter(&lower, b'v')
    {
        return 4;
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hit(
        source_title: &str,
        source_desc: &str,
        source_keywords: &str,
        title: &str,
        desc: &str,
        keywords: &str,
        section: &str,
        section_label: &str,
        flag: &str,
        gate: u8,
    ) -> SearchHit {
        SearchHit {
            source_title: source_title.into(),
            source_desc: source_desc.into(),
            source_keywords: source_keywords.into(),
            title: title.into(),
            desc: desc.into(),
            keywords: keywords.into(),
            section: section.into(),
            section_label: section_label.into(),
            flag: flag.into(),
            gate,
        }
    }

    fn panel_rows(panel: &SettingPanel) -> Vec<(&str, &str, &str, &str, u8)> {
        panel
            .blocks
            .iter()
            .filter_map(|block| match block {
                SettingBlock::ActionRow {
                    title,
                    detail,
                    buttons,
                    ..
                } => Some((
                    title.as_str(),
                    detail.as_str(),
                    buttons[0].label.as_str(),
                    buttons[0].action.as_str(),
                    buttons[0].style,
                )),
                _ => None,
            })
            .collect()
    }

    #[test]
    fn search_matching_uses_localized_fields_and_platform_gates() {
        let hits = vec![
            hit(
                "Performance Profile",
                "Power saver and Custom",
                "profile fps",
                "Perfil de rendimiento",
                "Ahorro de energía",
                "perfil fps",
                "Performance and runtime",
                "Rendimiento y tiempo de ejecución",
                "adv",
                0,
            ),
            hit(
                "Steam settings",
                "Steam downloads",
                "deck steam",
                "Ajustes de Steam",
                "Descargas de Steam",
                "deck steam",
                "Storage",
                "Almacenamiento",
                "",
                SEARCH_GATE_DECK_POCKET,
            ),
            hit(
                "Load mods in the background",
                "Keep loading mods",
                "background mods",
                "Cargar mods en segundo plano",
                "Sigue cargando mods",
                "antecedentes mods",
                "Performance and runtime",
                "Rendimiento y tiempo de ejecución",
                "",
                SEARCH_GATE_MODERN_SDK,
            ),
            hit(
                "C# component runtime",
                "Steam, GOG, mod builds and C# analysis",
                "dotnet .net runtime",
                "C# runtime",
                "Análisis C#",
                "dotnet runtime",
                "Performance and runtime",
                "Rendimiento y tiempo de ejecución",
                "adv",
                SEARCH_GATE_MULTIPLE_RUNTIMES,
            ),
            hit(
                "System language",
                "Change the launcher language",
                "language locale i18n",
                "Sistema",
                "Cambiar",
                "x",
                "Language",
                "Idioma",
                "",
                0,
            ),
        ];
        let base = SearchPlatform::default();
        let all = SearchPlatform {
            deck_pocket: true,
            modern_sdk: true,
            multiple_runtimes: true,
        };

        let panel = build_search_panel(
            "PERFIL",
            &hits,
            base,
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        let rows = panel_rows(&panel);
        assert_eq!(
            rows,
            vec![(
                "Perfil de rendimiento",
                "Ahorro de energía",
                "Rendimiento y tiempo de ejecución",
                "settings.cat:Performance and runtime|adv",
                2
            )]
        );

        let empty = build_search_panel(
            "steam",
            &hits,
            base,
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(empty.blocks.iter().any(|block| matches!(
            block,
            SettingBlock::Banner { text, btn_label, btn_action, .. }
                if text == "Sin resultados" && btn_label == "Vacío" && btn_action == "settings.clearSearch"
        )));
        let deck = build_search_panel(
            "steam",
            &hits,
            SearchPlatform {
                deck_pocket: true,
                ..Default::default()
            },
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(panel_rows(&deck)
            .iter()
            .any(|row| row.0 == "Ajustes de Steam"));

        let modern = build_search_panel(
            "background mods",
            &hits,
            SearchPlatform {
                modern_sdk: true,
                ..Default::default()
            },
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(panel_rows(&modern)
            .iter()
            .any(|row| row.0 == "Cargar mods en segundo plano"));

        let runtime = build_search_panel(
            "c# analysis",
            &hits,
            SearchPlatform {
                multiple_runtimes: true,
                ..Default::default()
            },
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(panel_rows(&runtime).iter().any(|row| row.0 == "C# runtime"));

        let legacy = build_search_panel(
            "idioma",
            &hits,
            all,
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(panel_rows(&legacy).iter().any(|row| row.0 == "Sistema"));
        let legacy_english = build_search_panel(
            "language",
            &hits,
            all,
            "Idioma",
            "Resultados".into(),
            "Sin resultados".into(),
            "Vacío".into(),
        );
        assert!(panel_rows(&legacy_english)
            .iter()
            .any(|row| row.0 == "Sistema"));
    }

    #[test]
    fn log_classification_matches_level_priority_and_patterns() {
        for line in [
            "[Error] boom",
            "[Fatal] crash",
            "[Assert] failed",
            "prefix E suffix",
            "prefix f suffix",
            "[SDL error] bad",
            "[.NET error] bad",
            "[stderr] stream",
            "[crash] trace",
            "System.Exception: failed",
            "[ERROR] mixed case",
            "[Info] then Exception",
        ] {
            assert_eq!(classify_log_line(line), 3, "line: {line}");
        }
        for line in [
            "[Warn] slow",
            "[Warning] slower",
            "[WARN] mixed case",
            "prefix W suffix",
            "[SDL warning] slow",
        ] {
            assert_eq!(classify_log_line(line), 2, "line: {line}");
        }
        for line in [
            "[Info] started",
            "[INFO] mixed case",
            "prefix I suffix",
            "[SDL] ready",
            "[.NET] ready",
            "[stdout] hello",
            "[startup] boot",
            "[Debug] ignored because info wins",
        ] {
            assert_eq!(classify_log_line(line), 1, "line: {line}");
        }
        for line in [
            "[Debug] detail",
            "[Trace] detail",
            "[Verbose] detail",
            "prefix D suffix",
            "prefix v suffix",
        ] {
            assert_eq!(classify_log_line(line), 4, "line: {line}");
        }
        assert_eq!(classify_log_line("plain log text"), 0);
        assert_eq!(classify_log_line(""), 0);
        assert_eq!(classify_log_line("E is not spaced"), 0);
        assert_eq!(classify_log_line("Exception"), 3);
    }
}
