//! Removes large, opaque floating splats that no aligned camera photo sees.
//!
//! During long 3DGS runs, large splats can grow outside all photo frustums or behind walls where
//! the training loss never constrains them. Checking visibility against pinhole depth maps built
//! from the aligned cameras removes those clouds while leaving all photographed surfaces intact.

use scan_sfm::io_fmt::Camera;
use std::thread;

const SIGHT_W: usize = 64;
const SIGHT_H: usize = 36;
const MIN_DEPTH: f32 = 0.2;
const DEPTH_FACTOR: f32 = 1.1;
const DEPTH_MARGIN: f32 = 0.15;
/// Splats larger than 20 cm (1-sigma, Brush stores log-scale) and opaque (logit > 0 => alpha > 0.5)
/// are candidates when unseen by every photo.
const CLOUD_LOG_SCALE: f32 = -1.609_438; // 0.20_f32.ln()
const SOLID_OPACITY_LOGIT: f32 = 0.0;

#[derive(Debug, Clone)]
pub(crate) struct PrunePlan {
    pub keep: Vec<bool>,
    pub stride: usize,
    pub kept: usize,
    pub removed: usize,
}

struct Layout {
    count: usize,
    stride: usize,
    x: usize,
    y: usize,
    z: usize,
    scale: [usize; 3],
    opacity: usize,
}

impl Layout {
    fn parse(header: &str, body_len: usize) -> Result<Self, String> {
        let mut binary_le = false;
        let mut count: Option<usize> = None;
        let mut in_vertex = false;
        let mut other_element = false;
        let mut offset = 0usize;
        let mut x = None;
        let mut y = None;
        let mut z = None;
        let mut scale = [None; 3];
        let mut opacity = None;

        for line in header.lines() {
            let parts: Vec<&str> = line.split_whitespace().collect();
            match parts.as_slice() {
                ["format", "binary_little_endian", "1.0"] => binary_le = true,
                ["element", "vertex", n] => {
                    count = Some(n.parse().map_err(|_| format!("bad vertex count: {n}"))?);
                    in_vertex = true;
                }
                ["element", ..] => {
                    in_vertex = false;
                    other_element = true;
                }
                ["property", kind, name] if in_vertex => {
                    if *kind != "float" {
                        return Err(format!("unsupported vertex property type: {kind} {name}"));
                    }
                    match *name {
                        "x" => x = Some(offset),
                        "y" => y = Some(offset),
                        "z" => z = Some(offset),
                        "scale_0" => scale[0] = Some(offset),
                        "scale_1" => scale[1] = Some(offset),
                        "scale_2" => scale[2] = Some(offset),
                        "opacity" => opacity = Some(offset),
                        _ => {}
                    }
                    offset += 4;
                }
                ["property", ..] if in_vertex => {
                    return Err(format!("unsupported vertex property: {line}"));
                }
                _ => {}
            }
        }

        if !binary_le {
            return Err("PLY is not binary_little_endian 1.0".into());
        }
        if other_element {
            return Err("PLY contains extra elements".into());
        }
        let count = count.ok_or("missing vertex element")?;
        if offset == 0 {
            return Err("vertex has no properties".into());
        }
        let expected_bytes = count
            .checked_mul(offset)
            .ok_or("vertex byte size overflow")?;
        if body_len != expected_bytes {
            return Err(format!(
                "PLY body length {body_len} does not match {count} * {offset}"
            ));
        }
        Ok(Self {
            count,
            stride: offset,
            x: x.ok_or("missing x property")?,
            y: y.ok_or("missing y property")?,
            z: z.ok_or("missing z property")?,
            scale: [
                scale[0].ok_or("missing scale_0 property")?,
                scale[1].ok_or("missing scale_1 property")?,
                scale[2].ok_or("missing scale_2 property")?,
            ],
            opacity: opacity.ok_or("missing opacity property")?,
        })
    }
}

#[inline]
fn read_f32(row: &[u8], offset: usize) -> f32 {
    f32::from_le_bytes(row[offset..offset + 4].try_into().unwrap())
}

/// Pinhole depth map for one aligned camera. Intentionally ignores `k1`/`k2` radial distortion,
/// because the polynomial folds back onto the image at wide angles (~58°-67°) and would wrongly
/// project far off-axis clouds into the frame.
struct Sight {
    rx: [f32; 3],
    ry: [f32; 3],
    rz: [f32; 3],
    t: [f32; 3],
    fx: f32,
    fy: f32,
    cx: f32,
    cy: f32,
    w: f32,
    h: f32,
    nearest: Vec<f32>,
}

