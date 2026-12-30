//! Keeps every developed scan on this computer until the user deletes it on the browser page.

use crate::archive::validate_image_rel_path;
use crate::auth::write_private_file;
use crate::cover;
use crate::jobs::{is_valid_stamp, JobState};
use crate::metrics::Sample;
use crate::scan::{pack, read_photos, Label, Points, Scene, Splats};
use serde::{Deserialize, Serialize};
use std::fs::{self, File};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

/// The picture of the finished 3D room, drawn when it is first needed.
const PICTURE: &str = "cover.png";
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

/// The photo shown for a scan without a 3D room.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Cover {
    pub file: String,
    /// Clockwise degrees that bring the photo upright. The phone stores sensor orientation.
    pub turn: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Room {
    pub stamp: String,
    /// Given by the user, otherwise the page shows date and time only.
    #[serde(default)]
    pub name: Option<String>,
    pub device_name: String,
    pub photos: u32,
    /// Photos, camera positions and measured points.
    pub photo_bytes: u64,
    /// Size of the 3D room, 0 while no run has succeeded.
    pub room_bytes: u64,
    pub cover: Option<Cover>,
    /// Oldest first, never empty.
    pub runs: Vec<Run>,
}

pub struct RoomStore {
    root: PathBuf,
    /// Held while a picture is drawn or a 3D room replaced, so that both belong together.
    drawing: Mutex<()>,
}

impl RoomStore {
    pub fn new(storage_dir: &Path) -> io::Result<Self> {
        let root = storage_dir.join("rooms");
        fs::create_dir_all(&root)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&root, fs::Permissions::from_mode(0o700))?;
        }
        Ok(Self {
            root,
            drawing: Mutex::new(()),
        })
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Takes over photos and result of a finished run. The caller serializes calls and still owns `result`, which the
    /// phone downloads afterwards. An older 3D room is only ever replaced by a complete new one, together with the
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
        let ply = dir.join("room.ply");
        if run.state == JobState::Done {
            let fresh = dir.join("room.ply.new");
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
            fs::rename(&fresh, &ply)?;
        }
        let (name, mut runs) = self
            .get(stamp)
            .map(|r| (r.name, r.runs))
            .unwrap_or_default();
        runs.push(run);
        let (count, image_bytes) = measure(&photos.join("images"));
        let room = Room {
            stamp: stamp.to_string(),
            name,
            device_name: device_name.to_string(),
            photos: count,
            photo_bytes: image_bytes + measure(&photos).1 + measure(&dir.join("aligned")).1,
            room_bytes: fs::metadata(&ply).map(|m| m.len()).unwrap_or(0),
            cover: fs::read_to_string(photos.join("transforms.json"))
                .ok()
                .and_then(|t| choose_cover(&t)),
            runs,
        };
        self.write(&room)
    }

    fn write(&self, room: &Room) -> io::Result<()> {
        let path = self.root.join(&room.stamp).join("room.json");
        write_private_file(&path, &serde_json::to_vec(room)?).map_err(io::Error::other)
    }

    /// Returns false if there is no such scan. The caller serializes calls with [`Self::keep`].
    pub fn rename(&self, stamp: &str, name: &str) -> io::Result<bool> {
        let Some(mut room) = self.get(stamp) else {
            return Ok(false);
        };
        let words: Vec<&str> = name.split_whitespace().collect();
        let short: String = words.join(" ").chars().take(LONGEST_NAME).collect();
        room.name = Some(short.trim_end().to_string()).filter(|n| !n.is_empty());
        self.write(&room)?;
        Ok(true)
    }

    pub fn get(&self, stamp: &str) -> Option<Room> {
        if !is_valid_stamp(stamp) {
            return None;
        }
        let raw = fs::read(self.root.join(stamp).join("room.json")).ok()?;
        serde_json::from_slice(&raw).ok()
    }

    /// Newest scan first.
    pub fn list(&self) -> Vec<Room> {
        let mut rooms: Vec<Room> = fs::read_dir(&self.root)
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| self.get(e.file_name().to_str()?))
            .collect();
        rooms.sort_by(|a, b| b.stamp.cmp(&a.stamp));
        rooms
    }

    pub fn ply(&self, stamp: &str) -> Option<PathBuf> {
        let path = self.root.join(stamp).join("room.ply");
        (is_valid_stamp(stamp) && path.is_file()).then_some(path)
    }

    pub fn photo(&self, stamp: &str, file: &str) -> Option<PathBuf> {
        if !is_valid_stamp(stamp) || validate_image_rel_path(file).is_err() {
            return None;
        }
        let path = self.root.join(stamp).join("capture").join(file);
        path.is_file().then_some(path)
    }

    /// The 3D room cut open and seen from outside, or the best photo if there is none.
    pub fn cover(&self, stamp: &str) -> Option<PathBuf> {
        let _drawing = self.drawing.lock().unwrap();
        let Some(ply) = self.ply(stamp) else {
            return self.photo(stamp, &self.get(stamp)?.cover?.file);
        };
        let picture = ply.with_file_name(PICTURE);
        if !picture.is_file() {
            let drawn = self
                .scene(stamp, &ply)
                .and_then(|s| cover::png(&s))
                .and_then(|png| write_private_file(&picture, &png).map_err(|e| e.to_string()));
            if let Err(e) = drawn {
                eprintln!("Could not draw {stamp}: {e}");
                return None;
            }
        }
        Some(picture)
    }

    /// Everything the 3D page shows, see [`crate::scan`].
    pub fn packed(&self, stamp: &str) -> Option<Result<Vec<u8>, String>> {
        let ply = self.ply(stamp)?;
        let room = self.get(stamp)?;
        let label = Label {
            stamp: Some(room.stamp),
            name: room.name,
            ply_bytes: room.room_bytes,
            all_bytes: room.room_bytes + room.photo_bytes,
        };
        Some(
            self.scene(stamp, &ply)
                .and_then(|scene| pack(&label, &scene)),
        )
    }

    fn scene(&self, stamp: &str, ply: &Path) -> Result<Scene, String> {
        let dir = self.root.join(stamp);
        let from = |file: &str| {
            let aligned = dir.join("aligned").join(file);
            if aligned.is_file() {
                aligned
            } else {
                dir.join("capture").join(file)
            }
        };
        // The room can be shown without them.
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
        for folder in ["", "capture", "capture/images", "aligned"] {
            let Ok(entries) = fs::read_dir(dir.join(folder)) else {
                continue;
            };
            for entry in entries.flatten().filter(|e| e.path().is_file()) {
                let file = entry.file_name();
                let name = Path::new(stamp).join(folder).join(file);
                zip.start_file(name.to_string_lossy().replace('\\', "/"), plain)?;
                io::copy(&mut File::open(entry.path())?, &mut zip)?;
            }
        }
        Ok(zip.finish()?)
    }

    /// Returns false if there is no such room.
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
}
