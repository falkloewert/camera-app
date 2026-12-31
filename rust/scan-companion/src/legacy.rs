//! Clearly marked legacy compatibility and data migration for issue #472.
//!
//! Before #472 the tools, folders, files, routes and environment variables used `room-*` names.
//! Everything in this module is a temporary read/migration path for those old installations:
//! old default directories are adopted once, old `rooms/` folders and `room.json`/`room.ply` files
//! are renamed inside the data directory, old environment variables are only used when the new ones
//! are absent, and old HTTP paths map to the current routes. New data and code never write the old
//! names.

use std::borrow::Cow;
use std::env;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

pub const LEGACY_DIR_NAME: &str = "room-companion";
pub const LEGACY_ROOMS_DIR: &str = "rooms";
pub const LEGACY_METADATA_FILE: &str = "room.json";
pub const LEGACY_SPLAT_FILE: &str = "room.ply";
pub const LEGACY_SPLAT_PART_FILE: &str = "room.ply.new";
pub const LEGACY_ENV_DATA_DIR: &str = "ROOM_COMPANION_DIR";
pub const LEGACY_ENV_DISPLAY_NAME: &str = "ROOM_COMPANION_NAME";
pub const LEGACY_ENV_WORKER: &str = "ROOM_DEVELOP_WORKER";
pub const LEGACY_ENV_WORKER_WARNING: &str =
    "ROOM_DEVELOP_WORKER is deprecated; set SCAN_DEVELOP_WORKER instead.";
pub const LEGACY_SCAN_START_COMMENT: &str = "Room scan start";

/// Reads one old environment variable, used only as a fallback when the new variable is absent.
pub fn env_fallback(name: &str) -> Option<String> {
    env::var(name).ok().filter(|v| !v.trim().is_empty())
}

/// Adopts an old default directory (configuration or data) into its new name once.
///
/// If the new directory does not exist, the old one is renamed as a whole. If both exist, entries
/// from the old directory move into the new one unless a newer entry is already there. Returns true
/// if something was moved or copied. Old entries that conflict are left untouched.
pub fn adopt_legacy_dir(legacy: &Path, current: &Path) -> io::Result<bool> {
    if !legacy.is_dir() || legacy == current {
        return Ok(false);
    }
    if !current.exists() {
        if let Some(parent) = current.parent() {
            fs::create_dir_all(parent)?;
        }
        if fs::rename(legacy, current).is_ok() {
            return Ok(true);
        }
        fs::create_dir_all(current)?;
    }
    let moved = merge_tree(legacy, current)?;
    let _ = fs::remove_dir(legacy);
    Ok(moved)
}

fn merge_tree(from: &Path, to: &Path) -> io::Result<bool> {
    let mut changed = false;
    for entry in fs::read_dir(from)? {
        let entry = entry?;
        let source = entry.path();
        let target = to.join(entry.file_name());
        let kind = entry.file_type()?;
        if !target.exists() {
            if fs::rename(&source, &target).is_err() {
                if kind.is_dir() {
                    fs::create_dir_all(&target)?;
                    changed |= merge_tree(&source, &target)?;
                    let _ = fs::remove_dir(&source);
                } else {
                    fs::copy(&source, &target)?;
                    let _ = fs::remove_file(&source);
                    changed = true;
                }
            } else {
                changed = true;
            }
        } else if kind.is_dir() && target.is_dir() {
            changed |= merge_tree(&source, &target)?;
            let _ = fs::remove_dir(&source);
        }
    }
    Ok(changed)
}

/// Moves old `rooms/` and old `room.json`/`room.ply` names inside the data directory to the
/// current names. Runs on every start and is idempotent. Existing new files are never overwritten.
pub fn migrate_scan_storage(storage_dir: &Path) -> io::Result<PathBuf> {
    let root = storage_dir.join("scans");
    let legacy_root = storage_dir.join(LEGACY_ROOMS_DIR);
    if legacy_root.is_dir() {
        fs::create_dir_all(&root)?;
        for entry in fs::read_dir(&legacy_root)? {
            let entry = entry?;
            let source = entry.path();
            let target = root.join(entry.file_name());
            if target.exists() {
                continue;
            }
            if fs::rename(&source, &target).is_err() {
                if entry.file_type()?.is_dir() {
                    fs::create_dir_all(&target)?;
                    merge_tree(&source, &target)?;
                    let _ = fs::remove_dir_all(&source);
                } else {
                    fs::copy(&source, &target)?;
                    let _ = fs::remove_file(&source);
                }
            }
        }
        let _ = fs::remove_dir(&legacy_root);
    }
    rename_legacy_entries(&root)?;
    Ok(root)
}

