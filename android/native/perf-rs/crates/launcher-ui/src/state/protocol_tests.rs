use super::*;

#[test]
fn gog_decodes_both_phases_and_rejects_incomplete_payloads() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    for ready in [false, true] {
        let mut buf = vec![15];
        buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
        buf.extend_from_slice(&[24, 0]);
        string(&mut buf, "GOG");
        buf.extend_from_slice(&[1, 1, 0]);
        for _ in 0..6 {
            string(&mut buf, "");
        }
        buf.extend_from_slice(&[0; 11]);
        buf.extend_from_slice(&900i32.to_le_bytes());
        buf.extend_from_slice(&[ready as u8, 0, 0]);
        string(&mut buf, "");
        if ready {
            string(&mut buf, "account");
            string(&mut buf, "connected");
            buf.push(1);
            for _ in 0..5 {
                string(&mut buf, "label");
            }
            buf.extend_from_slice(&2u32.to_le_bytes());
            string(&mut buf, "123");
            string(&mut buf, "1.4");
            string(&mut buf, "GOG backup");
            string(&mut buf, "en");
            buf.extend_from_slice(&1_500_000i64.to_le_bytes());
            buf.push(1);
            string(&mut buf, "456");
            string(&mut buf, "");
            string(&mut buf, "Fallback name");
            string(&mut buf, "de");
            buf.extend_from_slice(&0i64.to_le_bytes());
            buf.push(0);
        } else {
            string(&mut buf, "");
            for _ in 0..6 {
                string(&mut buf, "label");
            }
        }
        let LibraryPayload::Gog(s) = UiState::decode(&buf).unwrap().library else {
            panic!()
        };
        assert_eq!(s.ready, ready);
        if ready {
            assert_eq!(s.installers[0].action, "gog.selectInstaller:123");
            assert_eq!(s.installers[0].label, "1.4 · en · 2 MB");
            assert_eq!(s.installers[1].label, "Fallback name · de · 0 MB");
        } else {
            assert_eq!(s.labels[1], "label GOG");
        }
        buf.pop();
        assert!(UiState::decode(&buf).is_none());
    }
}

#[test]
fn rejects_retired_steam_screen_id() {
    let mut buf = vec![15];
    buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
    buf.extend_from_slice(&[23, 0]);
    buf.extend_from_slice(&[0; 128]);
    assert!(UiState::decode(&buf).is_none());
}

