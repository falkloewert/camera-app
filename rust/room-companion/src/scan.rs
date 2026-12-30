//! Turns a developed scan into the small format of the 3D page. The same bytes go into a shared file.
//!
//! Gzip of: length of the JSON head as u32, the head, then one block after the other: positions of all splats as u16,
//! scales, rotations, colors with opacity, viewpoints, and the same without scale and rotation for measured points.

use flate2::{write::GzEncoder, Compression};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Write;
use std::path::Path;
use std::thread;

/// Smaller angles between two photos do not help the 3D room, see `docs/forschung/raumscan.md`.
const VIEWPOINT_DEGREES: f32 = 8.0;
/// Photos beyond this many viewpoints change nothing visible.
const MOST_VIEWPOINTS: usize = 4;
/// Height at which the outside view starts to be cut open.
const CUT_HEIGHT: f32 = 1.5;

pub type Vec3 = [f32; 3];

pub fn sub(a: Vec3, b: Vec3) -> Vec3 {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}

pub fn dot(a: Vec3, b: Vec3) -> f32 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

#[derive(Default)]
pub struct Splats {
    /// Where the scan started and in which direction.
    pub start: [f32; 6],
    pub position: Vec<Vec3>,
    /// Logarithm of the size along each axis.
    pub scale: Vec<Vec3>,
    /// Quaternion w x y z, normalized.
    pub rotation: Vec<[f32; 4]>,
    /// Red, green, blue and opacity.
    pub color: Vec<[u8; 4]>,
}

/// Measured points with their color.
#[derive(Default)]
pub struct Points {
    pub position: Vec<Vec3>,
    pub color: Vec<[u8; 4]>,
}

/// Where floor, ceiling and walls are. Leaves out stray splats and what was seen through windows.
#[derive(Debug, Clone, Copy, Serialize)]
pub struct Bounds {
    pub low: Vec3,
    pub high: Vec3,
    /// Everything above is removed when looking from outside.
    pub cut: f32,
}

/// A photo in the room: the camera and the corners of the picture one meter in front of it.
#[derive(Debug, Clone, Serialize)]
pub struct Photo {
    pub file: String,
    pub eye: Vec3,
    /// Top left, top right, bottom right, bottom left.
    pub corners: [Vec3; 4],
}

struct Ply {
    comments: Vec<String>,
    count: usize,
    /// Name, offset and whether it is a single byte.
    columns: Vec<(String, usize, bool)>,
    stride: usize,
    body: Vec<u8>,
}

impl Ply {
    fn read(path: &Path) -> Result<Self, String> {
        let mut raw = fs::read(path).map_err(|e| e.to_string())?;
        let mark = b"end_header\n";
        let end = raw[..raw.len().min(16384)]
            .windows(mark.len())
            .position(|w| w == mark)
            .ok_or("no PLY header")?
            + mark.len();
        let head = String::from_utf8_lossy(&raw[..end]).into_owned();
        let (mut comments, mut columns, mut count, mut stride) = (vec![], vec![], 0usize, 0usize);
        for line in head.lines() {
            let words: Vec<&str> = line.split_whitespace().collect();
            match words.as_slice() {
                ["format", kind, _] if *kind != "binary_little_endian" => {
                    return Err(format!("unsupported PLY format {kind}"))
                }
                ["comment", ..] => comments.push(line.to_string()),
                ["element", "vertex", n] => count = n.parse().map_err(|_| "bad PLY header")?,
                ["element", ..] => return Err("unsupported PLY element".into()),
                ["property", "float" | "float32", name] => {
                    columns.push((name.to_string(), stride, false));
                    stride += 4;
                }
                ["property", "uchar" | "uint8", name] => {
                    columns.push((name.to_string(), stride, true));
                    stride += 1;
                }
                ["property", ..] => return Err("unsupported PLY property".into()),
                _ => {}
            }
        }
        let body = raw.split_off(end);
        if stride == 0 || count.checked_mul(stride).is_none_or(|n| n > body.len()) {
            return Err("PLY is incomplete".into());
        }
        Ok(Self {
            comments,
            count,
            columns,
            stride,
            body,
        })
    }

