//! Keeps every developed scan on this computer until the user deletes it on the browser page.

use crate::archive::validate_image_rel_path;
use crate::auth::write_private_file;
use crate::cover;
use crate::jobs::{is_valid_stamp, JobState, PRESETS};
use crate::mesh::Surface;
use crate::metrics::Sample;
use crate::scan::{pack, read_photos, Label, Points, Scene, Splats};
use serde::{Deserialize, Serialize};
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, PoisonError};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

/// The picture of the finished 3D scan, drawn when it is first needed.
const PICTURE: &str = "cover.png";
/// Surface with the photos on it, made when it is first needed.
const SURFACE: &str = "mesh.bin";
const LONGEST_NAME: usize = 80;

/// One attempt to develop a scan.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Run {
    pub started_at: u64,
    pub finished_at: u64,
    pub state: JobState,
    /// Unknown for runs from before there was a choice, which were all `FULL`.
    #[serde(default)]
    pub preset: Option<String>,
    /// Seconds spent aligning, preparing, training and saving.
    pub stage_secs: [f32; 4],
    pub splats: u32,
    pub summary: Option<String>,
    pub error: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub samples: Vec<Sample>,
}

/// The photo shown for a scan without a 3D scan.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Cover {
    pub file: String,
    /// Clockwise degrees that bring the photo upright. The phone stores sensor orientation.
    pub turn: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Variant {
    pub preset: String,
    // Legacy compatibility read path (#472): old room.json files stored this field as `room_bytes`.
    #[serde(alias = "room_bytes")]
    pub scan_bytes: u64,
    pub mesh_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Scan {
    #[serde(default)]
    pub variants: Vec<Variant>,
    pub stamp: String,
    /// Given by the user, otherwise the page shows date and time only.
    #[serde(default)]
    pub name: Option<String>,
    pub device_name: String,
    pub photos: u32,
    /// Photos, camera positions and measured points.
    pub photo_bytes: u64,
    /// Size of the 3D scan, 0 while no run has succeeded.
    // Legacy compatibility read path (#472): old room.json files stored this field as `room_bytes`.
    #[serde(alias = "room_bytes")]
    pub scan_bytes: u64,
    /// Read from disk each time, because the surface is made after the run.
    #[serde(default)]
    pub mesh_bytes: u64,
    pub cover: Option<Cover>,
    /// Oldest first, never empty.
    pub runs: Vec<Run>,
}

pub struct ScanStore {
    root: PathBuf,
    /// Held while a picture is drawn or a 3D scan replaced, so that both belong together.
    drawing: Mutex<()>,
    /// Held for the seconds in which a surface is made. Never together with a wait for a run.
    meshing: Mutex<()>,
}

impl ScanStore {
    pub fn new(storage_dir: &Path) -> io::Result<Self> {
        let root = crate::legacy::migrate_scan_storage(storage_dir)?;
        fs::create_dir_all(&root)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&root, fs::Permissions::from_mode(0o700))?;
        }
        let store = Self {
            root,
            drawing: Mutex::new(()),
            meshing: Mutex::new(()),
        };
        // Migrate only known output files. Moving the PLY last makes interruption resumable.
        for scan in store.list() {
            let dir = store.root.join(&scan.stamp);
            if !dir.join("scan.ply").is_file() {
                continue;
            }
            let preset = scan
                .runs
                .iter()
                .rev()
                .find(|r| r.state == JobState::Done)
                .and_then(|r| r.preset.as_deref())
                .unwrap_or("FULL");
            if !PRESETS.contains(&preset) {
                continue;
            }
            let target = dir.join(preset);
            fs::create_dir_all(&target)?;
            for name in ["aligned", PICTURE, SURFACE, "scan.ply"] {
                let from = dir.join(name);
                if from.exists() && !target.join(name).exists() {
                    fs::rename(from, target.join(name))?
                }
            }
        }
        Ok(store)
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Takes over photos and result of a finished run. The caller serializes calls and still owns `result`, which the
    /// phone downloads afterwards. An older 3D scan is only ever replaced by a complete new one, together with the
    /// camera positions in `aligned` that it was trained with.
    pub fn keep(
        &self,
        stamp: &str,
        device_name: &str,
        run: Run,
        capture: &Path,
        aligned: &Path,
        result: &Path,
    ) -> io::Result<()> {
        let dir = self.root.join(stamp);
        fs::create_dir_all(&dir)?;
        let photos = dir.join("capture");
        // The same stamp always means the same photos.
        if !photos.exists() {
            fs::rename(capture, &photos)?;
        }
        let preset = run.preset.as_deref().unwrap_or("FULL");
        if !PRESETS.contains(&preset) {
            return Err(io::Error::other("unknown preset"));
        }
        let dir = dir.join(preset);
        let ply = dir.join("scan.ply");
        if run.state == JobState::Done {
            fs::create_dir_all(&dir)?;
            let fresh = dir.join("scan.ply.new");
            let _ = fs::remove_file(&fresh);
            if fs::hard_link(result, &fresh).is_err() {
                fs::copy(result, &fresh)?;
            }
            let _drawing = self.drawing.lock().unwrap();
            let positions = dir.join("aligned");
            let _ = fs::remove_dir_all(&positions);
            fs::create_dir(&positions)?;
            for file in ["transforms.json", "points3d.ply"] {
                // Missing in older workers. The page then uses the positions from the phone.
                let _ = fs::copy(aligned.join(file), positions.join(file));
            }
            let _ = fs::remove_file(dir.join(PICTURE));
            let _ = fs::remove_file(dir.join(SURFACE));
            fs::rename(&fresh, &ply)?;
        }
        let (name, mut runs) = self
            .get(stamp)
            .map(|r| (r.name, r.runs))
            .unwrap_or_default();
        runs.push(run);
        let (count, image_bytes) = measure(&photos.join("images"));
        let mut scan = Scan {
            variants: vec![],
            stamp: stamp.to_string(),
            name,
            device_name: device_name.to_string(),
            photos: count,
            photo_bytes: image_bytes + measure(&photos).1,
            scan_bytes: fs::metadata(&ply).map(|m| m.len()).unwrap_or(0),
            mesh_bytes: 0,
            cover: fs::read_to_string(photos.join("transforms.json"))
                .ok()
                .and_then(|t| choose_cover(&t)),
            runs,
        };
        self.sizes(&mut scan);
        self.write(&scan)
    }

    fn write(&self, scan: &Scan) -> io::Result<()> {
        let path = self.root.join(&scan.stamp).join("scan.json");
        write_private_file(&path, &serde_json::to_vec(scan)?).map_err(io::Error::other)
    }

    /// Returns false if there is no such scan. The caller serializes calls with [`Self::keep`].
    pub fn rename(&self, stamp: &str, name: &str) -> io::Result<bool> {
        let Some(mut scan) = self.get(stamp) else {
            return Ok(false);
        };
        let words: Vec<&str> = name.split_whitespace().collect();
        let short: String = words.join(" ").chars().take(LONGEST_NAME).collect();
        scan.name = Some(short.trim_end().to_string()).filter(|n| !n.is_empty());
        self.write(&scan)?;
        Ok(true)
    }

    pub fn get(&self, stamp: &str) -> Option<Scan> {
        if !is_valid_stamp(stamp) {
            return None;
        }
        let dir = self.root.join(stamp);
        let mut scan: Scan = serde_json::from_slice(&fs::read(dir.join("scan.json")).ok()?).ok()?;
        if scan.stamp != stamp {
            return None;
        }
        self.sizes(&mut scan);
        Some(scan)
    }

    /// Newest scan first.
    pub fn list(&self) -> Vec<Scan> {
        let mut scans: Vec<Scan> = fs::read_dir(&self.root)
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| self.get(e.file_name().to_str()?))
            .collect();
        scans.sort_by(|a, b| b.stamp.cmp(&a.stamp));
        scans
    }

    fn sizes(&self, scan: &mut Scan) {
        scan.variants = PRESETS
            .iter()
            .filter_map(|p| {
                let ply = self.variant(&scan.stamp, p)?;
                Some(Variant {
                    preset: p.to_string(),
                    scan_bytes: fs::metadata(&ply).ok()?.len(),
                    mesh_bytes: fs::metadata(ply.with_file_name(SURFACE)).map_or(0, |m| m.len()),
                })
            })
            .collect();
        scan.scan_bytes = scan.variants.iter().map(|v| v.scan_bytes).sum();
        scan.mesh_bytes = scan.variants.iter().map(|v| v.mesh_bytes).sum();
    }

    pub fn variant(&self, stamp: &str, preset: &str) -> Option<PathBuf> {
        if !is_valid_stamp(stamp) || !PRESETS.contains(&preset) {
            return None;
        }
        let path = self.root.join(stamp).join(preset).join("scan.ply");
        path.is_file().then_some(path)
    }

    pub fn best(&self, stamp: &str) -> Option<&'static str> {
        PRESETS
            .into_iter()
            .rev()
            .find(|p| self.variant(stamp, p).is_some())
    }

    pub fn ply(&self, stamp: &str) -> Option<PathBuf> {
        self.variant(stamp, self.best(stamp)?)
    }

    pub fn delete_variant(&self, stamp: &str, preset: &str) -> io::Result<bool> {
        let _drawing = self.drawing.lock().unwrap();
        let Some(ply) = self.variant(stamp, preset) else {
            return Ok(false);
        };
        fs::remove_dir_all(ply.parent().unwrap())?;
        if let Some(scan) = self.get(stamp) {
            self.write(&scan)?
        }
        Ok(true)
    }

    pub fn photo(&self, stamp: &str, file: &str) -> Option<PathBuf> {
        if !is_valid_stamp(stamp) || validate_image_rel_path(file).is_err() {
            return None;
        }
        let path = self.root.join(stamp).join("capture").join(file);
        path.is_file().then_some(path)
    }

    /// The 3D scan cut open and seen from outside, or the best photo if there is none.
    pub fn cover(&self, stamp: &str) -> Option<PathBuf> {
        let _drawing = self.drawing.lock().unwrap();
        let Some(ply) = self.ply(stamp) else {
            return self.photo(stamp, &self.get(stamp)?.cover?.file);
        };
        let picture = ply.with_file_name(PICTURE);
        if !picture.is_file() {
            let mesh = fs::read(ply.with_file_name(SURFACE)).ok();
            let mesh = mesh.and_then(|packed| Surface::unpack(&packed).ok());
            let drawn = self
                .scene(stamp, &ply)
                .and_then(|s| cover::png(&s, mesh.as_ref()))
                .and_then(|png| write_private_file(&picture, &png).map_err(|e| e.to_string()));
            if let Err(e) = drawn {
                eprintln!("Could not draw {stamp}: {e}");
                return None;
            }
        }
        Some(picture)
    }

    fn has_photos(&self, stamp: &str) -> bool {
        let photos = self.root.join(stamp).join("capture/transforms.json");
        self.ply(stamp).is_some() && photos.is_file()
    }

    /// The packed surface, see [`Surface::pack`]. Takes some seconds the first time. None without photos or splats.
    pub fn mesh(&self, stamp: &str) -> Option<Result<PathBuf, String>> {
        self.variant_mesh(stamp, self.best(stamp)?)
    }

    pub fn variant_mesh(&self, stamp: &str, preset: &str) -> Option<Result<PathBuf, String>> {
        let ply = self.variant(stamp, preset)?;
        if !self.has_photos(stamp) {
            return None;
        }
        // One after the other: each needs a lot of memory and all processors.
        let _meshing = self.meshing.lock().unwrap_or_else(PoisonError::into_inner);
        let dir = ply.parent()?;
        let path = dir.join(SURFACE);
        if path.is_file() {
            return Some(Ok(path));
        }
        let made = || {
            let developed = || fs::metadata(dir.join("scan.ply")).and_then(|m| m.modified());
            let before = developed()?;
            let surface = Surface::from_capture(dir, &self.root.join(stamp).join("capture"))
                .map_err(io::Error::other)?;
            let packed = surface.pack()?;
            let fresh = dir.join("mesh.bin.new");
            let _drawing = self.drawing.lock().unwrap();
            // The scan may have been deleted or developed again in the meantime.
            if developed()? != before {
                return Err(io::Error::other("the scan has changed, try again"));
            }
            fs::write(&fresh, packed)?;
            fs::rename(&fresh, &path)?;
            // Drawn again with the surface.
            let _ = fs::remove_file(dir.join(PICTURE));
            Ok(path)
        };
        Some(made().map_err(|e| {
            eprintln!("Could not make a surface of {stamp}: {e}");
            e.to_string()
        }))
    }

    /// The surface as a file for 3D programs.
    pub fn glb(&self, stamp: &str) -> Option<Result<Vec<u8>, String>> {
        self.variant_glb(stamp, self.best(stamp)?)
    }

    pub fn variant_glb(&self, stamp: &str, preset: &str) -> Option<Result<Vec<u8>, String>> {
        let path = self.variant_mesh(stamp, preset)?;
        Some(path.and_then(|p| {
            let surface = fs::read(p).and_then(|packed| Surface::unpack(&packed));
            Ok(surface.map_err(|e| e.to_string())?.glb())
        }))
    }

    /// Everything the 3D page shows, see [`crate::scan`].
    pub fn packed(&self, stamp: &str) -> Option<Result<Vec<u8>, String>> {
        self.variant_packed(stamp, self.best(stamp)?)
    }

    pub fn variant_packed(&self, stamp: &str, preset: &str) -> Option<Result<Vec<u8>, String>> {
        let ply = self.variant(stamp, preset)?;
        let scan = self.get(stamp)?;
        let label = Label {
            stamp: Some(scan.stamp),
            name: scan.name,
            ply_bytes: fs::metadata(&ply).ok()?.len(),
            all_bytes: scan.scan_bytes + scan.photo_bytes,
            mesh: self.has_photos(stamp),
        };
        Some(
            self.scene(stamp, &ply)
                .and_then(|scene| pack(&label, &scene)),
        )
    }

    fn scene(&self, stamp: &str, ply: &Path) -> Result<Scene, String> {
        let dir = self.root.join(stamp);
        let from = |file: &str| {
            let aligned = ply.with_file_name("aligned").join(file);
            if aligned.is_file() {
                aligned
            } else {
                dir.join("capture").join(file)
            }
        };
        // The scan can be shown without them.
        let photos = fs::read_to_string(from("transforms.json"))
            .map_err(|e| e.to_string())
            .and_then(|t| read_photos(&t))
            .unwrap_or_default();
        let points = Points::read(&from("points3d.ply")).unwrap_or_default();
        Ok(Scene::new(Splats::read(ply)?, points, photos))
    }

    /// Writes all files of a scan to `target`. Nothing in there gets smaller by compressing.
    pub fn zip(&self, stamp: &str, target: File) -> io::Result<File> {
        let dir = self.root.join(stamp);
        let mut zip = ZipWriter::new(target);
        let plain = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        let mut folders = vec![String::new(), "capture".into(), "capture/images".into()];
        for preset in PRESETS {
            if self.variant(stamp, preset).is_none() {
                continue;
            }
            if let Some(Ok(mesh)) = self.variant_glb(stamp, preset) {
                zip.start_file(format!("{stamp}/{preset}/mesh.glb"), plain)?;
                zip.write_all(&mesh)?;
            }
            folders.push(preset.into());
            folders.push(format!("{preset}/aligned"));
        }
        for folder in &folders {
            let Ok(entries) = fs::read_dir(dir.join(folder)) else {
                continue;
            };
            for entry in entries.flatten().filter(|e| e.path().is_file()) {
                let file = entry.file_name();
                // Only this program can read it, `mesh.glb` is the same for others.
                if file == SURFACE {
                    continue;
                }
                let name = Path::new(stamp).join(folder).join(file);
                zip.start_file(name.to_string_lossy().replace('\\', "/"), plain)?;
                io::copy(&mut File::open(entry.path())?, &mut zip)?;
            }
        }
        Ok(zip.finish()?)
    }

    /// Returns false if there is no such scan.
    pub fn delete(&self, stamp: &str) -> io::Result<bool> {
        let dir = self.root.join(stamp);
        if !is_valid_stamp(stamp) || !dir.is_dir() {
            return Ok(false);
        }
        fs::remove_dir_all(dir)?;
        Ok(true)
    }
}