fn rename_legacy_entries(root: &Path) -> io::Result<()> {
    let Ok(entries) = fs::read_dir(root) else {
        return Ok(());
    };
    for entry in entries.flatten() {
        if !entry.file_type().is_ok_and(|kind| kind.is_dir()) {
            continue;
        }
        let dir = entry.path();
        rename_if_needed(&dir, LEGACY_METADATA_FILE, "scan.json")?;
        rename_if_needed(&dir, LEGACY_SPLAT_FILE, "scan.ply")?;
        rename_if_needed(&dir, LEGACY_SPLAT_PART_FILE, "scan.ply.new")?;
        for preset in crate::jobs::PRESETS {
            let sub = dir.join(preset);
            if sub.is_dir() {
                rename_if_needed(&sub, LEGACY_SPLAT_FILE, "scan.ply")?;
                rename_if_needed(&sub, LEGACY_SPLAT_PART_FILE, "scan.ply.new")?;
            }
        }
    }
    Ok(())
}

fn rename_if_needed(dir: &Path, legacy: &str, current: &str) -> io::Result<()> {
    let old = dir.join(legacy);
    let new = dir.join(current);
    if old.is_file() && !new.exists() && fs::rename(&old, &new).is_err() {
        fs::copy(&old, &new)?;
        let _ = fs::remove_file(&old);
    }
    Ok(())
}

/// Maps the old phone API paths to the current ones so an already installed app keeps working.
pub fn phone_api_path(path: &str) -> Cow<'_, str> {
    if let Some(rest) = path.strip_prefix("/v1/rooms/") {
        Cow::Owned(format!("/v1/scans/{rest}"))
    } else if path == "/v1/rooms" {
        Cow::Borrowed("/v1/scans")
    } else {
        Cow::Borrowed(path)
    }
}

/// Maps old browser and bookmark routes to the current ones.
pub fn web_path(path: &str) -> Cow<'_, str> {
    if let Some(rest) = path.strip_prefix("/api/rooms/") {
        return Cow::Owned(format!("/api/scans/{rest}"));
    }
    if let Some(rest) = path.strip_prefix("/rooms/") {
        let mapped = last_segment(rest, LEGACY_SPLAT_FILE, "scan.ply");
        return Cow::Owned(format!("/scans/{mapped}"));
    }
    if let Some(rest) = path.strip_prefix("/room/") {
        return Cow::Owned(format!("/scan/{rest}"));
    }
    Cow::Borrowed(path)
}

