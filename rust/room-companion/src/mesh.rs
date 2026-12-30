//! Builds a surface from the depth images of the phone and the finished splats and paints it with the photos.
//!
//! 1. Every depth image is moved to the refined camera positions. More of them are drawn from the splats, one for each
//!    photo. The distances of both are corrected with triangulated points.
//! 2. All images are averaged in a grid which holds the distance to the nearest surface (TSDF).
//! 3. The surface is taken out of the grid as squares (surface nets), small floating pieces are left out.
//! 4. Each square gets 8 x 8 texels, colored from the photos which see it best.

use crate::archive::{validate_image_rel_path, DEPTH_IMAGES};
use crate::cover::{Blob, View as Eye};
use crate::scan::{
    dot, in_parallel, read_photos, sub, viewpoints, Lens as Numbers, Points, Sight, Splats,
    Transforms, Vec3,
};
use flate2::{read::GzDecoder, write::GzEncoder, Compression};
use image::{codecs::jpeg::JpegEncoder, ExtendedColorType};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{self, BufReader, Read, Write};
use std::path::Path;
use std::thread;

/// Edge length of the grid. The phone measures one depth value about every 2.5 cm at 3 m.
const CELL: f32 = 0.025;
/// Large rooms get larger cells instead of more memory.
const MOST_CELLS: usize = 40_000_000;
/// More squares would need a picture that some graphics chips refuse.
const MOST_SQUARES: usize = 400_000;
/// Depth further away than this is mostly noise.
const FARTHEST: f32 = 6.0;
/// A cell needs this much evidence before a surface goes through it.
const ENOUGH_WEIGHT: f32 = 5.0;
/// Gaps up to about twice this many cells are closed.
const CLOSE: usize = 3;
/// Passes that take the ripples out of the surface.
const SMOOTHING: usize = 8;
/// Raw depth is noticeably more exact than the smoothed one, see `docs/forschung/raumscan.md`.
const RAW_WEIGHT: f32 = 15.0;
/// The splats know distances better than the phone, and also where it measured nothing: on bare walls and shiny things.
const SPLAT_WEIGHT: f32 = 40.0;
const RAW_CONFIDENCE: u8 = 128;
/// Smaller connected pieces, in square meters, are noise.
const SMALLEST_PIECE: f32 = 0.3;
/// Texels along a square. Also the block size of JPEG, so that squares do not bleed into each other.
const PATCH: usize = 8;

fn add(a: Vec3, b: Vec3) -> Vec3 {
    [a[0] + b[0], a[1] + b[1], a[2] + b[2]]
}
fn scale(a: Vec3, f: f32) -> Vec3 {
    a.map(|v| v * f)
}
fn cross(a: Vec3, b: Vec3) -> Vec3 {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}
fn length(a: Vec3) -> f32 {
    dot(a, a).sqrt()
}
fn unit(a: Vec3) -> Vec3 {
    scale(a, 1.0 / length(a).max(1e-20))
}
fn lerp(a: Vec3, b: Vec3, t: f32) -> Vec3 {
    add(a, scale(sub(b, a), t))
}

/// Camera with x to the right, y up, looking along -z.
#[derive(Clone, Copy, Debug)]
struct Pose {
    eye: Vec3,
    right: Vec3,
    up: Vec3,
    back: Vec3,
}