/// Number and total size of the files directly inside `dir`.
fn measure(dir: &Path) -> (u32, u64) {
    fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| e.metadata().ok().filter(|m| m.is_file()))
        .fold((0, 0), |(n, bytes), m| (n + 1, bytes + m.len()))
}

#[derive(Deserialize)]
struct Views {
    frames: Vec<View>,
}

#[derive(Deserialize)]
struct View {
    file_path: String,
    #[serde(default)]
    sharpness: f32,
    transform_matrix: Vec<Vec<f32>>,
}

/// The sharpest photo that was not aimed at floor or ceiling.
fn choose_cover(transforms: &str) -> Option<Cover> {
    let views: Views = serde_json::from_str(transforms).ok()?;
    views
        .frames
        .into_iter()
        .filter_map(|v| {
            // World up (+Y) as seen by the camera: x right, y up, z towards the viewer.
            let up = v.transform_matrix.get(1)?;
            let (x, y, z) = (*up.first()?, *up.get(1)?, *up.get(2)?);
            let quarter = (x.atan2(y).to_degrees() / 90.0).round() as i32;
            let cover = Cover {
                file: v.file_path,
                // Up pointing right (90°) needs a turn to the left (270° clockwise).
                turn: ((-quarter).rem_euclid(4) * 90) as u16,
            };
            Some((cover, z.abs() < 0.5, v.sharpness))
        })
        .max_by(|a, b| a.1.cmp(&b.1).then(a.2.total_cmp(&b.2)))
        .map(|(cover, _, _)| cover)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn view(name: &str, sharpness: f32, up: [f32; 3]) -> String {
        format!(
            r#"{{"file_path":"images/{name}.jpg","sharpness":{sharpness},"transform_matrix":[[0,0,0,0],[{},{},{},0],[0,0,0,0],[0,0,0,1]]}}"#,
            up[0], up[1], up[2]
        )
    }

    fn cover(views: &[String]) -> Cover {
        choose_cover(&format!(r#"{{"frames":[{}]}}"#, views.join(","))).unwrap()
    }

    #[test]
    fn cover_is_the_sharpest_level_photo_turned_upright() {
        let best = cover(&[
            view("blurry", 2.0, [-1.0, 0.0, 0.0]),
            view("floor", 30.0, [-0.3, 0.0, 0.95]),
            view("wall", 19.0, [-0.98, 0.03, -0.19]),
        ]);
        assert_eq!(best.file, "images/wall.jpg");
        // Held upright, the sensor's left side is up.
        assert_eq!(best.turn, 90);
        assert_eq!(cover(&[view("a", 1.0, [0.0, 1.0, 0.0])]).turn, 0);
        assert_eq!(cover(&[view("a", 1.0, [1.0, 0.0, 0.0])]).turn, 270);
        assert_eq!(cover(&[view("a", 1.0, [0.0, -1.0, 0.0])]).turn, 180);
        assert_eq!(choose_cover(r#"{"frames":[]}"#), None);
    }

    #[test]
    fn surface_is_made_once_and_replaced_with_the_scan() {
        let root = std::env::temp_dir().join(format!("scan-surface-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let scans = ScanStore::new(&root).unwrap();
        let (capture, result) = (root.join("job/capture"), root.join("result.ply"));
        crate::mesh::tests::write_wall(&root.join("job"));
        fs::write(&result, crate::scan::tests::ply_of(&[[0.0, 0.0, -2.0]])).unwrap();
        let run = Run {
            started_at: 1,
            finished_at: 2,
            state: JobState::Done,
            preset: None,
            stage_secs: [0.0; 4],
            splats: 1,
            summary: None,
            error: None,
            samples: vec![],
        };
        let stamp = "20261230-180017-458";
        let keep = || scans.keep(stamp, "Pixel", run.clone(), &capture, &root, &result);
        keep().unwrap();
        assert_eq!(scans.get(stamp).unwrap().mesh_bytes, 0);
        let plain = fs::read(scans.cover(stamp).unwrap()).unwrap();

        let path = scans.mesh(stamp).unwrap().unwrap();
        let made = fs::metadata(&path).unwrap();
        assert_eq!(scans.get(stamp).unwrap().mesh_bytes, made.len());
        assert_ne!(fs::read(scans.cover(stamp).unwrap()).unwrap(), plain);
        scans.mesh(stamp).unwrap().unwrap();
        let again = fs::metadata(&path).unwrap().modified().unwrap();
        assert_eq!(again, made.modified().unwrap());

        let zip = root.join("all.zip");
        scans.zip(stamp, File::create(&zip).unwrap()).unwrap();
        let mut zip = zip::ZipArchive::new(File::open(&zip).unwrap()).unwrap();
        assert!(
            zip.by_name(&format!("{stamp}/FULL/mesh.glb"))
                .unwrap()
                .size()
                > 10_000
        );
        assert!(zip.by_name(&format!("{stamp}/FULL/mesh.bin")).is_err());

        keep().unwrap();
        assert!(!path.exists(), "the camera positions may have changed");
        fs::remove_file(scans.root().join(stamp).join("capture/transforms.json")).unwrap();
        assert!(scans.mesh(stamp).is_none());
        fs::remove_dir_all(&root).unwrap();
    }
}
