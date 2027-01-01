//! Bounded live download-progress batch applied over cached screen payloads without re-decoding the screen.

use crate::state::LibraryPayload;

const MAX_BATCH_BYTES: usize = 4 * 1024 * 1024;
const MAX_ITEMS: usize = 2048;
const MAX_KEY_BYTES: usize = 256;
const MAX_LABEL_BYTES: usize = 1024;
const MAX_MESSAGE_BYTES: usize = 4096;

pub const KIND_DOWNLOAD_TASK: u8 = 0;
pub const KIND_CATALOG_RELEASE: u8 = 1;
pub const KIND_WORKSHOP_ITEM: u8 = 2;

#[derive(Clone, Debug, PartialEq)]
pub struct LiveDownloadEntry {
    pub kind: u8,
    pub id: u64,
    pub key: String,
    pub progress: i32,
    pub label: String,
    pub message: String,
}

struct Cursor<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn take(&mut self, count: usize) -> Option<&'a [u8]> {
        let end = self.pos.checked_add(count)?;
        let slice = self.bytes.get(self.pos..end)?;
        self.pos = end;
        Some(slice)
    }

    fn u8(&mut self) -> Option<u8> {
        Some(self.take(1)?[0])
    }

    fn i32(&mut self) -> Option<i32> {
        let b = self.take(4)?;
        Some(i32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    fn u32(&mut self) -> Option<u32> {
        Some(self.i32()? as u32)
    }

    fn u64(&mut self) -> Option<u64> {
        let b = self.take(8)?;
        let mut arr = [0u8; 8];
        arr.copy_from_slice(b);
        Some(u64::from_le_bytes(arr))
    }

    fn string(&mut self, max_bytes: usize) -> Option<String> {
        let len = self.u32()? as usize;
        if len > max_bytes {
            return None;
        }
        let raw = self.take(len)?;
        core::str::from_utf8(raw).ok().map(str::to_owned)
    }
}

pub fn decode_live_download_batch(bytes: &[u8]) -> Option<Vec<LiveDownloadEntry>> {
    if bytes.len() > MAX_BATCH_BYTES || bytes.len() < 4 {
        return None;
    }
    let mut cursor = Cursor { bytes, pos: 0 };
    let count = cursor.u32()? as usize;
    if count > MAX_ITEMS {
        return None;
    }
    let mut entries = Vec::with_capacity(count.min(256));
    for _ in 0..count {
        let kind = cursor.u8()?;
        if kind > KIND_WORKSHOP_ITEM {
            return None;
        }
        let (id, key) = if kind == KIND_DOWNLOAD_TASK {
            (cursor.u64()?, String::new())
        } else {
            let key = cursor.string(MAX_KEY_BYTES)?;
            if key.is_empty() {
                return None;
            }
            (0, key)
        };
        let progress = cursor.i32()?;
        if !(-1..=100).contains(&progress) {
            return None;
        }
        let label = cursor.string(MAX_LABEL_BYTES)?;
        let message = cursor.string(MAX_MESSAGE_BYTES)?;
        entries.push(LiveDownloadEntry {
            kind,
            id,
            key,
            progress,
            label,
            message,
        });
    }
    if cursor.pos != bytes.len() {
        return None;
    }
    Some(entries)
}

/// Applies live entries to the active screen payload; returns true only if displayed fields changed.
pub fn apply_live_download_entries(
    library: &mut LibraryPayload,
    entries: &[LiveDownloadEntry],
) -> bool {
    let mut changed = false;
    match library {
        LibraryPayload::Downloads(dl) => {
            for entry in entries.iter().filter(|e| e.kind == KIND_DOWNLOAD_TASK) {
                for task in dl.tasks.iter_mut().filter(|t| t.id == entry.id) {
                    if task.progress != entry.progress || task.message != entry.message {
                        task.progress = entry.progress;
                        task.message = entry.message.clone();
                        changed = true;
                    }
                }
            }
        }
        LibraryPayload::Catalog(cat) => {
            for entry in entries.iter().filter(|e| e.kind == KIND_CATALOG_RELEASE) {
                for item in cat.items.iter_mut().filter(|i| i.id == entry.key) {
                    if item.task_status != entry.label || item.task_percent != entry.progress {
                        item.task_status = entry.label.clone();
                        item.task_percent = entry.progress;
                        changed = true;
                    }
                }
            }
        }
        LibraryPayload::Workshop(ws) => {
            for entry in entries.iter().filter(|e| e.kind == KIND_WORKSHOP_ITEM) {
                for item in ws.items.iter_mut().filter(|i| i.id == entry.key) {
                    if item.install_label != entry.label {
                        item.install_label = entry.label.clone();
                        changed = true;
                    }
                }
            }
        }
        _ => {}
    }
    changed
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::UiState;
    use crate::state::{
        CatalogState, DownloadTaskItem, DownloadsState, ReleaseItem, WorkshopCardItem,
        WorkshopState,
    };
    use crate::ui_home::UiController;

    fn encode(entries: &[LiveDownloadEntry]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
        for e in entries {
            out.push(e.kind);
            if e.kind == KIND_DOWNLOAD_TASK {
                out.extend_from_slice(&e.id.to_le_bytes());
            } else {
                out.extend_from_slice(&(e.key.len() as u32).to_le_bytes());
                out.extend_from_slice(e.key.as_bytes());
            }
            out.extend_from_slice(&e.progress.to_le_bytes());
            out.extend_from_slice(&(e.label.len() as u32).to_le_bytes());
            out.extend_from_slice(e.label.as_bytes());
            out.extend_from_slice(&(e.message.len() as u32).to_le_bytes());
            out.extend_from_slice(e.message.as_bytes());
        }
        out
    }

    fn sample_entries() -> Vec<LiveDownloadEntry> {
        vec![
            LiveDownloadEntry {
                kind: KIND_DOWNLOAD_TASK,
                id: 11,
                key: String::new(),
                progress: 37,
                label: String::new(),
                message: "Downloading mods".into(),
            },
            LiveDownloadEntry {
                kind: KIND_CATALOG_RELEASE,
                id: 0,
                key: "rel-1".into(),
                progress: 64,
                label: "64%".into(),
                message: String::new(),
            },
            LiveDownloadEntry {
                kind: KIND_WORKSHOP_ITEM,
                id: 0,
                key: "99".into(),
                progress: 12,
                label: "12%".into(),
                message: String::new(),
            },
        ]
    }

    #[test]
    fn live_download_batches_update_only_active_payload_and_preserve_across_static_snapshots() {
        let mut ctrl = UiController::new();
        ctrl.apply_state(UiState {
            library: LibraryPayload::Downloads(DownloadsState {
                tasks: vec![
                    DownloadTaskItem {
                        id: 11,
                        progress: -1,
                        message: "base".into(),
                        ..Default::default()
                    },
                    DownloadTaskItem {
                        id: 22,
                        progress: 5,
                        message: "other".into(),
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }),
            ..Default::default()
        });
        assert!(ctrl.set_download_progress_batch(&encode(&sample_entries())));
        let LibraryPayload::Downloads(dl) = &ctrl.state.library else {
            panic!("expected downloads");
        };
        assert_eq!(dl.tasks[0].progress, 37);
        assert_eq!(dl.tasks[0].message, "Downloading mods");
        assert_eq!(dl.tasks[1].progress, 5);
        assert_eq!(dl.tasks[1].message, "other");

        // Identical re-apply does not dirty layout.
        ctrl.reset_layout_dirty_for_test();
        assert!(ctrl.set_download_progress_batch(&encode(&sample_entries())));
        assert!(!ctrl.layout_dirty_for_test());

        // A static snapshot rebuild (baseline progress) immediately receives the live overlay.
        ctrl.apply_state(UiState {
            library: LibraryPayload::Downloads(DownloadsState {
                tasks: vec![DownloadTaskItem {
                    id: 11,
                    progress: 3,
                    message: "static".into(),
                    ..Default::default()
                }],
                ..Default::default()
            }),
            ..Default::default()
        });
        let LibraryPayload::Downloads(dl) = &ctrl.state.library else {
            panic!("expected downloads");
        };
        assert_eq!(dl.tasks[0].progress, 37);
        assert_eq!(dl.tasks[0].message, "Downloading mods");
    }

    #[test]
    fn catalog_and_workshop_live_entries_keep_rank_and_item_identity() {
        let mut cat_lib = LibraryPayload::Catalog(CatalogState {
            items: vec![
                ReleaseItem {
                    id: "other".into(),
                    task_status: "Queued".into(),
                    task_percent: 10,
                    ..Default::default()
                },
                ReleaseItem {
                    id: "rel-1".into(),
                    task_status: String::new(),
                    task_percent: -1,
                    ..Default::default()
                },
            ],
            ..Default::default()
        });
        assert!(apply_live_download_entries(&mut cat_lib, &sample_entries()));
        let LibraryPayload::Catalog(cat) = &cat_lib else {
            panic!("catalog")
        };
        assert_eq!(cat.items[0].task_status, "Queued");
        assert_eq!(cat.items[1].task_status, "64%");
        assert_eq!(cat.items[1].task_percent, 64);

        let mut ws_lib = LibraryPayload::Workshop(WorkshopState {
            items: vec![
                WorkshopCardItem {
                    id: "99".into(),
                    install_label: "Downloads".into(),
                    ..Default::default()
                },
                WorkshopCardItem {
                    id: "100".into(),
                    install_label: "Queued".into(),
                    ..Default::default()
                },
            ],
            rank_order: vec![1, 0],
            ..Default::default()
        });
        assert!(apply_live_download_entries(&mut ws_lib, &sample_entries()));
        let LibraryPayload::Workshop(ws) = &ws_lib else {
            panic!("workshop")
        };
        assert_eq!(ws.items[0].install_label, "12%");
        assert_eq!(ws.items[1].install_label, "Queued");
        assert_eq!(ws.rank_order, vec![1, 0]);
    }

    #[test]
    fn malformed_live_download_batches_are_rejected_atomically() {
        let valid = encode(&sample_entries());
        assert!(decode_live_download_batch(&valid).is_some());
        assert!(decode_live_download_batch(&[]).is_none());
        assert!(decode_live_download_batch(&valid[..valid.len() - 1]).is_none());
        let mut trailing = valid.clone();
        trailing.push(0);
        assert!(decode_live_download_batch(&trailing).is_none());
        let mut bad_kind = valid.clone();
        bad_kind[4] = 9;
        assert!(decode_live_download_batch(&bad_kind).is_none());
        let mut too_many = valid.clone();
        too_many[..4].copy_from_slice(&(5000u32).to_le_bytes());
        assert!(decode_live_download_batch(&too_many).is_none());

        let mut ctrl = UiController::new();
        ctrl.state.library = LibraryPayload::Downloads(DownloadsState {
            tasks: vec![DownloadTaskItem {
                id: 11,
                progress: 12,
                message: "unchanged".into(),
                ..Default::default()
            }],
            ..Default::default()
        });
        // Truncated and trailing-byte packets must reject atomically without mutating state.
        assert!(!ctrl.set_download_progress_batch(&valid[..valid.len() - 2]));
        assert!(!ctrl.set_download_progress_batch(&trailing));
        let LibraryPayload::Downloads(dl) = &ctrl.state.library else {
            panic!("downloads")
        };
        assert_eq!(dl.tasks[0].progress, 12);
        assert_eq!(dl.tasks[0].message, "unchanged");
    }
}