impl Pose {
    fn local(&self, p: Vec3) -> Vec3 {
        let d = sub(p, self.eye);
        [dot(d, self.right), dot(d, self.up), dot(d, self.back)]
    }
    fn turn(&self, v: Vec3) -> Vec3 {
        add(
            add(scale(self.right, v[0]), scale(self.up, v[1])),
            scale(self.back, v[2]),
        )
    }
    fn world(&self, p: Vec3) -> Vec3 {
        add(self.eye, self.turn(p))
    }
    /// Where `self` ends up when `from` is moved to `to`.
    fn carried(&self, from: &Pose, to: &Pose) -> Pose {
        let turn = |v: Vec3| to.turn([dot(v, from.right), dot(v, from.up), dot(v, from.back)]);
        Pose {
            eye: to.world(from.local(self.eye)),
            right: turn(self.right),
            up: turn(self.up),
            back: turn(self.back),
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct Lens {
    w: usize,
    h: usize,
    fx: f32,
    fy: f32,
    cx: f32,
    cy: f32,
    k1: f32,
    k2: f32,
}

impl Lens {
    /// Pixel for a point in front of the camera.
    fn pixel(&self, p: Vec3) -> Option<(f32, f32)> {
        let depth = -p[2];
        if depth < 0.05 {
            return None;
        }
        let (x, y) = (p[0] / depth, -p[1] / depth);
        let r2 = x * x + y * y;
        // The lens formula only holds inside the picture.
        if r2 > 1.5 {
            return None;
        }
        let bend = 1.0 + r2 * (self.k1 + r2 * self.k2);
        Some((self.fx * x * bend + self.cx, self.fy * y * bend + self.cy))
    }
}

struct Shot {
    file: String,
    pose: Pose,
    lens: Lens,
}

fn read_shots(path: &Path) -> Result<Vec<Shot>, String> {
    let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    let all: Transforms = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    all.frames
        .iter()
        .map(|frame| {
            let get = |pick: fn(&Numbers) -> Option<f32>| pick(&frame.own).or(pick(&all.shared));
            let (Some(w), Some(h), Some(fx)) = (get(|n| n.w), get(|n| n.h), get(|n| n.fl_x)) else {
                return Err("a photo has no lens data".to_string());
            };
            let m = frame.transform_matrix;
            let column = |i: usize| [m[0][i], m[1][i], m[2][i]];
            Ok(Shot {
                file: frame.file_path.clone(),
                pose: Pose {
                    eye: column(3),
                    right: column(0),
                    up: column(1),
                    back: column(2),
                },
                lens: Lens {
                    w: w as usize,
                    h: h as usize,
                    fx,
                    fy: get(|n| n.fl_y).unwrap_or(fx),
                    cx: get(|n| n.cx).unwrap_or(w / 2.0),
                    cy: get(|n| n.cy).unwrap_or(h / 2.0),
                    k1: get(|n| n.k1).unwrap_or(0.0),
                    k2: get(|n| n.k2).unwrap_or(0.0),
                },
            })
        })
        .collect()
}

/// One depth image: meters along the viewing direction, 0 where nothing was measured, and how much each value counts.
struct Depth {
    pose: Pose,
    lens: Lens,
    meters: Vec<f32>,
    weight: Vec<f32>,
}

fn read_depths(path: &Path) -> Result<Vec<Depth>, String> {
    let file = File::open(path).map_err(|e| e.to_string())?;
    let mut from = BufReader::new(GzDecoder::new(BufReader::new(file)));
    let mut all = vec![];
    loop {
        let mut head = [0u8; 8];
        match from.read(&mut head[..1]) {
            Ok(0) => return Ok(all),
            Ok(_) => {}
            // The phone may have stopped in the middle of the file.
            Err(_) => return Ok(all),
        }
        let Some(depth) = read_depth(&mut from, head) else {
            return Ok(all);
        };
        all.push(depth);
    }
}

fn read_depth(from: &mut impl Read, mut head: [u8; 8]) -> Option<Depth> {
    from.read_exact(&mut head[1..]).ok()?;
    let int = |b: &[u8]| u32::from_be_bytes([b[0], b[1], b[2], b[3]]) as usize;
    let (w, h) = (int(&head[..4]), int(&head[4..]));
    if !(16..=640).contains(&w) || !(16..=640).contains(&h) {
        return None;
    }
    let mut numbers = [0u8; 64];
    from.read_exact(&mut numbers).ok()?;
    let n: Vec<f32> = numbers
        .chunks_exact(4)
        .map(|b| f32::from_be_bytes([b[0], b[1], b[2], b[3]]))
        .collect();
    if n.iter().any(|v| !v.is_finite()) || n[0] < 1.0 || n[1] < 1.0 {
        return None;
    }
    let mut map = |bytes: usize| {
        let mut raw = vec![0u8; w * h * bytes];
        from.read_exact(&mut raw).ok().map(|_| raw)
    };
    let smooth = map(2)?;
    let mm =
        |raw: &[u8], i: usize| u16::from_be_bytes([raw[2 * i], raw[2 * i + 1]]) as f32 / 1000.0;
    let mut meters: Vec<f32> = (0..w * h).map(|i| mm(&smooth, i)).collect();
    let mut weight = vec![1.0; w * h];
    let mut flag = [0u8];
    from.read_exact(&mut flag).ok()?;
    if flag[0] == 1 {
        let mut map = |bytes: usize| {
            let mut raw = vec![0u8; w * h * bytes];
            from.read_exact(&mut raw).ok().map(|_| raw)
        };
        let (raw, sure) = (map(2)?, map(1)?);
        for i in 0..w * h {
            let exact = mm(&raw, i);
            if sure[i] >= RAW_CONFIDENCE && exact > 0.0 {
                meters[i] = exact;
                weight[i] = RAW_WEIGHT;
            }
        }
    }
    let v = |i: usize| [n[i], n[i + 1], n[i + 2]];
    let mut depth = Depth {
        pose: Pose {
            eye: v(4),
            right: v(7),
            up: v(10),
            back: v(13),
        },
        lens: Lens {
            w,
            h,
            fx: n[0],
            fy: n[1],
            cx: n[2],
            cy: n[3],
            k1: 0.0,
            k2: 0.0,
        },
        meters,
        weight,
    };
    depth.drop_edges();
    Some(depth)
}

impl Depth {
    /// Between a thing and the wall behind it, depth images hold values which belong to neither.
    fn drop_edges(&mut self) {
        let (w, h) = (self.lens.w, self.lens.h);
        let old = self.meters.clone();
        for y in 0..h {
            for x in 0..w {
                let d = old[y * w + x];
                let jumps = |nx: usize, ny: usize| (old[ny * w + nx] - d).abs() > 0.06 * d;
                let edge = x == 0 || y == 0 || x + 1 == w || y + 1 == h;
                if edge
                    || d <= 0.1
                    || d > FARTHEST
                    || jumps(x - 1, y)
                    || jumps(x + 1, y)
                    || jumps(x, y - 1)
                    || jumps(x, y + 1)
                {
                    self.meters[y * w + x] = 0.0;
                }
                // Errors grow with the distance.
                self.weight[y * w + x] /= (d * d).max(1.0);
            }
        }
    }

    fn at(&self, u: f32, v: f32) -> Option<(f32, f32)> {
        let (x, y) = (u.round(), v.round());
        if x < 0.0 || y < 0.0 || x >= self.lens.w as f32 || y >= self.lens.h as f32 {
            return None;
        }
        let i = y as usize * self.lens.w + x as usize;
        let d = self.meters[i];
        (d > 0.0).then_some((d, self.weight[i]))
    }
}

/// Distances as the splats show them from the place of each photo. They come from the photos alone and also know places
/// where the phone measured nothing.
fn splat_depths(splats: &Splats, shots: &[Shot]) -> Vec<Depth> {
    const SHRINK: usize = 12;
    in_parallel(shots, |shot| {
        let (w, h) = (shot.lens.w / SHRINK, shot.lens.h / SHRINK);
        let small = |v: f32| v / SHRINK as f32;
        let lens = Lens {
            w,
            h,
            fx: small(shot.lens.fx),
            fy: small(shot.lens.fx),
            cx: small(shot.lens.cx),
            cy: small(shot.lens.cy),
            k1: 0.0,
            k2: 0.0,
        };
        let view = Eye {
            eye: shot.pose.eye,
            right: shot.pose.right,
            up: shot.pose.up,
            forward: scale(shot.pose.back, -1.0),
            focal: lens.fx,
            middle: [lens.cx, lens.cy],
        };
        let mut blobs: Vec<Blob> = (0..splats.position.len())
            .filter(|&i| {
                // The trainer never draws splats whose middle lies outside its picture.
                let p = shot.pose.local(splats.position[i]);
                lens.pixel(p).is_some_and(|(u, v)| {
                    (-1.0..=w as f32 + 1.0).contains(&u) && (-1.0..=h as f32 + 1.0).contains(&v)
                })
            })
            .filter_map(|i| Blob::new(splats, i, &view))
            .collect();
        blobs.sort_by(|a, b| a.depth.total_cmp(&b.depth));
        // The distance at which half of the light is used up. A thin veil in front changes nothing.
        let mut light = vec![1.0f32; w * h];
        let mut meters = vec![0.0; w * h];
        for blob in &blobs {
            blob.cover(w, h, |at, alpha| {
                let before = light[at];
                light[at] *= 1.0 - alpha;
                if before > 0.5 && light[at] <= 0.5 {
                    meters[at] = blob.depth;
                }
            });
        }
        // Not solid enough to be a surface.
        for (d, light) in meters.iter_mut().zip(&light) {
            if *light > 0.1 {
                *d = 0.0;
            }
        }
        let mut depth = Depth {
            pose: shot.pose,
            lens,
            weight: vec![SPLAT_WEIGHT; w * h],
            meters,
        };
        depth.drop_edges();
        depth
    })
}

/// Moves the depth images from the positions of the phone to the refined ones.
fn align(depths: &mut [Depth], phone: &[Shot], refined: &[Shot]) {
    let target: HashMap<&str, &Pose> = refined.iter().map(|s| (s.file.as_str(), &s.pose)).collect();
    let pairs: Vec<(&Pose, &Pose)> = phone
        .iter()
        .filter_map(|s| target.get(s.file.as_str()).map(|t| (&s.pose, *t)))
        .collect();
    for depth in depths {
        let far = |p: &Pose| {
            let d = sub(p.eye, depth.pose.eye);
            dot(d, d) + 0.25 * (1.0 - dot(p.back, depth.pose.back))
        };
        if let Some((from, to)) = pairs.iter().min_by(|a, b| far(a.0).total_cmp(&far(b.0))) {
            depth.pose = depth.pose.carried(from, to);
        }
    }
}

/// Corrects the distance of each image with points that were triangulated from several photos.
///
fn calibrate(depths: &mut [Depth], landmarks: &[Vec3]) {
    let ratios = |depth: &Depth| -> Vec<f32> {
        landmarks
            .iter()
            .filter_map(|&p| {
                let local = depth.pose.local(p);
                let (u, v) = depth.lens.pixel(local)?;
                let ratio = -local[2] / depth.at(u, v)?.0;
                // Anything else is hidden behind something or an outlier.
                (0.8..1.2).contains(&ratio).then_some(ratio)
            })
            .collect()
    };
    let middle = |values: &mut Vec<f32>| {
        values.sort_by(f32::total_cmp);
        values.get(values.len() / 2).copied()
    };
    let mut each: Vec<Vec<f32>> = depths.iter().map(&ratios).collect();
    let mut all: Vec<f32> = each.iter().flatten().copied().collect();
    let common = middle(&mut all).unwrap_or(1.0);
    for (depth, own) in depths.iter_mut().zip(&mut each) {
        // Few points say little about one image, then the factor of all images counts more.
        let share = own.len() as f32 / (own.len() as f32 + 30.0);
        let factor = middle(own).unwrap_or(common) * share + common * (1.0 - share);
        depth.meters.iter_mut().for_each(|d| *d *= factor);
    }
}

struct Grid {
    low: Vec3,
    cell: f32,
    size: [usize; 3],
    /// Distance to the surface in cut-off lengths, positive in front of it.
    distance: Vec<f32>,
    weight: Vec<f32>,
}

fn threads() -> usize {
    thread::available_parallelism().map_or(4, |n| n.get())
}

impl Grid {
    fn fuse(depths: &[Depth], low: Vec3, high: Vec3, mut cell: f32) -> Self {
        let span = sub(high, low);
        let count = |cell: f32| span.map(|v| (v / cell).ceil().max(2.0) as usize + 1);
        while count(cell).iter().product::<usize>() > MOST_CELLS {
            cell *= 1.1;
        }
        let size = count(cell);
        let layer = size[0] * size[1];
        let mut grid = Self {
            low,
            cell,
            size,
            distance: vec![1.0; layer * size[2]],
            weight: vec![0.0; layer * size[2]],
        };
        let cutoff = cell * 4.0;
        let layers = size[2].div_ceil(threads() * 4).max(1);
        let work: Vec<_> = grid
            .distance
            .chunks_mut(layer * layers)
            .zip(grid.weight.chunks_mut(layer * layers))
            .enumerate()
            .collect();
        let queue = std::sync::Mutex::new(work);
        thread::scope(|s| {
            for _ in 0..threads() {
                s.spawn(|| loop {
                    let Some((part, (distance, weight))) = queue.lock().unwrap().pop() else {
                        return;
                    };
                    for depth in depths {
                        for (i, row) in distance.chunks_mut(size[0]).enumerate() {
                            let (y, z) = (i % size[1], i / size[1] + part * layers);
                            let start =
                                [low[0], low[1] + y as f32 * cell, low[2] + z as f32 * cell];
                            let weights = &mut weight[i * size[0]..(i + 1) * size[0]];
                            fuse_row(depth, start, cell, cutoff, row, weights);
                        }
                    }
                });
            }
        });
        grid.close_gaps();
        grid
    }

    /// Forgets cells with too little evidence and continues the surface a little into the unknown.
    fn close_gaps(&mut self) {
        let [nx, ny, nz] = self.size;
        self.weight
            .iter_mut()
            .filter(|w| **w < ENOUGH_WEIGHT)
            .for_each(|w| *w = 0.0);
        let sides = [1, nx, nx * ny];
        for _ in 0..CLOSE {
            let mut found = vec![];
            for z in 1..nz - 1 {
                for y in 1..ny - 1 {
                    for i in self.index(1, y, z)..self.index(nx - 1, y, z) {
                        if self.weight[i] > 0.0 {
                            continue;
                        }
                        let (mut sum, mut count, mut near) = (0.0, 0.0, false);
                        for j in sides.iter().flat_map(|s| [i - s, i + s]) {
                            if self.weight[j] > 0.0 {
                                sum += self.distance[j];
                                count += 1.0;
                                near |= self.distance[j].abs() < 0.99;
                            }
                        }
                        if near && count >= 2.0 {
                            found.push((i, sum / count));
                        }
                    }
                }
            }
            for (i, value) in found {
                self.distance[i] = value;
                self.weight[i] = 1e-3;
            }
        }
    }

    fn index(&self, x: usize, y: usize, z: usize) -> usize {
        (z * self.size[1] + y) * self.size[0] + x
    }
}

fn fuse_row(
    depth: &Depth,
    start: Vec3,
    cell: f32,
    cutoff: f32,
    row: &mut [f32],
    weights: &mut [f32],
) {
    let first = depth.pose.local(start);
    let step = [depth.pose.right[0], depth.pose.up[0], depth.pose.back[0]].map(|v| v * cell);
    let lens = &depth.lens;
    // Most of the grid lies outside of the picture. Each border cuts off one end of the row.
    let (right, bottom) = (lens.w as f32 - lens.cx, lens.h as f32 - lens.cy);
    let (mut from, mut to) = (0.0f32, row.len() as f32);
    for border in [
        [lens.fx, 0.0, -lens.cx - 0.5],
        [-lens.fx, 0.0, -right],
        [0.0, -lens.fy, -lens.cy - 0.5],
        [0.0, lens.fy, -bottom],
    ] {
        let (at, change) = (dot(border, first), dot(border, step));
        if change.abs() < 1e-9 {
            if at < 0.0 {
                return;
            }
        } else if change > 0.0 {
            from = from.max(-at / change);
        } else {
            to = to.min(-at / change);
        }
    }
    if from >= to {
        return;
    }
    let (from, to) = (from as usize, to.ceil() as usize);
    let cells = row[from..to].iter_mut().zip(&mut weights[from..to]);
    for (x, (value, total)) in cells.enumerate() {
        let p = add(first, scale(step, (from + x) as f32));
        let along = -p[2];
        if !(0.1..FARTHEST + cutoff).contains(&along) {
            continue;
        }
        let u = lens.fx * p[0] / along + lens.cx;
        let v = -lens.fy * p[1] / along + lens.cy;
        let Some((measured, weight)) = depth.at(u, v) else {
            continue;
        };
        let gap = measured - along;
        if gap < -cutoff {
            continue;
        }
        let near = (gap / cutoff).min(1.0);
        *value = (*value * *total + near * weight) / (*total + weight);
        *total = (*total + weight).min(400.0);
    }
}

/// Squares with four corners, wound counterclockwise seen from the room.
#[derive(Default)]
struct Mesh {
    position: Vec<Vec3>,
    normal: Vec<Vec3>,
    quads: Vec<[u32; 4]>,
}

impl Mesh {
    /// Surface nets: one vertex for each cell through which the surface goes, one square for each crossed edge.
    fn of(grid: &Grid) -> Self {
        let [nx, ny, nz] = grid.size;
        let mut mesh = Self::default();
        let mut vertex: HashMap<usize, u32> = HashMap::new();
        for z in 0..nz - 1 {
            for y in 0..ny - 1 {
                for x in 0..nx - 1 {
                    let corner = |i: usize| grid.index(x + (i & 1), y + (i >> 1 & 1), z + (i >> 2));
                    let values: [f32; 8] = std::array::from_fn(|i| grid.distance[corner(i)]);
                    let inside = values.iter().filter(|v| **v < 0.0).count();
                    if inside == 0 || inside == 8 {
                        continue;
                    }
                    if (0..8).any(|i| grid.weight[corner(i)] <= 0.0) {
                        continue;
                    }
                    let (mut sum, mut count) = ([0.0; 3], 0.0);
                    for a in 0..8usize {
                        for bit in [1, 2, 4] {
                            let b = a | bit;
                            if b == a || (values[a] < 0.0) == (values[b] < 0.0) {
                                continue;
                            }
                            let t = values[a] / (values[a] - values[b]);
                            let place =
                                |i: usize| [(i & 1) as f32, (i >> 1 & 1) as f32, (i >> 2) as f32];
                            sum = add(sum, lerp(place(a), place(b), t));
                            count += 1.0;
                        }
                    }
                    let middle = add(scale(sum, 1.0 / count), [x as f32, y as f32, z as f32]);
                    vertex.insert(grid.index(x, y, z), mesh.position.len() as u32);
                    mesh.position.push(add(grid.low, scale(middle, grid.cell)));
                }
            }
        }
        let stride = [1, nx, nx * ny];
        for z in 1..nz - 1 {
            for y in 1..ny - 1 {
                for x in 1..nx - 1 {
                    let here = grid.index(x, y, z);
                    for axis in 0..3 {
                        let (a, b) = (grid.distance[here], grid.distance[here + stride[axis]]);
                        if (a < 0.0) == (b < 0.0) {
                            continue;
                        }
                        let (p, q) = (stride[(axis + 1) % 3], stride[(axis + 2) % 3]);
                        let cells = [here - p - q, here - q, here, here - p];
                        let [Some(a1), Some(a2), Some(a3), Some(a4)] =
                            cells.map(|c| vertex.get(&c).copied())
                        else {
                            continue;
                        };
                        // Positive is the open room, so the square faces it.
                        mesh.quads.push(if a < 0.0 {
                            [a1, a2, a3, a4]
                        } else {
                            [a4, a3, a2, a1]
                        });
                    }
                }
            }
        }
        mesh.drop_small_pieces(grid.cell);
        mesh.smooth(SMOOTHING);
        mesh.normal = normals(&mesh.position, &mesh.quads);
        mesh
    }

    fn drop_small_pieces(&mut self, cell: f32) {
        let mut parent: Vec<u32> = (0..self.position.len() as u32).collect();
        fn root(parent: &mut [u32], mut i: u32) -> u32 {
            while parent[i as usize] != i {
                parent[i as usize] = parent[parent[i as usize] as usize];
                i = parent[i as usize];
            }
            i
        }
        for quad in &self.quads {
            for i in 1..4 {
                let (a, b) = (root(&mut parent, quad[0]), root(&mut parent, quad[i]));
                parent[a as usize] = b;
            }
        }
        let mut count: HashMap<u32, usize> = HashMap::new();
        for quad in &self.quads {
            *count.entry(root(&mut parent, quad[0])).or_default() += 1;
        }
        let least = (SMALLEST_PIECE / (cell * cell)) as usize;
        self.quads
            .retain(|q| count[&root(&mut parent, q[0])] >= least);
        self.drop_unused();
    }

    /// Corners that no longer belong to a square.
    fn drop_unused(&mut self) {
        let mut new = vec![u32::MAX; self.position.len()];
        let old = std::mem::take(&mut self.position);
        for corner in self.quads.iter_mut().flatten() {
            let slot = &mut new[*corner as usize];
            if *slot == u32::MAX {
                *slot = self.position.len() as u32;
                self.position.push(old[*corner as usize]);
            }
            *corner = *slot;
        }
    }

    /// Removes ripples without shrinking: each pass smooths and then goes back a little further.
    fn smooth(&mut self, passes: usize) {
        for pass in 0..passes * 2 {
            let mut sum = vec![[0.0f32; 3]; self.position.len()];
            let mut count = vec![0.0f32; self.position.len()];
            for quad in &self.quads {
                for i in 0..4 {
                    let (a, b) = (quad[i] as usize, quad[(i + 1) % 4] as usize);
                    sum[a] = add(sum[a], self.position[b]);
                    sum[b] = add(sum[b], self.position[a]);
                    count[a] += 1.0;
                    count[b] += 1.0;
                }
            }
            let amount = if pass % 2 == 0 { 0.5 } else { -0.52 };
            for (i, p) in self.position.iter_mut().enumerate() {
                if count[i] > 0.0 {
                    *p = lerp(*p, scale(sum[i], 1.0 / count[i]), amount);
                }
            }
        }
    }
}

fn normals(position: &[Vec3], quads: &[[u32; 4]]) -> Vec<Vec3> {
    let mut normals = vec![[0.0; 3]; position.len()];
    for quad in quads {
        let [a, b, c, d] = quad.map(|i| position[i as usize]);
        let normal = cross(sub(c, a), sub(d, b));
        for &i in quad {
            normals[i as usize] = add(normals[i as usize], normal);
        }
    }
    // 3D programs refuse directions without a length. A few corners between folded squares have none.
    let whole = |n: Vec3| {
        if length(n) > 1e-12 {
            unit(n)
        } else {
            [0.0, 1.0, 0.0]
        }
    };
    normals.into_iter().map(whole).collect()
}

/// Calls `paint` for each pixel of a triangle with the share of each corner and the depth. Corners are column, row and
/// depth.
pub fn fill(t: [Vec3; 3], w: usize, h: usize, mut paint: impl FnMut(usize, usize, Vec3, f32)) {
    let [a, b, c] = t;
    let area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
    let range = |k: usize, most: usize| {
        let low = a[k].min(b[k]).min(c[k]).ceil().max(0.0) as usize;
        let high = a[k].max(b[k]).max(c[k]).floor() + 1.0;
        low..(high.max(0.0) as usize).min(most)
    };
    if area.abs() < 1e-9 {
        return;
    }
    for y in range(1, h) {
        for x in range(0, w) {
            let side = |a: Vec3, b: Vec3| {
                ((b[0] - a[0]) * (y as f32 - a[1]) - (b[1] - a[1]) * (x as f32 - a[0])) / area
            };
            let near = [side(b, c) / a[2], side(c, a) / b[2], side(a, b) / c[2]];
            if near.iter().any(|v| *v < 0.0) {
                continue;
            }
            let depth = 1.0 / near.iter().sum::<f32>();
            paint(x, y, near.map(|v| v * depth), depth);
        }
    }
}

/// Rows count down, so the front of a triangle turns the other way.
pub fn is_front([a, b, c]: [Vec3; 3]) -> bool {
    (b[0] - a[0]) * (c[1] - a[1]) < (b[1] - a[1]) * (c[0] - a[0])
}

/// What a photo sees of the mesh: distance for each pixel of a small picture.
struct View {
    w: usize,
    h: usize,
    shrink: f32,
    depth: Vec<f32>,
}

impl View {
    fn new(shot: &Shot, mesh: &Mesh) -> Self {
        let shrink = 6.0;
        let (w, h) = (
            (shot.lens.w as f32 / shrink) as usize,
            (shot.lens.h as f32 / shrink) as usize,
        );
        let mut view = Self {
            w,
            h,
            shrink,
            depth: vec![f32::MAX; w * h],
        };
        let corners: Vec<Option<[f32; 3]>> = mesh
            .position
            .iter()
            .map(|&p| {
                let local = shot.pose.local(p);
                let (u, v) = shot.lens.pixel(local)?;
                Some([u / shrink, v / shrink, -local[2]])
            })
            .collect();
        for quad in &mesh.quads {
            let q = quad.map(|i| corners[i as usize]);
            let [Some(a), Some(b), Some(c), Some(d)] = q else {
                continue;
            };
            for triangle in [[a, b, c], [a, c, d]] {
                fill(triangle, w, h, |x, y, _, depth| {
                    let slot = &mut view.depth[y * w + x];
                    *slot = slot.min(depth);
                });
            }
        }
        view
    }

    /// False close to edges as well: the mesh is a few centimeters off there and would take the wrong color.
    fn sees(&self, u: f32, v: f32, depth: f32) -> bool {
        let (x, y) = ((u / self.shrink) as isize, (v / self.shrink) as isize);
        for (dx, dy) in [(0, 0), (2, 0), (-2, 0), (0, 2), (0, -2)] {
            let (x, y) = (x + dx, y + dy);
            if x < 0 || y < 0 || x >= self.w as isize || y >= self.h as isize {
                return false;
            }
            if depth > self.depth[y as usize * self.w + x as usize] * 1.02 + 0.04 {
                return false;
            }
        }
        true
    }
}

struct Picture {
    w: usize,
    h: usize,
    rgb: Vec<u8>,
}

/// Photos are compared at this fraction of their size.
const SMALL: usize = 8;

impl Picture {
    fn smaller(&self, times: usize) -> Self {
        let (w, h) = (self.w / times, self.h / times);
        let mut rgb = Vec::with_capacity(w * h * 3);
        for y in 0..h {
            for x in 0..w {
                let mut sum = [0u32; 3];
                for row in 0..times {
                    let start = 3 * ((y * times + row) * self.w + x * times);
                    for pixel in self.rgb[start..start + 3 * times].chunks_exact(3) {
                        (0..3).for_each(|k| sum[k] += pixel[k] as u32);
                    }
                }
                rgb.extend(sum.map(|v| (v / (times * times) as u32) as u8));
            }
        }
        Self { w, h, rgb }
    }

    fn at(&self, u: f32, v: f32) -> Vec3 {
        let (u, v) = (
            u.clamp(0.0, self.w as f32 - 1.001),
            v.clamp(0.0, self.h as f32 - 1.001),
        );
        let (x, y) = (u as usize, v as usize);
        let (fx, fy) = (u - x as f32, v - y as f32);
        let get = |x: usize, y: usize| {
            let i = 3 * (y * self.w + x);
            [0, 1, 2].map(|k| self.rgb[i + k] as f32)
        };
        lerp(
            lerp(get(x, y), get(x + 1, y), fx),
            lerp(get(x, y + 1), get(x + 1, y + 1), fx),
            fy,
        )
    }
}

/// Details up to this size come from the best photos of a place, everything larger is the mean of all that show it.
/// Otherwise a line shows where the view of one photo ends, because no two photos have quite the same light.
const TONE_SIZE: f32 = 0.08;

/// A photo in several sizes, each half as large as the one before, to look up its color without the details.
struct Tones(Vec<Picture>);

impl Tones {
    fn new(small: Picture) -> Self {
        let mut all = vec![small];
        while all.len() < 6 && all.last().is_some_and(|p| p.w.min(p.h) >= 8) {
            all.push(all[all.len() - 1].smaller(2));
        }
        Self(all)
    }

    /// Mean color around a place, `size` pixels of the photo wide.
    fn at(&self, u: f32, v: f32, size: f32) -> Vec3 {
        let level = (size / SMALL as f32)
            .log2()
            .clamp(0.0, (self.0.len() - 1) as f32);
        let one = |level: usize| {
            let shrink = (SMALL << level) as f32;
            self.0[level].at((u + 0.5) / shrink - 0.5, (v + 0.5) / shrink - 0.5)
        };
        let (from, to) = (level.floor(), level.ceil());
        lerp(one(from as usize), one(to as usize), level - from)
    }
}

/// What one photo gives to the mesh: its colors, and the squares it sees with the score for each.
type Share = (Tones, Vec<(u32, f32)>);

/// The phone exposes each photo on its own. Compares photos where they show the same square and returns a factor for red,
/// green and blue of each photo, so that walls do not get patches.
fn brightness(
    picks: &[[Pick; MOST_PHOTOS]],
    shots: usize,
    color: impl Fn(usize, usize) -> Option<Vec3>,
) -> Vec<Vec3> {
    let mut pairs: HashMap<(u32, u32), (f32, Vec3)> = HashMap::new();
    for (q, list) in picks.iter().enumerate() {
        for (a, first) in list.iter().enumerate() {
            for second in &list[a + 1..] {
                if second.score <= 0.0 {
                    continue;
                }
                let usable = |c: &Vec3| c.iter().all(|v| (12.0..240.0).contains(v));
                let get = |p: &Pick| color(q, p.shot as usize).filter(usable);
                let (Some(x), Some(y)) = (get(first), get(second)) else {
                    continue;
                };
                let gap: Vec3 = std::array::from_fn(|k| (y[k] / x[k]).ln());
                // Such a difference is not exposure, the photos show different things there.
                if gap.iter().any(|g| g.abs() > 0.9) {
                    continue;
                }
                for (key, sign) in [
                    ((first.shot, second.shot), 1.0),
                    ((second.shot, first.shot), -1.0),
                ] {
                    let sum = pairs.entry(key).or_default();
                    sum.0 += 1.0;
                    sum.1 = add(sum.1, scale(gap, sign));
                }
            }
        }
    }
    let mut near: Vec<Vec<(usize, f32, Vec3)>> = vec![vec![]; shots];
    for ((a, b), (count, sum)) in pairs {
        near[a as usize].push((b as usize, count, sum));
    }
    let mut gain = vec![[0.0f32; 3]; shots];
    for _ in 0..300 {
        for a in 0..shots {
            // The added 5 % keep a photo close to how it was taken.
            let total: f32 = near[a].iter().map(|n| n.1).sum::<f32>() * 1.05;
            if total < 20.0 {
                continue;
            }
            let sum = near[a].iter().fold([0.0; 3], |s, (b, count, gap)| {
                add(s, add(scale(gain[*b], *count), *gap))
            });
            gain[a] = scale(sum, 1.0 / total);
        }
    }
    gain.into_iter().map(|g| g.map(f32::exp)).collect()
}

/// The painted surface.
struct Texture {
    side: usize,
    rgb: Vec<u8>,
}

/// Photos which color one square.
const MOST_PHOTOS: usize = 3;

#[derive(Clone, Copy)]
struct Pick {
    shot: u32,
    score: f32,
}

const TEXELS: usize = PATCH * PATCH;
/// Squares this far from a photographed one still get its color. The rest is left out.
const SPREAD: usize = 4;

/// Continues the colors into squares which no photo shows. False for squares that stay without color.
fn spread(mesh: &Mesh, sums: &mut [[f32; 4]]) -> Vec<bool> {
    let last = PATCH - 1;
    let corners = [0, last, PATCH * last + last, PATCH * last];
    let mut known: Vec<bool> = sums
        .chunks_exact(TEXELS)
        .map(|patch| patch.iter().all(|t| t[3] > 0.0))
        .collect();
    let mut color = vec![[0.0f32; 4]; mesh.position.len()];
    let collect = |color: &mut [[f32; 4]], q: usize, patch: &[[f32; 4]]| {
        for (&i, at) in mesh.quads[q].iter().zip(corners) {
            let t = patch[at];
            (0..3).for_each(|k| color[i as usize][k] += t[k] / t[3]);
            color[i as usize][3] += 1.0;
        }
    };
    for (q, patch) in sums.chunks_exact(TEXELS).enumerate() {
        if known[q] {
            collect(&mut color, q, patch);
        }
    }
    for _ in 0..SPREAD {
        let before = color.clone();
        for (q, patch) in sums.chunks_exact_mut(TEXELS).enumerate() {
            let near = mesh.quads[q].map(|i| before[i as usize]);
            let all = near
                .iter()
                .fold([0.0f32; 4], |s, c| std::array::from_fn(|k| s[k] + c[k]));
            if known[q] || all[3] == 0.0 {
                continue;
            }
            let mean = |c: [f32; 4]| [c[0] / c[3], c[1] / c[3], c[2] / c[3]];
            let c = near.map(|c| if c[3] > 0.0 { mean(c) } else { mean(all) });
            for (t, texel) in patch.iter_mut().enumerate() {
                let along = |i: usize| i as f32 / last as f32;
                let (s, r) = (along(t % PATCH), along(t / PATCH));
                let [r, g, b] = lerp(lerp(c[0], c[1], s), lerp(c[3], c[2], s), r);
                *texel = [r, g, b, 1.0];
            }
            known[q] = true;
            collect(&mut color, q, patch);
        }
    }
    known
}

/// `open` loads one photo.
fn paint(
    mesh: &mut Mesh,
    shots: &[Shot],
    open: impl Fn(&Shot) -> Option<Picture> + Sync,
) -> Texture {
    let surface = mesh;
    let mesh = &*surface;
    let nothing = Pick {
        shot: u32::MAX,
        score: 0.0,
    };
    let next = std::sync::atomic::AtomicUsize::new(0);
    let each = |work: &(dyn Fn(usize) + Sync)| {
        next.store(0, std::sync::atomic::Ordering::Relaxed);
        thread::scope(|s| {
            for _ in 0..threads() {
                s.spawn(|| loop {
                    let i = next.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    if i >= shots.len() {
                        return;
                    }
                    work(i)
                });
            }
        })
    };
    let middle = |quad: &[u32; 4]| {
        let sum = quad
            .iter()
            .fold([0.0; 3], |s, &i| add(s, mesh.position[i as usize]));
        scale(sum, 0.25)
    };
    // First look which photos see each square best.
    let picks = std::sync::Mutex::new(vec![[nothing; MOST_PHOTOS]; mesh.quads.len()]);
    let tones: Vec<std::sync::OnceLock<Share>> = shots.iter().map(|_| Default::default()).collect();
    each(&|i| {
        let shot = &shots[i];
        let Some(picture) = open(shot) else {
            return;
        };
        let view = View::new(shot, mesh);
        let mut found = vec![];
        for (q, quad) in mesh.quads.iter().enumerate() {
            let p = middle(quad);
            let local = shot.pose.local(p);
            let Some((u, v)) = shot.lens.pixel(local) else {
                continue;
            };
            if !view.sees(u, v, -local[2]) {
                continue;
            }
            let ray = sub(shot.pose.eye, p);
            let facing = dot(unit(ray), mesh.normal[quad[0] as usize]);
            if facing < 0.15 {
                continue;
            }
            // Pixels per square meter, fading out towards the border of the photo.
            let border = (u.min(shot.lens.w as f32 - u)).min(v.min(shot.lens.h as f32 - v));
            let fade = (border / 200.0).min(1.0);
            found.push((q as u32, facing * fade / dot(ray, ray).max(0.25)));
        }
        let mut picks = picks.lock().unwrap();
        for &(q, score) in &found {
            let list = &mut picks[q as usize];
            if score > list[MOST_PHOTOS - 1].score {
                list[MOST_PHOTOS - 1] = Pick {
                    shot: i as u32,
                    score,
                };
                list.sort_by(|a, b| b.score.total_cmp(&a.score));
            }
        }
        drop(picks);
        let _ = tones[i].set((Tones::new(picture.smaller(SMALL)), found));
    });
    let picks = picks.into_inner().unwrap();

    let gains = brightness(&picks, shots.len(), |q, i| {
        let (u, v) = shots[i]
            .lens
            .pixel(shots[i].pose.local(middle(&mesh.quads[q])))?;
        Some(tones[i].get()?.0.at(u, v, 0.0))
    });
    // Color of a place in a photo without the details, with the brightness of the photo evened out.
    let tone = |i: usize, p: Vec3| {
        let local = shots[i].pose.local(p);
        let (u, v) = shots[i].lens.pixel(local)?;
        let size = shots[i].lens.fx * TONE_SIZE / -local[2];
        let c = tones[i].get()?.0.at(u, v, size);
        Some([0, 1, 2].map(|k| c[k] * gains[i][k]))
    };
    let mut mean = vec![[0.0f32; 4]; mesh.position.len()];
    for (i, seen) in tones.iter().enumerate() {
        for &(q, score) in seen.get().map_or(&[][..], |t| &t.1) {
            let quad = &mesh.quads[q as usize];
            let Some(c) = tone(i, middle(quad)) else {
                continue;
            };
            for &i in quad {
                let sum = &mut mean[i as usize];
                (0..3).for_each(|k| sum[k] += c[k] * score);
                sum[3] += score;
            }
        }
    }

    // At a corner the photos of all squares around it count. So neighbors agree there and no seams show.
    let mut corner: Vec<Vec<Pick>> = vec![vec![]; mesh.position.len()];
    for (quad, list) in mesh.quads.iter().zip(&picks) {
        for &i in quad {
            for pick in list.iter().filter(|p| p.score > 0.0) {
                let at = &mut corner[i as usize];
                // The best photo clearly counts most, otherwise small errors of the positions blur everything.
                let weight = (pick.score / list[0].score).powi(6);
                match at.iter_mut().find(|p| p.shot == pick.shot) {
                    Some(old) => old.score += weight,
                    None => at.push(Pick {
                        shot: pick.shot,
                        score: weight,
                    }),
                }
            }
        }
    }
    let mut wanted: Vec<Vec<(u32, [f32; 4])>> = vec![vec![]; shots.len()];
    for (q, quad) in mesh.quads.iter().enumerate() {
        let mut list: Vec<(u32, [f32; 4])> = vec![];
        for (k, &i) in quad.iter().enumerate() {
            for pick in &corner[i as usize] {
                match list.iter_mut().find(|l| l.0 == pick.shot) {
                    Some(old) => old.1[k] = pick.score,
                    None => {
                        let mut weights = [0.0; 4];
                        weights[k] = pick.score;
                        list.push((pick.shot, weights));
                    }
                }
            }
        }
        for (shot, weights) in list {
            wanted[shot as usize].push((q as u32, weights));
        }
    }

    let sums = std::sync::Mutex::new(vec![[0.0f32; 4]; mesh.quads.len() * TEXELS]);
    each(&|i| {
        if wanted[i].is_empty() {
            return;
        }
        let Some(picture) = open(&shots[i]) else {
            return;
        };
        let shot = &shots[i];
        let mut found = Vec::with_capacity(wanted[i].len());
        for (q, weights) in &wanted[i] {
            let p = mesh.quads[*q as usize].map(|i| mesh.position[i as usize]);
            let [Some(a), Some(b), Some(c), Some(d)] = p.map(|p| tone(i, p)) else {
                continue;
            };
            let mut patch = [[0.0f32; 4]; TEXELS];
            for (t, texel) in patch.iter_mut().enumerate() {
                let along = |i: usize| i as f32 / (PATCH - 1) as f32;
                let (s, r) = (along(t % PATCH), along(t / PATCH));
                let place = lerp(lerp(p[0], p[1], s), lerp(p[3], p[2], s), r);
                let weight = (weights[0] * (1.0 - s) + weights[1] * s) * (1.0 - r)
                    + (weights[3] * (1.0 - s) + weights[2] * s) * r;
                if weight <= 0.0 {
                    continue;
                }
                let Some((u, v)) = shot.lens.pixel(shot.pose.local(place)) else {
                    continue;
                };
                let color = picture.at(u, v);
                let own = lerp(lerp(a, b, s), lerp(d, c, s), r);
                let detail = |k: usize| (color[k] * gains[i][k] - own[k]) * weight;
                *texel = [detail(0), detail(1), detail(2), weight];
            }
            found.push((*q as usize, patch));
        }
        let mut sums = sums.lock().unwrap();
        for (q, patch) in found {
            for (sum, own) in sums[q * TEXELS..].iter_mut().zip(patch) {
                (0..4).for_each(|k| sum[k] += own[k]);
            }
        }
    });
    let mut sums = sums.into_inner().unwrap();
    for (quad, patch) in mesh.quads.iter().zip(sums.chunks_exact_mut(TEXELS)) {
        let near = quad.map(|i| mean[i as usize]);
        // A square without a photo of its own gets its color later, from its neighbors.
        if near.iter().any(|c| c[3] <= 0.0) {
            patch.fill([0.0; 4]);
            continue;
        }
        let [a, b, c, d] = near.map(|c| [c[0] / c[3], c[1] / c[3], c[2] / c[3]]);
        for (t, texel) in patch.iter_mut().enumerate().filter(|(_, t)| t[3] > 0.0) {
            let along = |i: usize| i as f32 / (PATCH - 1) as f32;
            let (s, r) = (along(t % PATCH), along(t / PATCH));
            let all = lerp(lerp(a, b, s), lerp(d, c, s), r);
            for k in 0..3 {
                texel[k] = (texel[k] / texel[3] + all[k]).clamp(0.0, 255.0);
            }
            texel[3] = 1.0;
        }
    }
    let known = spread(mesh, &mut sums);
    let sums: Vec<[f32; 4]> = sums
        .chunks_exact(TEXELS)
        .zip(&known)
        .filter(|(_, known)| **known)
        .flat_map(|(patch, _)| patch.iter().copied())
        .collect();
    let mut keep = known.iter();
    let mesh = surface;
    mesh.quads.retain(|_| *keep.next().unwrap());
    let across = (mesh.quads.len() as f32).sqrt().ceil().max(1.0) as usize;
    let side = across * PATCH;
    let mut rgb = vec![60u8; side * side * 3];
    for (i, sum) in sums.iter().enumerate() {
        if sum[3] <= 0.0 {
            continue;
        }
        let (q, t) = (i / TEXELS, i % TEXELS);
        let (x, y) = (
            q % across * PATCH + t % PATCH,
            q / across * PATCH + t / PATCH,
        );
        for k in 0..3 {
            rgb[3 * (y * side + x) + k] = (sum[k] / sum[3]).round() as u8;
        }
    }
    Texture { side, rgb }
}

/// Middle of the texel at a corner of a square, between 0 and 1.
fn texture_place(quad: usize, corner: usize, side: usize) -> [f32; 2] {
    let across = side / PATCH;
    let last = (PATCH - 1) as f32;
    let (s, r) = [(0.0, 0.0), (last, 0.0), (last, last), (0.0, last)][corner];
    [
        ((quad % across * PATCH) as f32 + 0.5 + s) / side as f32,
        ((quad / across * PATCH) as f32 + 0.5 + r) / side as f32,
    ]
}

/// The finished surface as it is kept on disk. Where a square finds its colors follows from its number.
pub struct Surface {
    pub position: Vec<Vec3>,
    pub quads: Vec<[u32; 4]>,
    /// Viewpoints of each corner for the heatmap.
    pub seen: Vec<u8>,
    /// Width and height of the picture.
    pub side: usize,
    pub jpeg: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
struct Head {
    corners: usize,
    squares: usize,
    side: usize,
    jpeg: usize,
    /// Lowest and highest place, in between are 65535 steps.
    position: [Vec3; 2],
}

impl Surface {
    /// `dir` is the folder of a scan. Older versions of the app sent no depth images, then the splats have to do.
    pub fn build(dir: &Path) -> Result<Self, String> {
        Self::from_capture(dir, &dir.join("capture"))
    }

    pub fn from_capture(dir: &Path, capture: &Path) -> Result<Self, String> {
        let depth_images = capture.join(DEPTH_IMAGES);
        let mut depths = if depth_images.is_file() {
            read_depths(&depth_images)?
        } else {
            vec![]
        };
        let mut shots = read_shots(&capture.join("transforms.json"))?;
        let measured = Points::read(&capture.join("points3d.ply"))?.position;
        let mut points = measured.clone();
        let aligned = dir.join("aligned");
        let refined = read_shots(&aligned.join("transforms.json"));
        let splats = Splats::read(&dir.join("room.ply"))?;
        let mut from_splats = splat_depths(&splats, refined.as_ref().unwrap_or(&shots));
        drop(splats);
        if let (Ok(refined), Ok(all)) = (refined, Points::read(&aligned.join("points3d.ply"))) {
            align(&mut depths, &shots, &refined);
            shots = refined;
            // `room-sfm` writes the triangulated points first and then those of the phone.
            let exact = all.position.len().saturating_sub(measured.len());
            calibrate(&mut depths, &all.position[..exact]);
            calibrate(&mut from_splats, &all.position[..exact]);
            points = all.position;
        }
        depths.extend(from_splats);
        if depths.is_empty() || points.len() < 100 {
            return Err("too little depth for a surface".into());
        }
        let (mut low, mut high) = ([0.0; 3], [0.0; 3]);
        for axis in 0..3 {
            let mut values: Vec<f32> = points.iter().map(|p| p[axis]).collect();
            values.sort_by(f32::total_cmp);
            low[axis] = values[values.len() / 100] - 0.15;
            high[axis] = values[values.len() * 98 / 100] + 0.15;
        }
        let mut cell = CELL;
        let mut mesh = Mesh::of(&Grid::fuse(&depths, low, high, cell));
        while mesh.quads.len() > MOST_SQUARES {
            cell *= 1.05 * (mesh.quads.len() as f32 / MOST_SQUARES as f32).sqrt();
            mesh = Mesh::of(&Grid::fuse(&depths, low, high, cell));
        }
        drop(depths);
        let texture = paint(&mut mesh, &shots, |shot| {
            validate_image_rel_path(&shot.file).ok()?;
            let photo = image::open(capture.join(&shot.file)).ok()?.into_rgb8();
            let (w, h) = (photo.width() as usize, photo.height() as usize);
            ((w, h) == (shot.lens.w, shot.lens.h)).then(|| Picture {
                w,
                h,
                rgb: photo.into_raw(),
            })
        });
        mesh.drop_unused();
        if mesh.quads.is_empty() {
            return Err("the photos show nothing of the surface".into());
        }
        let photos = fs::read_to_string(dir.join("aligned/transforms.json"))
            .or_else(|_| fs::read_to_string(capture.join("transforms.json")))
            .map_err(|e| e.to_string())
            .and_then(|t| read_photos(&t))?;
        let sights: Vec<Sight> = in_parallel(&photos, |p| Sight::new(p, &mesh.position));
        let mut jpeg = vec![];
        let side = texture.side as u32;
        JpegEncoder::new_with_quality(&mut jpeg, 88)
            .encode(&texture.rgb, side, side, ExtendedColorType::Rgb8)
            .map_err(|e| e.to_string())?;
        Ok(Self {
            seen: viewpoints(&mesh.position, &sights),
            position: mesh.position,
            quads: mesh.quads,
            side: texture.side,
            jpeg,
        })
    }

    /// Gzip of: length of the JSON head as u32, the head, places of all corners as u16, their viewpoints, the four
    /// corners of each square as steps from the square before, and the picture.
    pub fn pack(&self) -> io::Result<Vec<u8>> {
        let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
        for p in &self.position {
            for axis in 0..3 {
                low[axis] = low[axis].min(p[axis]);
                high[axis] = high[axis].max(p[axis]);
            }
        }
        let head = serde_json::to_vec(&Head {
            corners: self.position.len(),
            squares: self.quads.len(),
            side: self.side,
            jpeg: self.jpeg.len(),
            position: [low, high],
        })?;
        let mut out = (head.len() as u32).to_le_bytes().to_vec();
        out.extend(head);
        for p in &self.position {
            for axis in 0..3 {
                let part = (p[axis] - low[axis]) / (high[axis] - low[axis]).max(1e-6);
                out.extend(((part * 65535.0).round() as u16).to_le_bytes());
            }
        }
        out.extend(&self.seen);
        let mut before = [0u32; 4];
        for quad in &self.quads {
            for (now, old) in quad.iter().zip(before) {
                out.extend(now.wrapping_sub(old).to_le_bytes());
            }
            before = *quad;
        }
        out.extend(&self.jpeg);
        let mut gzip = GzEncoder::new(Vec::new(), Compression::default());
        gzip.write_all(&out)?;
        gzip.finish()
    }

    pub fn unpack(packed: &[u8]) -> io::Result<Self> {
        let mut raw = vec![];
        GzDecoder::new(packed).read_to_end(&mut raw)?;
        let broken = || io::Error::other("the surface is incomplete");
        let mut rest = &raw[..];
        let mut take = |n: usize| {
            let (part, after) = rest.split_at_checked(n).ok_or_else(broken)?;
            rest = after;
            Ok::<&[u8], io::Error>(part)
        };
        let int = |b: &[u8]| u32::from_le_bytes([b[0], b[1], b[2], b[3]]);
        let length = int(take(4)?) as usize;
        let head: Head = serde_json::from_slice(take(length)?)?;
        let [low, high] = head.position;
        let place = |row: &[u8]| {
            std::array::from_fn(|k| {
                let part = u16::from_le_bytes([row[2 * k], row[2 * k + 1]]) as f32 / 65535.0;
                low[k] + part * (high[k] - low[k])
            })
        };
        let position = take(head.corners * 6)?.chunks_exact(6).map(place).collect();
        let seen = take(head.corners)?.to_vec();
        let mut before = [0u32; 4];
        let quads = take(head.squares * 16)?
            .chunks_exact(16)
            .map(|row| {
                before = std::array::from_fn(|k| before[k].wrapping_add(int(&row[4 * k..])));
                before
            })
            .collect();
        Ok(Self {
            position,
            quads,
            seen,
            side: head.side,
            jpeg: take(head.jpeg)?.to_vec(),
        })
    }

    /// Column and row in the picture for a corner of a square.
    pub fn texel(&self, quad: usize, corner: usize) -> [f32; 2] {
        texture_place(quad, corner, self.side).map(|v| v * self.side as f32)
    }

    /// One file with surface and picture, opens in Blender and most other 3D programs.
    pub fn glb(&self) -> Vec<u8> {
        let normals = normals(&self.position, &self.quads);
        let jpeg = &self.jpeg[..];
        let count = self.quads.len() * 4;
        let (mut place, mut normal, mut uv, mut index) = (vec![], vec![], vec![], vec![]);
        let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
        for (q, quad) in self.quads.iter().enumerate() {
            for (k, &i) in quad.iter().enumerate() {
                let p = self.position[i as usize];
                for a in 0..3 {
                    low[a] = low[a].min(p[a]);
                    high[a] = high[a].max(p[a]);
                    place.extend(p[a].to_le_bytes());
                    normal.extend(normals[i as usize][a].to_le_bytes());
                }
                texture_place(q, k, self.side)
                    .iter()
                    .for_each(|v| uv.extend(v.to_le_bytes()));
            }
            for k in [0u32, 1, 2, 0, 2, 3] {
                index.extend((q as u32 * 4 + k).to_le_bytes());
            }
        }
        let mut body = vec![];
        let mut views = vec![];
        for (data, target) in [
            (&place[..], Some(34962)),
            (&normal, Some(34962)),
            (&uv, Some(34962)),
            (&index, Some(34963)),
            (jpeg, None),
        ] {
            let mut view = serde_json::json!({"buffer": 0, "byteOffset": body.len(), "byteLength": data.len()});
            if let Some(target) = target {
                view["target"] = target.into();
            }
            views.push(view);
            body.extend_from_slice(data);
            body.resize(body.len().next_multiple_of(4), 0);
        }
        let head = serde_json::json!({
            "asset": {"version": "2.0", "generator": "Room Companion"},
            "extensionsUsed": ["KHR_materials_unlit"],
            "scene": 0, "scenes": [{"nodes": [0]}], "nodes": [{"mesh": 0}],
            "meshes": [{"primitives": [{"attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2}, "indices": 3, "material": 0}]}],
            "materials": [{
                "pbrMetallicRoughness": {"baseColorTexture": {"index": 0}, "metallicFactor": 0.0, "roughnessFactor": 1.0},
                "extensions": {"KHR_materials_unlit": {}}
            }],
            "textures": [{"source": 0, "sampler": 0}],
            "samplers": [{"magFilter": 9729, "minFilter": 9729, "wrapS": 33071, "wrapT": 33071}],
            "images": [{"bufferView": 4, "mimeType": "image/jpeg"}],
            "accessors": [
                {"bufferView": 0, "componentType": 5126, "count": count, "type": "VEC3", "min": low, "max": high},
                {"bufferView": 1, "componentType": 5126, "count": count, "type": "VEC3"},
                {"bufferView": 2, "componentType": 5126, "count": count, "type": "VEC2"},
                {"bufferView": 3, "componentType": 5125, "count": self.quads.len() * 6, "type": "SCALAR"}
            ],
            "bufferViews": views,
            "buffers": [{"byteLength": body.len()}]
        });
        let mut head = head.to_string().into_bytes();
        head.resize(head.len().next_multiple_of(4), b' ');
        let mut out = vec![];
        out.extend(b"glTF");
        for v in [2, 28 + head.len() + body.len(), head.len()] {
            out.extend((v as u32).to_le_bytes());
        }
        out.extend(b"JSON");
        out.extend(head);
        out.extend((body.len() as u32).to_le_bytes());
        out.extend(b"BIN\0");
        out.extend(body);
        out
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::scan::tests::ply_of;

    const W: usize = 160;
    const H: usize = 90;

    /// A wall two meters in front of three cameras, orange in every photo. The only splat is far away from it.
    pub(crate) fn write_wall(dir: &Path) {
        let capture = dir.join("capture");
        fs::create_dir_all(capture.join("images")).unwrap();
        let (mut frames, mut depths) = (vec![], vec![]);
        for x in [-0.3f32, 0.0, 0.3] {
            let file = format!("images/frame_{}.jpg", frames.len());
            image::RgbImage::from_pixel(W as u32, H as u32, image::Rgb([220, 120, 40]))
                .save(capture.join(&file))
                .unwrap();
            frames.push(serde_json::json!({
                "file_path": file, "w": W, "h": H, "fl_x": 120.0, "fl_y": 120.0, "cx": 80.0, "cy": 45.0,
                "transform_matrix": [[1, 0, 0, x], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]
            }));
            // Smoothed depth is 20 cm wrong, the raw one right. That one counts more.
            for _ in 0..10 {
                depths.extend((W as u32).to_be_bytes());
                depths.extend((H as u32).to_be_bytes());
                let numbers = [
                    120.0, 120.0, 80.0, 45.0, x, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0,
                    1.0,
                ];
                depths.extend(numbers.iter().flat_map(|v: &f32| v.to_be_bytes()));
                depths.extend([2200u16.to_be_bytes(); W * H].concat());
                depths.push(1);
                depths.extend([2000u16.to_be_bytes(); W * H].concat());
                depths.extend([255u8; W * H]);
            }
        }
        let scene = serde_json::json!({"frames": frames}).to_string();
        fs::write(capture.join("transforms.json"), scene).unwrap();
        let file = File::create(capture.join(DEPTH_IMAGES)).unwrap();
        let mut gzip = GzEncoder::new(file, Compression::fast());
        gzip.write_all(&depths).unwrap();
        gzip.finish().unwrap();
        let mut ply = b"ply\nformat binary_little_endian 1.0\nelement vertex 600\nproperty float x\nproperty float y\n\
            property float z\nproperty uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n"
            .to_vec();
        for i in 0..600 {
            let place = [
                (i % 30) as f32 * 0.05 - 0.75,
                (i / 30) as f32 * 0.05 - 0.5,
                -2.0,
            ];
            ply.extend(place.iter().flat_map(|v| v.to_le_bytes()));
            ply.extend([220, 120, 40]);
        }
        fs::write(capture.join("points3d.ply"), ply).unwrap();
        fs::write(dir.join("room.ply"), ply_of(&[[0.0, 5.0, 0.0]])).unwrap();
    }

    #[test]
    fn splats_replace_missing_depth() {
        let dir = folder("splats");
        write_wall(&dir);
        fs::remove_file(dir.join("capture").join(DEPTH_IMAGES)).unwrap();
        let error = Surface::build(&dir).err().unwrap();
        assert!(error.contains("nothing"), "{error}");
        // Balls of 5 cm close to each other, their middle is what counts.
        let wall: Vec<Vec3> = (0..80 * 50)
            .map(|i| {
                [
                    (i % 80) as f32 * 0.04 - 1.6,
                    (i / 80) as f32 * 0.04 - 1.0,
                    -2.0,
                ]
            })
            .collect();
        fs::write(dir.join("room.ply"), ply_of(&wall)).unwrap();
        let made = Surface::build(&dir).unwrap();
        fs::remove_dir_all(&dir).unwrap();
        assert!(made.quads.len() > 1000, "{} squares", made.quads.len());
        assert!(made.position.iter().all(|p| (p[2] + 2.0).abs() < 0.03));
    }

    fn folder(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("room-mesh-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn a_wall_becomes_a_flat_surface_in_the_color_of_the_photos() {
        let dir = folder("wall");
        write_wall(&dir);
        let made = Surface::build(&dir).unwrap();
        fs::remove_dir_all(&dir).unwrap();

        assert!(made.quads.len() > 1000, "{} squares", made.quads.len());
        for p in &made.position {
            assert!((p[2] + 2.0).abs() < 0.015, "{p:?}");
        }
        // Facing the cameras.
        let normals = normals(&made.position, &made.quads);
        assert!(normals.iter().all(|n| n[2] > 0.95));
        assert_eq!(made.seen.len(), made.position.len());
        assert!(made.seen.iter().any(|s| *s >= 2));
        let photo = image::load_from_memory(&made.jpeg).unwrap().into_rgb8();
        assert_eq!(photo.width() as usize, made.side);
        let [x, y] = made.texel(made.quads.len() / 2, 2).map(|v| v as u32);
        for (got, wanted) in photo.get_pixel(x, y).0.iter().zip([220u8, 120, 40]) {
            assert!(got.abs_diff(wanted) < 12, "{got} {wanted}");
        }

        let packed = made.pack().unwrap();
        let again = Surface::unpack(&packed).unwrap();
        assert_eq!(again.quads, made.quads);
        assert_eq!(
            (again.side, &again.jpeg, &again.seen),
            (made.side, &made.jpeg, &made.seen)
        );
        for (a, b) in again.position.iter().zip(&made.position) {
            assert!(length(sub(*a, *b)) < 1e-3);
        }
        assert!(Surface::unpack(&packed[..packed.len() / 2]).is_err());

        let glb = made.glb();
        let int = |at: usize| u32::from_le_bytes(glb[at..at + 4].try_into().unwrap()) as usize;
        assert_eq!((&glb[..4], int(4), int(8)), (&b"glTF"[..], 2, glb.len()));
        let head: serde_json::Value = serde_json::from_slice(&glb[20..20 + int(12)]).unwrap();
        assert_eq!(head["accessors"][3]["count"], made.quads.len() * 6);
        let body = 28 + int(12);
        assert_eq!(glb.len() - body, int(body - 8));
        let last = &head["bufferViews"][4];
        let (from, size) = (
            last["byteOffset"].as_u64().unwrap(),
            last["byteLength"].as_u64().unwrap(),
        );
        assert_eq!(
            &glb[body + from as usize..][..size as usize],
            &made.jpeg[..]
        );
    }

    #[test]
    fn half_a_depth_file_still_gives_its_complete_images() {
        let dir = folder("half");
        write_wall(&dir);
        let file = dir.join("capture").join(DEPTH_IMAGES);
        let all = read_depths(&file).unwrap();
        assert_eq!(all.len(), 30);
        // Raw depth counts more, and nothing is known at the border.
        assert_eq!((all[0].meters[W * 45 + 80], all[0].meters[0]), (2.0, 0.0));
        let raw = fs::read(&file).unwrap();
        fs::write(&file, &raw[..raw.len() / 2]).unwrap();
        let half = read_depths(&file).unwrap().len();
        assert!((1..30).contains(&half), "{half}");
        fs::write(&file, b"nonsense").unwrap();
        assert!(read_depths(&file).unwrap().is_empty());
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn distances_follow_the_triangulated_points() {
        let dir = folder("scale");
        write_wall(&dir);
        let mut depths = read_depths(&dir.join("capture").join(DEPTH_IMAGES)).unwrap();
        fs::remove_dir_all(&dir).unwrap();
        // The wall really is at 1.9 m.
        let exact: Vec<Vec3> = (0..200)
            .map(|i| {
                [
                    (i % 20) as f32 * 0.05 - 0.5,
                    (i / 20) as f32 * 0.05 - 0.25,
                    -1.9,
                ]
            })
            .collect();
        calibrate(&mut depths, &exact);
        let middle = depths[0].meters[W * 45 + 80];
        assert!((middle - 1.9).abs() < 0.01, "{middle}");
    }
}
