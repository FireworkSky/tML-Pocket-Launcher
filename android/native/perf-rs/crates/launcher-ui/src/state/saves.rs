//! Save and world card formatting and inventory bank selection.
use super::StoredItem;

pub(super) const LABEL_MODE_CLASSIC: usize = 79;
pub(super) const LABEL_MODE_MEDIUMCORE: usize = 80;
pub(super) const LABEL_MODE_HARDCORE: usize = 81;
pub(super) const LABEL_MODE_JOURNEY: usize = 82;
pub(super) const LABEL_MODE_EXPERT: usize = 83;
pub(super) const LABEL_MODE_MASTER: usize = 84;
pub(super) const LABEL_DIFFICULTY_REVENGEANCE: usize = 85;
pub(super) const LABEL_DIFFICULTY_DEATH: usize = 86;
pub(super) const LABEL_SIZE_SMALL: usize = 87;
pub(super) const LABEL_SIZE_MEDIUM: usize = 88;
pub(super) const LABEL_SIZE_LARGE: usize = 89;
pub(super) const LABEL_SIZE_CUSTOM: usize = 90;
pub(super) const LABEL_UNREADABLE_PLAYER: usize = 91;
pub(super) const LABEL_UNREADABLE_WORLD: usize = 92;
pub(super) const LABEL_DASH: usize = 93;

const PIGGY_BANKS: [i32; 7] = [1, 2, 3, 4, 9, 10, 11];

fn label(labels: &[String], index: usize) -> &str {
    labels.get(index).map(String::as_str).unwrap_or("—")
}

fn is_blank(value: &str) -> bool {
    value.trim().is_empty()
}

pub(super) fn save_difficulty(is_player: bool, mode: i32, raw: &str, labels: &[String]) -> String {
    if !is_blank(raw) {
        return match raw {
            "Revengeance" => label(labels, LABEL_DIFFICULTY_REVENGEANCE).to_owned(),
            "Death" => label(labels, LABEL_DIFFICULTY_DEATH).to_owned(),
            _ => raw.to_owned(),
        };
    }
    let fallback = match (is_player, mode) {
        (true, 0) | (false, 0) => Some(LABEL_MODE_CLASSIC),
        (true, 1) => Some(LABEL_MODE_MEDIUMCORE),
        (true, 2) => Some(LABEL_MODE_HARDCORE),
        (true, 3) | (false, 3) => Some(LABEL_MODE_JOURNEY),
        (false, 1) => Some(LABEL_MODE_EXPERT),
        (false, 2) => Some(LABEL_MODE_MASTER),
        _ => None,
    };
    fallback
        .map(|index| label(labels, index).to_owned())
        .unwrap_or_else(|| label(labels, LABEL_DASH).to_owned())
}

pub(super) fn save_special(raw_difficulty: &str) -> bool {
    matches!(raw_difficulty, "Revengeance" | "Death")
}

pub(super) fn save_play_time(seconds: i64) -> String {
    format!(
        "{:02}:{:02}:{:02}",
        seconds / 3600,
        seconds / 60 % 60,
        seconds % 60
    )
}

pub(super) fn save_world_size(width: i32, labels: &[String]) -> String {
    let index = match width {
        4200 => LABEL_SIZE_SMALL,
        6400 => LABEL_SIZE_MEDIUM,
        8400 => LABEL_SIZE_LARGE,
        _ => LABEL_SIZE_CUSTOM,
    };
    label(labels, index).to_owned()
}

pub(super) fn save_duration_or_size(
    is_player: bool,
    readable: bool,
    seconds: i64,
    width: i32,
    labels: &[String],
) -> String {
    if !readable {
        return label(labels, LABEL_DASH).to_owned();
    }
    if is_player {
        save_play_time(seconds)
    } else {
        save_world_size(width, labels)
    }
}

pub(super) fn save_dash_fallback(value: String, labels: &[String]) -> String {
    if is_blank(&value) {
        label(labels, LABEL_DASH).to_owned()
    } else {
        value
    }
}

pub(super) fn save_dimensions(
    is_player: bool,
    readable: bool,
    width: i32,
    height: i32,
    labels: &[String],
) -> String {
    if readable {
        format!("{width} × {height}")
    } else if is_player {
        label(labels, LABEL_UNREADABLE_PLAYER).to_owned()
    } else {
        label(labels, LABEL_UNREADABLE_WORLD).to_owned()
    }
}

pub(super) fn save_mp_or_seed(is_player: bool, value: String, labels: &[String]) -> String {
    if is_player {
        save_dash_fallback(value, labels)
    } else {
        value
    }
}

pub(super) fn selected_save_banks(group: i32) -> Vec<i32> {
    if group == 1 {
        PIGGY_BANKS.to_vec()
    } else {
        vec![group]
    }
}

pub(super) fn save_contents(
    mut groups: Vec<(i32, Vec<StoredItem>)>,
    group: i32,
) -> Vec<StoredItem> {
    let mut contents = Vec::new();
    for bank in selected_save_banks(group) {
        let Some((_, items)) = groups.iter_mut().find(|(id, _)| *id == bank) else {
            continue;
        };
        let mut items = std::mem::take(items);
        items.sort_by_key(|item| item.slot);
        contents.extend(items);
    }
    contents
}

#[cfg(test)]
mod tests {
    use super::*;