fn last_segment(path: &str, legacy: &str, current: &str) -> String {
    let mut parts: Vec<&str> = path.split('/').collect();
    if let Some(last) = parts.last_mut() {
        if *last == legacy {
            *last = current;
        }
    }
    parts.join("/")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let dir = env::temp_dir().join(format!(
            "scan-companion-legacy-{name}-{}-{}",
            std::process::id(),
            crate::auth::random_hex(4).unwrap()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn adopts_old_data_and_config_dirs_once() {
        let root = temp_dir("dirs");
        let old = root.join(LEGACY_DIR_NAME);
        let current = root.join("scan-companion");
        fs::create_dir_all(old.join("rooms")).unwrap();
        fs::write(old.join("paired.json"), b"{}").unwrap();
        fs::write(old.join("rooms/old.txt"), b"kept").unwrap();
        assert!(adopt_legacy_dir(&old, &current).unwrap());
        assert!(!old.exists());
        assert_eq!(fs::read(current.join("paired.json")).unwrap(), b"{}");
        assert_eq!(fs::read(current.join("rooms/old.txt")).unwrap(), b"kept");

        // A second start does nothing; an existing new file wins over an older one.
        assert!(!adopt_legacy_dir(&old, &current).unwrap());
        fs::create_dir_all(&old).unwrap();
        fs::write(old.join("paired.json"), b"old").unwrap();
        fs::write(current.join("paired.json"), b"new").unwrap();
        assert!(!adopt_legacy_dir(&old, &current).unwrap());
        assert_eq!(fs::read(current.join("paired.json")).unwrap(), b"new");
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn migrates_old_rooms_and_file_names_without_overwriting_new_files() {
        let root = temp_dir("storage");
        let stamp = "20261230-140000-001";
        let old_dir = root.join(LEGACY_ROOMS_DIR).join(stamp);
        fs::create_dir_all(old_dir.join("FULL")).unwrap();
        fs::write(old_dir.join(LEGACY_METADATA_FILE), b"metadata").unwrap();
        fs::write(old_dir.join(LEGACY_SPLAT_FILE), b"legacy-root-ply").unwrap();
        fs::write(
            old_dir.join("FULL").join(LEGACY_SPLAT_FILE),
            b"legacy-full-ply",
        )
        .unwrap();

        let scans = migrate_scan_storage(&root).unwrap();
        assert_eq!(scans, root.join("scans"));
        assert!(!root.join(LEGACY_ROOMS_DIR).exists());
        let migrated = scans.join(stamp);
        assert_eq!(fs::read(migrated.join("scan.json")).unwrap(), b"metadata");
        assert_eq!(
            fs::read(migrated.join("scan.ply")).unwrap(),
            b"legacy-root-ply"
        );
        assert_eq!(
            fs::read(migrated.join("FULL/scan.ply")).unwrap(),
            b"legacy-full-ply"
        );
        assert!(!migrated.join(LEGACY_METADATA_FILE).exists());
        assert!(!migrated.join(LEGACY_SPLAT_FILE).exists());
        assert!(!migrated.join("FULL").join(LEGACY_SPLAT_FILE).exists());

        // New files are already there: an old leftover never overwrites them.
        fs::write(migrated.join("FULL").join(LEGACY_SPLAT_FILE), b"old").unwrap();
        migrate_scan_storage(&root).unwrap();
        assert_eq!(
            fs::read(migrated.join("FULL/scan.ply")).unwrap(),
            b"legacy-full-ply"
        );
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn migrates_old_metadata_with_room_bytes_field() {
        let root = temp_dir("metadata");
        let stamp = "20261230-140000-002";
        let old_dir = root.join(LEGACY_ROOMS_DIR).join(stamp);
        fs::create_dir_all(&old_dir).unwrap();
        let old = format!(
            r#"{{"variants":[{{"preset":"FULL","room_bytes":7,"mesh_bytes":3}}],"stamp":"{stamp}","device_name":"Pixel","photos":1,"photo_bytes":5,"room_bytes":7,"mesh_bytes":3,"cover":null,"runs":[]}}"#
        );
        fs::write(old_dir.join(LEGACY_METADATA_FILE), &old).unwrap();

        let store = crate::scans::ScanStore::new(&root).unwrap();
        let scan = store.get(stamp).expect("migrated metadata reads");
        assert_eq!(scan.stamp, stamp);
        let raw: crate::scans::Scan = serde_json::from_str(&old).unwrap();
        assert_eq!(raw.scan_bytes, 7);
        assert_eq!(raw.variants[0].scan_bytes, 7);
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn maps_old_phone_and_browser_paths_to_current_ones() {
        assert_eq!(
            phone_api_path("/v1/rooms/20261230-140000-001/FULL"),
            "/v1/scans/20261230-140000-001/FULL"
        );
        assert_eq!(phone_api_path("/v1/scans/x"), "/v1/scans/x");
        assert_eq!(web_path("/api/rooms/abc/name"), "/api/scans/abc/name");
        assert_eq!(
            web_path("/rooms/abc/FULL/room.ply"),
            "/scans/abc/FULL/scan.ply"
        );
        assert_eq!(web_path("/rooms/abc/room.ply"), "/scans/abc/scan.ply");
        assert_eq!(web_path("/room/abc"), "/scan/abc");
        assert_eq!(web_path("/scans/abc/cover"), "/scans/abc/cover");
    }
}