    /// One value for each row and column.
    fn table<const N: usize>(&self, names: [&str; N]) -> Result<Vec<[f32; N]>, String> {
        let mut at = [(0, false); N];
        for (slot, name) in at.iter_mut().zip(names) {
            let column = self.columns.iter().find(|c| c.0 == name);
            *slot = column
                .map(|c| (c.1, c.2))
                .ok_or(format!("PLY has no {name}"))?;
        }
        let rows = self.body.chunks_exact(self.stride).take(self.count);
        Ok(rows
            .map(|row| {
                at.map(|(i, byte)| {
                    if byte {
                        return row[i] as f32;
                    }
                    let value = f32::from_le_bytes([row[i], row[i + 1], row[i + 2], row[i + 3]]);
                    if value.is_finite() {
                        value
                    } else {
                        0.0
                    }
                })
            })
            .collect())
    }
}

const XYZ: [&str; 3] = ["x", "y", "z"];

impl Splats {
    pub fn read(path: &Path) -> Result<Self, String> {
        let ply = Ply::read(path)?;
        let mut start = [0.0, 0.0, 0.0, 0.0, 0.0, -1.0];
        let line = ply.comments.iter().find(|c| c.contains("Room scan start"));
        if let Some(line) = line {
            for (slot, word) in start.iter_mut().zip(line.split_whitespace().skip(4)) {
                *slot = word.parse().unwrap_or(*slot);
            }
        }
        let byte = |v: f32| (v.clamp(0.0, 1.0) * 255.0).round() as u8;
        Ok(Self {
            start,
            position: ply.table(XYZ)?,
            scale: ply.table(["scale_0", "scale_1", "scale_2"])?,
            rotation: ply
                .table(["rot_0", "rot_1", "rot_2", "rot_3"])?
                .into_iter()
                .map(|q| {
                    let length = q.iter().map(|v| v * v).sum::<f32>().sqrt();
                    if length > 0.0 {
                        q.map(|v| v / length)
                    } else {
                        [1.0, 0.0, 0.0, 0.0]
                    }
                })
                .collect(),
            color: ply
                .table(["f_dc_0", "f_dc_1", "f_dc_2", "opacity"])?
                .into_iter()
                .map(|[r, g, b, o]| {
                    let light = |v: f32| byte(0.5 + 0.282_094_8 * v);
                    [light(r), light(g), light(b), byte(1.0 / (1.0 + (-o).exp()))]
                })
                .collect(),
        })
    }

    pub fn bounds(&self) -> Bounds {
        let mut solid: Vec<usize> = (0..self.position.len())
            .filter(|&i| self.color[i][3] > 127)
            .collect();
        if solid.len() < 100 {
            solid = (0..self.position.len()).collect();
        }
        let (mut low, mut high) = ([0.0; 3], [1.0; 3]);
        if !solid.is_empty() {
            for axis in 0..3 {
                let mut values: Vec<f32> = solid.iter().map(|&i| self.position[i][axis]).collect();
                values.sort_by(f32::total_cmp);
                let at = |share: f32| values[(share * (values.len() - 1) as f32) as usize];
                (low[axis], high[axis]) = (at(0.01), at(0.98));
            }
        }
        let cut = (low[1] + CUT_HEIGHT).min(high[1] - 0.3);
        Bounds { low, high, cut }
    }
}

impl Points {
    pub fn read(path: &Path) -> Result<Self, String> {
        let ply = Ply::read(path)?;
        Ok(Self {
            position: ply.table(XYZ)?,
            color: ply
                .table(["red", "green", "blue"])?
                .into_iter()
                .map(|[r, g, b]| [r as u8, g as u8, b as u8, 255])
                .collect(),
        })
    }
}

#[derive(Deserialize)]
struct Transforms {
    #[serde(flatten)]
    shared: Lens,
    frames: Vec<Frame>,
}

#[derive(Deserialize)]
struct Frame {
    file_path: String,
    transform_matrix: [[f32; 4]; 4],
    #[serde(flatten)]
    own: Lens,
}

#[derive(Deserialize)]
struct Lens {
    w: Option<f32>,
    h: Option<f32>,
    fl_x: Option<f32>,
    fl_y: Option<f32>,
    cx: Option<f32>,
    cy: Option<f32>,
}

