use serde::Deserialize;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::Path;
use zip::ZipArchive;

pub const MAX_ZIP_BYTES: u64 = 256 * 1024 * 1024; // 256 MiB
pub const MAX_UNPACKED_BYTES: u64 = 512 * 1024 * 1024; // 512 MiB
/// The app takes up to 300 photos.
pub const MAX_ZIP_ENTRIES: usize = 600;

/// Depth images from the phone, stored as they come. A mesh needs them, nothing reads them yet.
pub const DEPTH_IMAGES: &str = "depth.bin.gz";

#[derive(Deserialize)]
struct MinimalTransforms {
    ply_file_path: Option<String>,
    frames: Vec<MinimalFrame>,
}

#[derive(Deserialize)]
struct MinimalFrame {
    file_path: String,
}

pub fn validate_image_rel_path(rel: &str) -> Result<(), String> {
    let Some(name) = rel.strip_prefix("images/") else {
        return Err(format!("invalid image path: {rel}"));
    };
    if name.is_empty()
        || name.starts_with('.')
        || name.contains('/')
        || name.contains('\\')
        || name.contains(':')
        || name.contains("..")
        || !name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_' || b == b'-')
    {
        return Err(format!("invalid image name: {rel}"));
    }
    let lower = name.to_ascii_lowercase();
    if !(lower.ends_with(".jpg") || lower.ends_with(".jpeg") || lower.ends_with(".png")) {
        return Err(format!("unsupported image extension: {rel}"));
    }
    Ok(())
}

pub fn is_allowed_archive_entry(name: &str) -> bool {
    ["transforms.json", "points3d.ply", DEPTH_IMAGES].contains(&name)
        || validate_image_rel_path(name).is_ok()
}

/// Safely extracts an uploaded scan ZIP into `dest_dir`, allowing only `transforms.json`,
/// `points3d.ply`, `depth.bin.gz`, and `images/<safe-name>.jpg|.jpeg|.png`. Also validates all paths inside
/// `transforms.json` before returning.
pub fn extract_capture_zip(zip_path: &Path, dest_dir: &Path) -> Result<usize, String> {
    let meta = fs::metadata(zip_path).map_err(|e| format!("stat zip: {e}"))?;
    if meta.len() > MAX_ZIP_BYTES {
        return Err("upload exceeds maximum size".to_string());
    }
    let file = File::open(zip_path).map_err(|e| format!("open zip: {e}"))?;
    let mut archive = ZipArchive::new(file).map_err(|e| format!("invalid zip: {e}"))?;
    if archive.len() > MAX_ZIP_ENTRIES {
        return Err("too many files in archive".to_string());
    }

    fs::create_dir_all(dest_dir.join("images")).map_err(|e| e.to_string())?;
    let mut total_bytes: u64 = 0;
    let mut saw_transforms = false;
    let mut image_count = 0usize;

    for i in 0..archive.len() {
        let mut entry = archive.by_index(i).map_err(|e| format!("zip entry: {e}"))?;
        if entry.is_dir() {
            continue;
        }
        if entry.is_symlink() {
            return Err("symlinks are not allowed in capture archive".to_string());
        }
        let name = entry.name().to_string();
        if !is_allowed_archive_entry(&name) {
            return Err(format!("disallowed archive entry: {name}"));
        }
        let out_path = dest_dir.join(&name);
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut out = File::create(&out_path).map_err(|e| format!("create {name}: {e}"))?;
        let mut buf = [0u8; 32 * 1024];
        loop {
            let n = entry
                .read(&mut buf)
                .map_err(|e| format!("read {name}: {e}"))?;
            if n == 0 {
                break;
            }
            total_bytes = total_bytes.saturating_add(n as u64);
            if total_bytes > MAX_UNPACKED_BYTES {
                return Err("unpacked archive exceeds size limit".to_string());
            }
            out.write_all(&buf[..n])
                .map_err(|e| format!("write {name}: {e}"))?;
        }
        if name == "transforms.json" {
            saw_transforms = true;
        } else if name.starts_with("images/") {
            image_count += 1;
        }
    }

    if !saw_transforms || image_count == 0 {
        return Err("archive must contain transforms.json and at least one image".to_string());
    }

    // Validate paths referenced by transforms.json before the worker touches them.
    let tf_raw = fs::read_to_string(dest_dir.join("transforms.json"))
        .map_err(|e| format!("read transforms.json: {e}"))?;
    let parsed: MinimalTransforms =
        serde_json::from_str(&tf_raw).map_err(|e| format!("invalid transforms.json: {e}"))?;
    if let Some(ref ply) = parsed.ply_file_path {
        if ply != "points3d.ply" {
            return Err(format!("disallowed ply_file_path: {ply}"));
        }
    }
    if parsed.frames.is_empty() {
        return Err("transforms.json has no frames".to_string());
    }
    for fr in &parsed.frames {
        validate_image_rel_path(&fr.file_path)?;
        if !dest_dir.join(&fr.file_path).exists() {
            return Err(format!(
                "missing image referenced by transforms.json: {}",
                fr.file_path
            ));
        }
    }
    Ok(image_count)
}

/// Free space for this user on the disk holding `dir`, `None` where it cannot be read.
pub fn free_bytes(dir: &Path) -> Option<u64> {
    #[cfg(unix)]
    {
        use std::ffi::CString;
        use std::os::unix::ffi::OsStrExt;
        let cpath = CString::new(dir.as_os_str().as_bytes()).ok()?;
        let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
        let rc = unsafe { libc::statvfs(cpath.as_ptr(), &mut st) };
        #[allow(clippy::unnecessary_cast)]
        (rc == 0).then(|| (st.f_bavail as u64).saturating_mul(st.f_frsize as u64))
    }
    #[cfg(not(unix))]
    {
        let _ = dir;
        None
    }
}

pub fn check_free_disk_space(dir: &Path, min_bytes: u64) -> Result<(), io::Error> {
    match free_bytes(dir) {
        Some(avail) if avail < min_bytes => Err(io::Error::new(
            io::ErrorKind::StorageFull,
            format!("only {} MiB free", avail / (1024 * 1024)),
        )),
        _ => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use zip::write::SimpleFileOptions;

    fn capture(photos: usize) -> Result<usize, String> {
        let dir =
            std::env::temp_dir().join(format!("room-archive-{}-{photos}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("scan.zip");
        let mut zip = zip::ZipWriter::new(File::create(&path).unwrap());
        let names: Vec<_> = (0..photos)
            .map(|i| format!("images/frame_{i:04}.jpg"))
            .collect();
        let frames: Vec<_> = names
            .iter()
            .map(|n| serde_json::json!({ "file_path": n }))
            .collect();
        zip.start_file("transforms.json", SimpleFileOptions::default())
            .unwrap();
        zip.write_all(
            serde_json::json!({ "frames": frames })
                .to_string()
                .as_bytes(),
        )
        .unwrap();
        for name in &names {
            zip.start_file(name.as_str(), SimpleFileOptions::default())
                .unwrap();
            zip.write_all(b"jpg").unwrap();
        }
        zip.finish().unwrap();
        let result = extract_capture_zip(&path, &dir.join("out"));
        fs::remove_dir_all(&dir).unwrap();
        result
    }

    #[test]
    fn takes_a_full_scan_but_not_any_number_of_files() {
        assert_eq!(capture(300), Ok(300));
        assert!(capture(MAX_ZIP_ENTRIES).is_err());
    }
}