impl Sight {
    fn new(cam: &Camera, solid: &[[f32; 3]]) -> Self {
        // glam::DMat3 is column-major: (r * v).x = r.x_axis.x * v.x + r.y_axis.x * v.y + r.z_axis.x * v.z.
        let r = cam.r;
        let mut sight = Self {
            rx: [r.x_axis.x as f32, r.y_axis.x as f32, r.z_axis.x as f32],
            ry: [r.x_axis.y as f32, r.y_axis.y as f32, r.z_axis.y as f32],
            rz: [r.x_axis.z as f32, r.y_axis.z as f32, r.z_axis.z as f32],
            t: [cam.t.x as f32, cam.t.y as f32, cam.t.z as f32],
            fx: cam.fx as f32,
            fy: cam.fy as f32,
            cx: cam.cx as f32,
            cy: cam.cy as f32,
            w: cam.w as f32,
            h: cam.h as f32,
            nearest: vec![f32::MAX; SIGHT_W * SIGHT_H],
        };
        for &p in solid {
            if let Some((cell, depth)) = sight.project(p) {
                sight.nearest[cell] = sight.nearest[cell].min(depth);
            }
        }
        sight
    }

    #[inline]
    fn project(&self, p: [f32; 3]) -> Option<(usize, f32)> {
        let pz = self.rz[0] * p[0] + self.rz[1] * p[1] + self.rz[2] * p[2] + self.t[2];
        if pz < MIN_DEPTH {
            return None;
        }
        let px = self.rx[0] * p[0] + self.rx[1] * p[1] + self.rx[2] * p[2] + self.t[0];
        let py = self.ry[0] * p[0] + self.ry[1] * p[1] + self.ry[2] * p[2] + self.t[1];
        let u = self.fx * (px / pz) + self.cx;
        let v = self.fy * (py / pz) + self.cy;
        if !(0.0..self.w).contains(&u) || !(0.0..self.h).contains(&v) {
            return None;
        }
        let col = (((u / self.w) * SIGHT_W as f32) as usize).min(SIGHT_W - 1);
        let row = (((v / self.h) * SIGHT_H as f32) as usize).min(SIGHT_H - 1);
        Some((row * SIGHT_W + col, pz))
    }

    #[inline]
    fn sees(&self, p: [f32; 3]) -> bool {
        self.project(p)
            .is_some_and(|(cell, depth)| depth <= self.nearest[cell] * DEPTH_FACTOR + DEPTH_MARGIN)
    }
}