    fn labels() -> Vec<String> {
        let mut labels = vec![String::new(); 94];
        labels[LABEL_MODE_CLASSIC] = "Classic-L".into();
        labels[LABEL_MODE_MEDIUMCORE] = "Mediumcore-L".into();
        labels[LABEL_MODE_HARDCORE] = "Hardcore-L".into();
        labels[LABEL_MODE_JOURNEY] = "Journey-L".into();
        labels[LABEL_MODE_EXPERT] = "Expert-L".into();
        labels[LABEL_MODE_MASTER] = "Master-L".into();
        labels[LABEL_DIFFICULTY_REVENGEANCE] = "Revengeance-L".into();
        labels[LABEL_DIFFICULTY_DEATH] = "Death-L".into();
        labels[LABEL_SIZE_SMALL] = "Small-L".into();
        labels[LABEL_SIZE_MEDIUM] = "Medium-L".into();
        labels[LABEL_SIZE_LARGE] = "Large-L".into();
        labels[LABEL_SIZE_CUSTOM] = "Custom-L".into();
        labels[LABEL_UNREADABLE_PLAYER] = "Unreadable player-L".into();
        labels[LABEL_UNREADABLE_WORLD] = "Unreadable world-L".into();
        labels[LABEL_DASH] = "Dash-L".into();
        labels
    }

    #[test]
    fn card_formatting_uses_localized_labels_and_fallbacks() {
        let labels = labels();
        for (is_player, mode, expected) in [
            (true, 0, "Classic-L"),
            (true, 1, "Mediumcore-L"),
            (true, 2, "Hardcore-L"),
            (true, 3, "Journey-L"),
            (false, 0, "Classic-L"),
            (false, 1, "Expert-L"),
            (false, 2, "Master-L"),
            (false, 3, "Journey-L"),
            (true, -1, "Dash-L"),
            (false, 7, "Dash-L"),
        ] {
            assert_eq!(save_difficulty(is_player, mode, "", &labels), expected);
        }
        assert_eq!(
            save_difficulty(true, 0, "Revengeance", &labels),
            "Revengeance-L"
        );
        assert_eq!(save_difficulty(false, 0, "Death", &labels), "Death-L");
        assert_eq!(save_difficulty(true, 0, "OtherMod", &labels), "OtherMod");
        assert!(save_special("Revengeance") && save_special("Death"));
        assert!(!save_special("DeathMode") && !save_special(""));

        assert_eq!(save_play_time(0), "00:00:00");
        assert_eq!(save_play_time(59), "00:00:59");
        assert_eq!(save_play_time(3661), "01:01:01");
        assert_eq!(save_play_time(360_000), "100:00:00");

        assert_eq!(save_world_size(4200, &labels), "Small-L");
        assert_eq!(save_world_size(6400, &labels), "Medium-L");
        assert_eq!(save_world_size(8400, &labels), "Large-L");
        assert_eq!(save_world_size(8401, &labels), "Custom-L");

        assert_eq!(
            save_duration_or_size(true, true, 3661, 4200, &labels),
            "01:01:01"
        );
        assert_eq!(
            save_duration_or_size(false, true, 0, 6400, &labels),
            "Medium-L"
        );
        assert_eq!(
            save_duration_or_size(true, false, 3661, 4200, &labels),
            "Dash-L"
        );
        assert_eq!(
            save_duration_or_size(false, false, 0, 6400, &labels),
            "Dash-L"
        );

        assert_eq!(save_dash_fallback("".into(), &labels), "Dash-L");
        assert_eq!(save_dash_fallback("  ".into(), &labels), "Dash-L");
        assert_eq!(save_dash_fallback("2024/1/2".into(), &labels), "2024/1/2");
        assert_eq!(save_mp_or_seed(true, "".into(), &labels), "Dash-L");
        assert_eq!(save_mp_or_seed(true, "42".into(), &labels), "42");
        assert_eq!(save_mp_or_seed(false, "".into(), &labels), "");

        assert_eq!(
            save_dimensions(true, true, 4200, 1200, &labels),
            "4200 × 1200"
        );
        assert_eq!(
            save_dimensions(true, false, 4200, 1200, &labels),
            "Unreadable player-L"
        );
        assert_eq!(
            save_dimensions(false, false, 4200, 1200, &labels),
            "Unreadable world-L"
        );
    }

    fn item(name: &str, slot: i32) -> StoredItem {
        StoredItem {
            slot,
            name: name.into(),
            ..Default::default()
        }
    }

    #[test]
    fn bank_selection_and_slot_order_preserve_expected_row_indices() {
        assert_eq!(selected_save_banks(1), vec![1, 2, 3, 4, 9, 10, 11]);
        assert_eq!(selected_save_banks(0), vec![0]);
        assert_eq!(selected_save_banks(6), vec![6]);

        let groups = vec![
            (2, vec![item("bank2", 4)]),
            (
                1,
                vec![
                    item("bank1-high", 5),
                    item("bank1-low", 2),
                    item("bank1-dup-first", 5),
                    item("bank1-dup-second", 5),
                ],
            ),
            (8, vec![item("ignored-bank", 0)]),
            (0, vec![item("inventory-high", 9), item("inventory-low", 1)]),
        ];
        let contents = save_contents(groups.clone(), 1);
        let rows: Vec<_> = contents
            .iter()
            .map(|item| (item.name.as_str(), item.slot))
            .collect();
        assert_eq!(
            rows,
            vec![
                ("bank1-low", 2),
                ("bank1-high", 5),
                ("bank1-dup-first", 5),
                ("bank1-dup-second", 5),
                ("bank2", 4),
            ]
        );

        let inventory = save_contents(groups.clone(), 0);
        assert_eq!(inventory.len(), 2);
        assert_eq!(
            (inventory[0].name.as_str(), inventory[0].slot),
            ("inventory-low", 1)
        );
        assert_eq!(
            (inventory[1].name.as_str(), inventory[1].slot),
            ("inventory-high", 9)
        );
        assert!(save_contents(groups, 3).is_empty());
        assert!(save_contents(Vec::new(), 1).is_empty());
    }
}