#[test]
fn save_pages_decode_formatted_cards_selected_banks_and_item_details() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    fn item(buf: &mut Vec<u8>, slot: i32, sprite: u64, name: &str) {
        buf.extend_from_slice(&slot.to_le_bytes());
        buf.extend_from_slice(&sprite.to_le_bytes());
        buf.extend_from_slice(&1i32.to_le_bytes());
        buf.push(0);
        string(buf, name);
        for text in ["Section", "Location", "Tip", "Source", "Prefix", "Bonus"] {
            string(buf, text);
        }
        buf.extend_from_slice(&1i32.to_le_bytes());
        buf.extend_from_slice(&0i32.to_le_bytes());
        buf.extend_from_slice(&[0; 3]);
        buf.extend_from_slice(&1i32.to_le_bytes());
    }
    #[allow(clippy::too_many_arguments)]
    fn entry(
        buf: &mut Vec<u8>,
        file: &str,
        name: &str,
        favorite: bool,
        readable: bool,
        mode: i32,
        seconds: i64,
        width: i32,
        height: i32,
        difficulty: &str,
        hp_or_date: &str,
        mp_or_seed: &str,
        sprite: u64,
    ) {
        string(buf, file);
        string(buf, name);
        buf.push(favorite as u8);
        buf.push(readable as u8);
        for flag in [readable, !readable, false, false, false] {
            buf.push(flag as u8);
        }
        buf.extend_from_slice(&mode.to_le_bytes());
        buf.extend_from_slice(&seconds.to_le_bytes());
        buf.extend_from_slice(&width.to_le_bytes());
        buf.extend_from_slice(&height.to_le_bytes());
        string(buf, difficulty);
        string(buf, hp_or_date);
        string(buf, mp_or_seed);
        for (slot, wing) in [(5i32, 77u64), (7i32, 88u64)] {
            buf.extend_from_slice(&slot.to_le_bytes());
            buf.extend_from_slice(&wing.to_le_bytes());
        }
        buf.extend_from_slice(&sprite.to_le_bytes());
        for layer in 0..26u64 {
            buf.extend_from_slice(&(layer + 100).to_le_bytes());
        }
        for color in 0..7i32 {
            buf.extend_from_slice(&color.to_le_bytes());
        }
    }
    for page in [8, 9] {
        let mut buf = vec![15];
        buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
        buf.extend_from_slice(&[page, 0]);
        string(&mut buf, "Library");
        buf.extend_from_slice(&[1, 1, 0]);
        for _ in 0..6 {
            string(&mut buf, "");
        }
        buf.extend_from_slice(&[0; 11]);
        buf.extend_from_slice(&[(page == 8) as u8, 1]);
        string(&mut buf, "");
        buf.push(0);
        buf.extend_from_slice(&[0, 1]);
        string(&mut buf, "draft");
        let mut labels = vec![String::new(); 94];
        labels[79] = "Classic-L".into();
        labels[80] = "Mediumcore-L".into();
        labels[81] = "Hardcore-L".into();
        labels[82] = "Journey-L".into();
        labels[83] = "Expert-L".into();
        labels[84] = "Master-L".into();
        labels[85] = "Revengeance-L".into();
        labels[86] = "Death-L".into();
        labels[87] = "Small-L".into();
        labels[88] = "Medium-L".into();
        labels[89] = "Large-L".into();
        labels[90] = "Custom-L".into();
        labels[91] = "Unreadable player-L".into();
        labels[92] = "Unreadable world-L".into();
        labels[93] = "Dash-L".into();
        buf.extend_from_slice(&(labels.len() as u32).to_le_bytes());
        for label in &labels {
            string(&mut buf, label);
        }
        buf.extend_from_slice(&[0; 13 * 8]);
        string(&mut buf, "example");
        string(&mut buf, "map.rgba");
        buf.extend_from_slice(&6400u32.to_le_bytes());
        buf.extend_from_slice(&2400u32.to_le_bytes());
        buf.extend_from_slice(&[0, 1]);
        buf.extend_from_slice(&0.5f32.to_le_bytes());
        buf.extend_from_slice(&0.25f32.to_le_bytes());
        buf.extend_from_slice(&1i32.to_le_bytes());
        buf.extend_from_slice(&[0, 0]);
        buf.extend_from_slice(&3u32.to_le_bytes());
        buf.extend_from_slice(&2i32.to_le_bytes());
        buf.extend_from_slice(&1u32.to_le_bytes());
        item(&mut buf, 4, 22, "Bank2");
        buf.extend_from_slice(&1i32.to_le_bytes());
        buf.extend_from_slice(&2u32.to_le_bytes());
        item(&mut buf, 5, 11, "Bank1High");
        item(&mut buf, 2, 10, "Bank1Low");
        buf.extend_from_slice(&0i32.to_le_bytes());
        buf.extend_from_slice(&1u32.to_le_bytes());
        item(&mut buf, 0, 1, "Inventory");
        string(&mut buf, "example");
        buf.extend_from_slice(&3u32.to_le_bytes());
        entry(
            &mut buf, "example", "Example", true, true, 1, 3661, 6400, 2400, "", "2024/1/2", "555",
            42,
        );
        entry(
            &mut buf, "broken", "Broken", false, false, -1, 0, 0, 0, "", "", "", 0,
        );
        entry(
            &mut buf, "modded", "Modded", false, true, 0, 0, 4200, 1200, "Death", "2024/1/3",
            "seed", 7,
        );
        let state = UiState::decode(&buf).expect("save page");
        let LibraryPayload::Saves(saves) = state.library else {
            panic!("expected saves")
        };
        assert_eq!(saves.is_player, page == 8);
        assert_eq!(saves.group, 1);
        assert_eq!(saves.map_path, "map.rgba");
        assert_eq!(saves.map_size, (6400, 2400));
        assert!(saves.catalog);
        assert_eq!(saves.draft, "draft");
        assert_eq!(
            saves
                .contents
                .iter()
                .map(|item| item.sprite)
                .collect::<Vec<_>>(),
            vec![10, 11, 22]
        );
        assert_eq!(saves.contents[0].slot, 2);
        assert_eq!(saves.contents[0].section, "Section");
        assert_eq!(saves.contents[2].name, "Bank2");
        assert_eq!(saves.items.len(), 3);
        let first = &saves.items[0];
        assert!(first.selected && first.favorite && first.readable && first.can_rename);
        assert!(!first.partial && !first.special);
        assert_eq!(
            first.difficulty,
            if page == 8 {
                "Mediumcore-L"
            } else {
                "Expert-L"
            }
        );
        assert_eq!(
            first.duration_or_size,
            if page == 8 { "01:01:01" } else { "Medium-L" }
        );
        assert_eq!(first.hp_or_date, "2024/1/2");
        assert_eq!(first.mp_or_seed, "555");
        assert_eq!(first.dimensions, "6400 × 2400");
        assert_eq!(first.sprite, 42);
        assert_eq!(first.wings, [(5, 77), (7, 88)]);
        assert_eq!(first.layers[0], 100);
        assert_eq!(first.colors[0], 0);
        let second = &saves.items[1];
        assert!(!second.selected && !second.readable && second.partial);
        assert_eq!(second.difficulty, "Dash-L");
        assert_eq!(second.duration_or_size, "Dash-L");
        assert_eq!(second.hp_or_date, "Dash-L");
        assert_eq!(second.mp_or_seed, if page == 8 { "Dash-L" } else { "" });
        assert_eq!(
            second.dimensions,
            if page == 8 {
                "Unreadable player-L"
            } else {
                "Unreadable world-L"
            }
        );
        let third = &saves.items[2];
        assert!(!third.selected && third.readable && third.special);
        assert_eq!(third.difficulty, "Death-L");
        assert_eq!(
            third.duration_or_size,
            if page == 8 { "00:00:00" } else { "Small-L" }
        );
        assert_eq!(third.dimensions, "4200 × 1200");
        buf.pop();
        assert!(UiState::decode(&buf).is_none());
    }
}