/// All photos in the order they were taken.
pub fn read_photos(transforms: &str) -> Result<Vec<Photo>, String> {
    let all: Transforms = serde_json::from_str(transforms).map_err(|e| e.to_string())?;
    let mut photos = Vec::with_capacity(all.frames.len());
    for frame in all.frames {
        let get = |pick: fn(&Lens) -> Option<f32>| pick(&frame.own).or(pick(&all.shared));
        let (Some(w), Some(h), Some(fx)) = (get(|l| l.w), get(|l| l.h), get(|l| l.fl_x)) else {
            return Err("a photo has no lens data".into());
        };
        let fy = get(|l| l.fl_y).unwrap_or(fx);
        let (cx, cy) = (
            get(|l| l.cx).unwrap_or(w / 2.0),
            get(|l| l.cy).unwrap_or(h / 2.0),
        );
        let m = frame.transform_matrix;
        let eye = [m[0][3], m[1][3], m[2][3]];
        // The camera looks along -z.
        let corner = |px: f32, py: f32| {
            let (x, y) = ((px - cx) / fx, (cy - py) / fy);
            [0, 1, 2].map(|i| eye[i] + m[i][0] * x + m[i][1] * y - m[i][2])
        };
        photos.push(Photo {
            file: frame.file_path,
            eye,
            corners: [
                corner(0.0, 0.0),
                corner(w, 0.0),
                corner(w, h),
                corner(0.0, h),
            ],
        });
    }
    // A sharper photo replaces an older one in the list, but its number keeps counting up.
    photos.sort_by(|a, b| a.file.cmp(&b.file));
    Ok(photos)
}

/// What a photo sees, with a small depth map so that nothing is counted through walls.
struct Sight {
    eye: Vec3,
    right: Vec3,
    up: Vec3,
    forward: Vec3,
    /// Edges of the picture one meter away: left, right, bottom, top.
    edges: [f32; 4],
    nearest: Vec<f32>,
}

const SIGHT_W: usize = 64;
const SIGHT_H: usize = 36;

impl Sight {
    fn new(photo: &Photo, splats: &Splats) -> Self {
        let [tl, tr, _, bl] = photo.corners;
        let unit = |v: Vec3| {
            let length = dot(v, v).sqrt().max(1e-6);
            v.map(|a| a / length)
        };
        let (right, down) = (unit(sub(tr, tl)), unit(sub(bl, tl)));
        let up = down.map(|v| -v);
        let forward = [
            up[1] * right[2] - up[2] * right[1],
            up[2] * right[0] - up[0] * right[2],
            up[0] * right[1] - up[1] * right[0],
        ];
        let at = |corner: Vec3, axis: Vec3| dot(sub(corner, photo.eye), axis);
        let mut sight = Self {
            eye: photo.eye,
            right,
            up,
            forward,
            edges: [at(tl, right), at(tr, right), at(bl, up), at(tl, up)],
            nearest: vec![f32::MAX; SIGHT_W * SIGHT_H],
        };
        for (p, color) in splats.position.iter().zip(&splats.color) {
            if color[3] < 128 {
                continue;
            }
            if let Some((cell, depth)) = sight.project(*p) {
                sight.nearest[cell] = sight.nearest[cell].min(depth);
            }
        }
        sight
    }

    fn project(&self, p: Vec3) -> Option<(usize, f32)> {
        let d = sub(p, self.eye);
        let depth = dot(d, self.forward);
        if depth < 0.2 {
            return None;
        }
        let [left, right, bottom, top] = self.edges;
        let x = (dot(d, self.right) / depth - left) / (right - left);
        let y = (dot(d, self.up) / depth - bottom) / (top - bottom);
        if !(0.0..1.0).contains(&x) || !(0.0..1.0).contains(&y) {
            return None;
        }
        let cell = (y * SIGHT_H as f32) as usize * SIGHT_W + (x * SIGHT_W as f32) as usize;
        Some((cell, depth))
    }

    fn sees(&self, p: Vec3) -> bool {
        self.project(p)
            .is_some_and(|(cell, depth)| depth <= self.nearest[cell] * 1.1 + 0.15)
    }
}

/// From how many clearly different directions each point was photographed.
fn viewpoints(points: &[Vec3], sights: &[Sight]) -> Vec<u8> {
    let limit = VIEWPOINT_DEGREES.to_radians().cos();
    let count = |p: &Vec3| {
        let mut seen: Vec<Vec3> = Vec::with_capacity(MOST_VIEWPOINTS);
        for sight in sights {
            if seen.len() == MOST_VIEWPOINTS {
                break;
            }
            let d = sub(*p, sight.eye);
            let length = dot(d, d).sqrt().max(1e-6);
            let ray = d.map(|v| v / length);
            if seen.iter().all(|s| dot(*s, ray) < limit) && sight.sees(*p) {
                seen.push(ray);
            }
        }
        seen.len() as u8
    };
    in_parallel(points, count)
}