fn in_parallel<T: Sync, R: Send>(items: &[T], work: impl Fn(&T) -> R + Sync) -> Vec<R> {
    if items.is_empty() {
        return Vec::new();
    }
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

/// Computes which vertices in a Brush binary little-endian PLY to keep.
pub(crate) fn keep_mask(
    header: &str,
    body: &[u8],
    cameras: &[Camera],
) -> Result<PrunePlan, String> {
    let layout = Layout::parse(header, body.len())?;
    let mut keep = vec![true; layout.count];
    if layout.count == 0 || cameras.is_empty() {
        return Ok(PrunePlan {
            keep,
            stride: layout.stride,
            kept: layout.count,
            removed: 0,
        });
    }

    let mut solid = Vec::new();
    let mut candidates: Vec<(usize, [f32; 3])> = Vec::new();
    for (idx, row) in body.chunks_exact(layout.stride).enumerate() {
        let opacity = read_f32(row, layout.opacity);
        if opacity <= SOLID_OPACITY_LOGIT {
            continue;
        }
        let pos = [
            read_f32(row, layout.x),
            read_f32(row, layout.y),
            read_f32(row, layout.z),
        ];
        solid.push(pos);
        let max_log_scale = read_f32(row, layout.scale[0])
            .max(read_f32(row, layout.scale[1]))
            .max(read_f32(row, layout.scale[2]));
        if max_log_scale > CLOUD_LOG_SCALE {
            candidates.push((idx, pos));
        }
    }

    if candidates.is_empty() {
        return Ok(PrunePlan {
            keep,
            stride: layout.stride,
            kept: layout.count,
            removed: 0,
        });
    }

    let sights = in_parallel(cameras, |cam| Sight::new(cam, &solid));
    let seen = in_parallel(&candidates, |&(_, pos)| sights.iter().any(|s| s.sees(pos)));

    let mut removed = 0usize;
    for ((idx, _), is_seen) in candidates.into_iter().zip(seen) {
        if !is_seen {
            keep[idx] = false;
            removed += 1;
        }
    }

    Ok(PrunePlan {
        keep,
        stride: layout.stride,
        kept: layout.count - removed,
        removed,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    struct TestSplat {
        pos: [f32; 3],
        scale: [f32; 3],
        opacity: f32,
        tag: f32,
    }

    fn camera_looking_plus_z(k1: f64, k2: f64) -> Camera {
        Camera {
            file_path: "images/frame_0000.jpg".into(),
            w: 1920,
            h: 1080,
            fx: 1406.0,
            fy: 1405.0,
            cx: 960.0,
            cy: 540.0,
            k1,
            k2,
            r: Default::default(),
            t: Default::default(),
        }
    }

    fn make_ply(splats: &[TestSplat], with_sh3: bool) -> (String, Vec<u8>) {
        let mut header = format!(
            "ply\nformat binary_little_endian 1.0\ncomment Vertical axis: 0 0 1\nelement vertex {}\n\
             property float x\nproperty float y\nproperty float z\n\
             property float f_dc_0\nproperty float f_dc_1\nproperty float f_dc_2\n",
            splats.len()
        );
        if with_sh3 {
            for i in 0..45 {
                header.push_str(&format!("property float f_rest_{i}\n"));
            }
        }
        header.push_str(
            "property float opacity\n\
             property float scale_0\nproperty float scale_1\nproperty float scale_2\n\
             property float rot_0\nproperty float rot_1\nproperty float rot_2\nproperty float rot_3\n",
        );

        let mut body = Vec::new();
        for s in splats {
            let mut push = |v: f32| body.extend_from_slice(&v.to_le_bytes());
            push(s.pos[0]);
            push(s.pos[1]);
            push(s.pos[2]);
            push(s.tag);
            push(0.1);
            push(0.2);
            if with_sh3 {
                for i in 0..45 {
                    push(s.tag + i as f32 * 0.01);
                }
            }
            push(s.opacity);
            push(s.scale[0]);
            push(s.scale[1]);
            push(s.scale[2]);
            push(1.0);
            push(0.0);
            push(0.0);
            push(0.0);
        }
        (header, body)
    }

    #[test]
    fn removes_large_dense_behind_wall_but_keeps_wall_and_small_or_faint() {
        let cam = camera_looking_plus_z(0.0, 0.0);
        let big = 0.35_f32.ln();
        let small = 0.05_f32.ln();
        let splats = vec![
            // 0: visible wall splat (large & dense, seen) -> keep
            TestSplat {
                pos: [0.0, 0.0, 2.0],
                scale: [big, small, small],
                opacity: 2.0,
                tag: 1.0,
            },
            // 1: large & dense behind the wall -> remove
            TestSplat {
                pos: [0.0, 0.0, 4.0],
                scale: [big, big, big],
                opacity: 2.0,
                tag: 2.0,
            },
            // 2: large & dense outside frustum -> remove
            TestSplat {
                pos: [5.0, 0.0, 2.0],
                scale: [big, small, small],
                opacity: 1.0,
                tag: 3.0,
            },
            // 3: small unseen behind wall -> keep
            TestSplat {
                pos: [0.0, 0.0, 4.0],
                scale: [small, small, small],
                opacity: 2.0,
                tag: 4.0,
            },
            // 4: large semi-transparent unseen -> keep
            TestSplat {
                pos: [5.0, 0.0, 2.0],
                scale: [big, big, big],
                opacity: -0.2,
                tag: 5.0,
            },
        ];
        let (header, body) = make_ply(&splats, true);
        let plan = keep_mask(&header, &body, &[cam]).unwrap();
        assert_eq!(plan.keep, vec![true, false, false, true, true]);
        assert_eq!(plan.kept, 3);
        assert_eq!(plan.removed, 2);
    }

    #[test]
    fn wide_angle_point_with_real_distortion_stays_unseen() {
        // With k1=+0.0255, k2=-0.0368, OpenCV radial distortion folds back around ~58-67 deg.
        // Pinhole projection without k1/k2 must treat a 65 deg off-axis cloud as unseen.
        let cam = camera_looking_plus_z(0.0255, -0.0368);
        let angle = 65.0_f32.to_radians();
        let big = 0.30_f32.ln();
        let splats = vec![TestSplat {
            pos: [0.0, 2.0 * angle.tan(), 2.0],
            scale: [big, big, big],
            opacity: 2.0,
            tag: 9.0,
        }];
        let (header, body) = make_ply(&splats, true);
        let plan = keep_mask(&header, &body, &[cam]).unwrap();
        assert_eq!(plan.keep, vec![false]);
        assert_eq!(plan.removed, 1);
    }

    #[test]
    fn preview_sh0_ply_without_f_rest_works() {
        let cam = camera_looking_plus_z(0.0, 0.0);
        let big = 0.30_f32.ln();
        let splats = vec![
            TestSplat {
                pos: [0.0, 0.0, 2.0],
                scale: [big, big, big],
                opacity: 1.5,
                tag: 11.0,
            },
            TestSplat {
                pos: [0.0, 0.0, -2.0],
                scale: [big, big, big],
                opacity: 1.5,
                tag: 22.0,
            },
        ];
        let (header, body) = make_ply(&splats, false);
        let plan = keep_mask(&header, &body, &[cam]).unwrap();
        assert_eq!(plan.keep, vec![true, false]);
        assert_eq!(plan.stride, 14 * 4);
    }

    #[test]
    fn unexpected_ply_layout_returns_error() {
        let cam = camera_looking_plus_z(0.0, 0.0);
        let bad_header =
            "ply\nformat binary_little_endian 1.0\nelement vertex 1\nproperty uchar red\n";
        assert!(keep_mask(bad_header, &[0u8; 1], std::slice::from_ref(&cam)).is_err());

        let (header, mut body) = make_ply(
            &[TestSplat {
                pos: [0.0, 0.0, 2.0],
                scale: [0.0, 0.0, 0.0],
                opacity: 1.0,
                tag: 1.0,
            }],
            false,
        );
        body.pop();
        assert!(keep_mask(&header, &body, &[cam]).is_err());
    }
}