#[test]
fn versions_keep_the_font_key_and_each_download_status() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    let mut buf = vec![15];
    buf.extend_from_slice(&1234u64.to_le_bytes());
    buf.extend_from_slice(&[1, 1, 1, 1]); // Terraria, dark, motion, clear
    buf.extend_from_slice(&[0; 9 * 4]); // appearance parameters and four colors
    buf.extend_from_slice(&[3, 0]); // versions, no modal
    string(&mut buf, "tModLoader");
    buf.extend_from_slice(&[1, 1, 0]); // back, rail, tabs
    for _ in 0..6 {
        string(&mut buf, "");
    }
    buf.extend_from_slice(&[0; 11]); // runtime flags, two versions and progress
    for text in ["Versions", "Two releases", ""] {
        string(&mut buf, text);
    }
    buf.extend_from_slice(&[0; 7]);
    for _ in 0..16 {
        string(&mut buf, "");
    }
    buf.push(0);
    buf.extend_from_slice(&2u32.to_le_bytes());
    for (id, status, percent) in [("one", "45%", 45_i32), ("two", "", -1_i32)] {
        for text in [id, "v1", "release", "", ""] {
            string(&mut buf, text);
        }
        buf.extend_from_slice(&[0, 0]);
        string(&mut buf, "install");
        string(&mut buf, status);
        buf.extend_from_slice(&percent.to_le_bytes());
    }
    let state = UiState::decode(&buf).expect("valid catalog");
    assert_eq!(state.font_key, 1234);
    assert_eq!(state.skin, Skin::Tml);
    assert!(state.dark);
    let LibraryPayload::Catalog(cat) = state.library else {
        panic!("expected versions")
    };
    assert_eq!(cat.items[0].task_percent, 45);
    assert_eq!(cat.items[0].task_status, "45%");
    assert_eq!(cat.items[1].id, "two");
    assert!(cat.items[1].task_status.is_empty());
    assert_eq!(cat.items[1].task_percent, -1);
    buf.pop();
    assert!(UiState::decode(&buf).is_none());
}