fn in_parallel<T: Sync, R: Send>(items: &[T], work: impl Fn(&T) -> R + Sync) -> Vec<R> {
    let threads = thread::available_parallelism().map_or(4, |n| n.get());
    let size = items.len().div_ceil(threads).max(1);
    thread::scope(|s| {
        let parts: Vec<_> = items
            .chunks(size)
            .map(|part| s.spawn(|| part.iter().map(&work).collect::<Vec<R>>()))
            .collect();
        parts.into_iter().flat_map(|p| p.join().unwrap()).collect()
    })
}

/// What the page has to know besides the 3D data.
#[derive(Debug, Default, Clone, Serialize)]
pub struct Label {
    pub stamp: Option<String>,
    pub name: Option<String>,
    /// Size of the 3D file and of everything kept for this scan.
    pub ply_bytes: u64,
    pub all_bytes: u64,
}

#[derive(Serialize)]
struct Head<'a> {
    #[serde(flatten)]
    label: &'a Label,
    splats: usize,
    points: usize,
    start: [f32; 6],
    bounds: Bounds,
    /// Lowest and highest value of the shortened numbers.
    position: [Vec3; 2],
    scale: [f32; 2],
    photos: &'a [Photo],
}

pub fn pack(
    label: &Label,
    splats: &Splats,
    points: &Points,
    photos: &[Photo],
) -> Result<Vec<u8>, String> {
    let sights = in_parallel(photos, |p| Sight::new(p, splats));
    let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
    for p in splats.position.iter().chain(&points.position) {
        for axis in 0..3 {
            low[axis] = low[axis].min(p[axis]);
            high[axis] = high[axis].max(p[axis]);
        }
    }
    let sizes = splats.scale.iter().flatten();
    let scale = sizes.fold([f32::MAX, f32::MIN], |[a, b], &v| [a.min(v), b.max(v)]);
    let head = serde_json::to_vec(&Head {
        label,
        splats: splats.position.len(),
        points: points.position.len(),
        start: splats.start,
        bounds: splats.bounds(),
        position: [low, high],
        scale,
        photos,
    })
    .map_err(|e| e.to_string())?;

    let part = |v: f32, low: f32, high: f32| (v - low) / (high - low).max(1e-6);
    let mut out = (head.len() as u32).to_le_bytes().to_vec();
    out.extend(head);
    let place = |out: &mut Vec<u8>, all: &[Vec3]| {
        for p in all {
            for axis in 0..3 {
                let v = (part(p[axis], low[axis], high[axis]) * 65535.0).round() as u16;
                out.extend(v.to_le_bytes());
            }
        }
    };
    place(&mut out, &splats.position);
    for s in &splats.scale {
        out.extend(s.map(|v| (part(v, scale[0], scale[1]) * 255.0).round() as u8));
    }
    for q in &splats.rotation {
        out.extend(q.map(|v| (v * 127.0).round() as i8 as u8));
    }
    out.extend(splats.color.iter().flatten());
    out.extend(viewpoints(&splats.position, &sights));
    place(&mut out, &points.position);
    out.extend(points.color.iter().flatten());
    out.extend(viewpoints(&points.position, &sights));

    let mut gzip = GzEncoder::new(Vec::new(), Compression::fast());
    gzip.write_all(&out).map_err(|e| e.to_string())?;
    gzip.finish().map_err(|e| e.to_string())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use flate2::read::GzDecoder;
    use std::io::Read;

    /// A PLY as the worker writes it: solid gray balls of 5 cm.
    pub(crate) fn ply_of(places: &[Vec3]) -> Vec<u8> {
        let names = [
            "x", "y", "z", "scale_0", "scale_1", "scale_2", "opacity", "rot_0", "rot_1", "rot_2",
            "rot_3", "f_dc_0", "f_dc_1", "f_dc_2",
        ];
        let mut out = format!(
            "ply\nformat binary_little_endian 1.0\ncomment Room scan start 1 2 3 0 0 -1\nelement vertex {}\n{}end_header\n",
            places.len(),
            names.map(|n| format!("property float {n}\n")).concat()
        )
        .into_bytes();
        for p in places {
            let size = 0.05f32.ln();
            let row = [
                p[0], p[1], p[2], size, size, size, 6.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            ];
            out.extend(row.iter().flat_map(|v| v.to_le_bytes()));
        }
        out
    }

    fn splats_of(places: &[Vec3]) -> Splats {
        let path = std::env::temp_dir().join(format!(
            "room-companion-ply-{}",
            crate::auth::random_hex(6).unwrap()
        ));
        fs::write(&path, ply_of(places)).unwrap();
        let splats = Splats::read(&path).unwrap();
        fs::remove_file(&path).unwrap();
        splats
    }

    fn photos_at(eyes: &[Vec3]) -> Vec<Photo> {
        let frames: Vec<String> = eyes
            .iter()
            .enumerate()
            .map(|(i, e)| {
                format!(
                    r#"{{"file_path":"images/{i}.jpg","transform_matrix":[[1,0,0,{}],[0,1,0,{}],[0,0,1,{}],[0,0,0,1]]}}"#,
                    e[0], e[1], e[2]
                )
            })
            .collect();
        let shared = r#""w":100,"h":100,"fl_x":50,"fl_y":50,"cx":50,"cy":50"#;
        read_photos(&format!(r#"{{{shared},"frames":[{}]}}"#, frames.join(","))).unwrap()
    }

    #[test]
    fn photo_corners_follow_the_camera() {
        let photo = &photos_at(&[[1.0, 2.0, 3.0]])[0];
        assert_eq!(photo.eye, [1.0, 2.0, 3.0]);
        // 90° of view, looking along -z.
        assert_eq!(photo.corners[0], [0.0, 3.0, 2.0]);
        assert_eq!(photo.corners[2], [2.0, 1.0, 2.0]);
    }

    #[test]
    fn only_different_and_free_views_count() {
        // A wall of balls at z = -2 and one ball far behind it.
        let mut places: Vec<Vec3> = (0..81 * 81)
            .map(|i| {
                [
                    (i % 81) as f32 * 0.1 - 4.0,
                    (i / 81) as f32 * 0.1 - 4.0,
                    -2.0,
                ]
            })
            .collect();
        places.push([0.0, 0.0, -4.0]);
        let splats = splats_of(&places);
        let sights = |eyes: &[Vec3]| -> Vec<Sight> {
            let photos = photos_at(eyes);
            photos.iter().map(|p| Sight::new(p, &splats)).collect()
        };
        let (middle, behind) = ([0.0, 0.0, -2.0], [0.0, 0.0, -4.0]);
        // Turning or a tiny step is still one viewpoint, half a meter to the side is another.
        let same = sights(&[[0.0; 3], [0.0; 3], [0.1, 0.0, 0.0]]);
        assert_eq!(viewpoints(&[middle, behind], &same), [1, 0]);
        let two = sights(&[[0.0; 3], [0.5, 0.0, 0.0]]);
        assert_eq!(viewpoints(&[middle, behind], &two), [2, 0]);
        // Behind the camera.
        assert_eq!(viewpoints(&[[0.0, 0.0, 1.0]], &two), [0]);
    }

    #[test]
    fn packed_scan_has_all_parts() {
        let splats = splats_of(&[[0.0, 0.0, -2.0], [1.0, 2.0, -3.0]]);
        let points = Points {
            position: vec![[0.5, 1.0, -2.5]],
            color: vec![[1, 2, 3, 255]],
        };
        let label = Label {
            name: Some("Büro </script>".into()),
            ..Label::default()
        };
        let packed = pack(&label, &splats, &points, &photos_at(&[[0.0; 3]])).unwrap();
        let mut raw = Vec::new();
        GzDecoder::new(&packed[..]).read_to_end(&mut raw).unwrap();
        let length = u32::from_le_bytes(raw[..4].try_into().unwrap()) as usize;
        let head: serde_json::Value = serde_json::from_slice(&raw[4..4 + length]).unwrap();
        assert_eq!(head["name"], "Büro </script>");
        assert_eq!(head["start"][2], 3.0);
        assert_eq!((&head["splats"], &head["points"]), (&2.into(), &1.into()));
        let body = &raw[4 + length..];
        assert_eq!(body.len(), 2 * (6 + 3 + 4 + 4 + 1) + 6 + 4 + 1);
        // The point lies in the middle of both splats.
        let x = u16::from_le_bytes([body[36], body[37]]);
        assert_eq!(x, 32768);
    }

    #[test]
    fn broken_files_are_refused() {
        let path = std::env::temp_dir().join(format!(
            "room-companion-ply-{}",
            crate::auth::random_hex(6).unwrap()
        ));
        let whole = ply_of(&[[0.0; 3]]);
        for bytes in [&whole[..whole.len() - 1], b"ply\nend_header\n", b""] {
            fs::write(&path, bytes).unwrap();
            assert!(Splats::read(&path).is_err());
        }
        fs::remove_file(&path).unwrap();
    }
}
