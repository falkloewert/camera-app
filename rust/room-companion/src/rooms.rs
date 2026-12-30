//! Keeps every developed scan on this computer until the user deletes it on the browser page.

use crate::archive::validate_image_rel_path;
use crate::auth::write_private_file;
use crate::jobs::{is_valid_stamp, JobState};
use crate::metrics::Sample;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

/// One attempt to develop a scan.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Run {
    pub started_at: u64,
    pub finished_at: u64,
    pub state: JobState,
    /// Seconds spent aligning, preparing, training and saving.
    pub stage_secs: [f32; 4],
    pub splats: u32,
    pub summary: Option<String>,
    pub error: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub samples: Vec<Sample>,
}

/// The photo shown for a room.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Cover {
    pub file: String,
    /// Clockwise degrees that bring the photo upright. The phone stores sensor orientation.
    pub turn: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Room {
    pub stamp: String,
    pub device_name: String,
    pub photos: u32,
    /// Photos and camera positions.
    pub photo_bytes: u64,
    /// Size of the 3D room, 0 while no run has succeeded.
    pub room_bytes: u64,
    pub cover: Option<Cover>,
    /// Oldest first, never empty.
    pub runs: Vec<Run>,
}

pub struct RoomStore {
    root: PathBuf,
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
        Ok(Self { root })
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Takes over photos and result of a finished run. The caller serializes calls and still owns `result`, which the
    /// phone downloads afterwards. An older 3D room is only ever replaced by a complete new one.
    pub fn keep(
        &self,
        stamp: &str,
        device_name: &str,
        run: Run,
        capture: &Path,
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
            fs::rename(&fresh, &ply)?;
        }
        let mut runs = self.get(stamp).map(|r| r.runs).unwrap_or_default();
        runs.push(run);
        let (count, image_bytes) = measure(&photos.join("images"));
        let room = Room {
            stamp: stamp.to_string(),
            device_name: device_name.to_string(),
            photos: count,
            photo_bytes: image_bytes + measure(&photos).1,
            room_bytes: fs::metadata(&ply).map(|m| m.len()).unwrap_or(0),
            cover: fs::read_to_string(photos.join("transforms.json"))
                .ok()
                .and_then(|t| choose_cover(&t)),
            runs,
        };
        let json = serde_json::to_vec(&room)?;
        write_private_file(&dir.join("room.json"), &json).map_err(io::Error::other)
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

    pub fn cover(&self, stamp: &str) -> Option<PathBuf> {
        let file = self.get(stamp)?.cover?.file;
        validate_image_rel_path(&file).ok()?;
        let path = self.root.join(stamp).join("capture").join(file);
        path.is_file().then_some(path)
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