#[test]
fn settings_search_matching_decodes_in_rust() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    fn header(buf: &mut Vec<u8>, screen_mode: u8) {
        buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
        buf.extend_from_slice(&[screen_mode, 0]);
        string(buf, "Settings");
        buf.extend_from_slice(&[1, 1, 0]);
        for _ in 0..6 {
            string(buf, "");
        }
        buf.extend_from_slice(&[0; 11]);
    }
    fn search_payload(buf: &mut Vec<u8>, deck_pocket: bool, query: &str) {
        string(buf, query);
        string(buf, "Search settings");
        buf.extend_from_slice(&0u32.to_le_bytes());
        buf.push(0);
        string(buf, "Language-L");
        string(buf, "Results-L");
        string(buf, "No matches-L");
        string(buf, "Empty-L");
        buf.push(deck_pocket as u8);
        buf.push(1);
        buf.push(0);
        buf.extend_from_slice(&2u32.to_le_bytes());
        for (source_title, title, gate, section, section_label, flag) in [
            ("Steam settings", "Steam-L", 1u8, "Storage", "Storage-L", ""),
            (
                "Performance Profile",
                "Profile-L",
                0u8,
                "Performance and runtime",
                "Performance-L",
                "adv",
            ),
        ] {
            for text in [
                source_title,
                "desc",
                "keywords",
                title,
                "desc-L",
                "keywords-L",
                section,
                section_label,
                flag,
            ] {
                string(buf, text);
            }
            buf.push(gate);
        }
        buf.extend_from_slice(&0u32.to_le_bytes());
    }

    for (deck_pocket, query, expected_title, expected_label, expected_action) in [
        (
            true,
            "steam",
            "Steam-L",
            "Storage-L",
            "settings.cat:Storage",
        ),
        (
            true,
            "profile",
            "Profile-L",
            "Performance-L",
            "settings.cat:Performance and runtime|adv",
        ),
    ] {
        let mut buf = vec![15];
        header(&mut buf, 14);
        buf.push(0);
        search_payload(&mut buf, deck_pocket, query);
        let state = UiState::decode(&buf).expect("settings search");
        let LibraryPayload::Settings(settings) = state.library else {
            panic!("expected settings")
        };
        assert_eq!(settings.panels.len(), 1);
        assert_eq!(settings.panels[0].title, "Results-L");
        assert!(matches!(
            &settings.panels[0].blocks[0],
            SettingBlock::ActionRow { title, buttons, .. }
                if title == expected_title
                    && buttons[0].label == expected_label
                    && buttons[0].action == expected_action
        ));
    }

    let mut buf = vec![15];
    header(&mut buf, 14);
    buf.push(0);
    search_payload(&mut buf, false, "steam");
    let state = UiState::decode(&buf).expect("gated search");
    let LibraryPayload::Settings(settings) = state.library else {
        panic!("expected settings")
    };
    assert!(matches!(
        &settings.panels[0].blocks[0],
        SettingBlock::Banner { text, btn_label, btn_action, .. }
            if text == "No matches-L"
                && btn_label == "Empty-L"
                && btn_action == "settings.clearSearch"
    ));
    buf.pop();
    assert!(UiState::decode(&buf).is_none());
}

#[test]
fn logs_decode_classifies_lines_in_rust() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    let mut buf = vec![15];
    buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
    buf.extend_from_slice(&[16, 0]);
    string(&mut buf, "Logs");
    buf.extend_from_slice(&[1, 1, 0]);
    for _ in 0..6 {
        string(&mut buf, "");
    }
    buf.extend_from_slice(&[0; 11]);
    buf.extend_from_slice(&[1, 2]);
    for text in [
        "Refresh", "Copy", "Game", "Crash", "Launcher", "All", "Error", "Warn", "Info", "Empty",
    ] {
        string(&mut buf, text);
    }
    let lines = ["[Error] bad", "[Warn] slow", "[Info] ok", "  D  ", "plain"];
    buf.extend_from_slice(&(lines.len() as u32).to_le_bytes());
    for line in lines {
        string(&mut buf, line);
    }
    let state = UiState::decode(&buf).expect("logs");
    let LibraryPayload::Logs(logs) = state.library else {
        panic!("expected logs")
    };
    assert!(logs.loading);
    assert_eq!(logs.filter, 2);
    assert_eq!(
        logs.lines.iter().map(|line| line.level).collect::<Vec<_>>(),
        vec![3, 2, 1, 4, 0]
    );
    assert_eq!(logs.lines[0].text, "[Error] bad");
    buf.pop();
    assert!(UiState::decode(&buf).is_none());
}

#[test]
fn workshop_decode_ranks_raw_items_and_keeps_original_order_indices() {
    fn string(buf: &mut Vec<u8>, value: &str) {
        buf.extend_from_slice(&(value.len() as u32).to_le_bytes());
        buf.extend_from_slice(value.as_bytes());
    }
    fn payload(buf: &mut Vec<u8>, keep_server_sort: bool) {
        buf.extend_from_slice(&[0, 0, 0, 0, keep_server_sort as u8]);
        string(buf, "magic");
        string(buf, "default");
        buf.extend_from_slice(&[0; 3 * 4]);
        for _ in 0..10 {
            string(buf, "");
        }
        buf.extend_from_slice(&0u32.to_le_bytes());
        buf.extend_from_slice(&2u32.to_le_bytes());
        for (id, workshop_name, title, rank_title, rank_internal_name, subscriptions, votes_up) in [
            ("other", "", "Other", "Other", "", 0i64, 0i64),
            ("magic", "Magic", "Magic", "Magic", "", 10i64, 2i64),
        ] {
            for text in [id, workshop_name, title, "", "", "", "", "", "", ""] {
                string(buf, text);
            }
            buf.extend_from_slice(&[0, 1]);
            buf.extend_from_slice(&0u64.to_le_bytes());
            buf.extend_from_slice(&0u64.to_le_bytes());
            string(buf, rank_title);
            string(buf, rank_internal_name);
            buf.extend_from_slice(&subscriptions.to_le_bytes());
            buf.extend_from_slice(&votes_up.to_le_bytes());
        }
    }
    for (keep_server_sort, expected) in [(false, vec![1, 0]), (true, vec![0, 1])] {
        let mut buf = vec![15];
        buf.extend_from_slice(&[0; 8 + 4 + 9 * 4]);
        buf.extend_from_slice(&[19, 0]);
        string(&mut buf, "Workshop");
        buf.extend_from_slice(&[1, 1, 0]);
        for _ in 0..6 {
            string(&mut buf, "");
        }
        buf.extend_from_slice(&[0; 11]);
        payload(&mut buf, keep_server_sort);
        let state = UiState::decode(&buf).expect("workshop");
        let LibraryPayload::Workshop(ws) = state.library else {
            panic!("expected workshop")
        };
        assert_eq!(ws.query, "magic");
        assert_eq!(ws.keep_server_sort, keep_server_sort);
        assert_eq!(ws.rank_order, expected);
        assert_eq!(ws.items[1].rank_title, "Magic");
        assert_eq!(ws.items[1].subscriptions, 10);
        assert_eq!(ws.items[1].votes_up, 2);
    }
}

#[test]
fn kotlin_download_snapshot_preserves_fields_and_rejects_truncation() {
    let mut bytes: Vec<u8> =
        include_str!("../../../../../../app/src/test/resources/protocol/download-v15.hex")
            .split_whitespace()
            .map(|v| u8::from_str_radix(v, 16).unwrap())
            .collect();
    let state = UiState::decode(&bytes).unwrap();
    assert_eq!(state.font_key, 0x0102030405060708);
    assert_eq!(state.flow_colors, [0x123456, 0, 0, 0]);
    let labels = include_str!("fixtures/zh-CN.txt")
        .lines()
        .collect::<Vec<_>>();
    assert_eq!(state.page_title, labels[0]);
    assert_eq!(state.download_major, 11);
    assert_eq!(state.download_progress, -1);
    assert_eq!(state.s_dl_status, "Прогресс");
    assert_eq!(state.s_dl_subtitle, ".NET 11");
    assert_eq!(state.s_dl_cancel, labels[1]);
    for end in 0..bytes.len() {
        assert!(UiState::decode(&bytes[..end]).is_none());
    }
    bytes[0] = 255;
    assert!(UiState::decode(&bytes).is_none());
}
