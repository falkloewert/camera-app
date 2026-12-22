//! Pose refinement and exposure compensation on small proxies.
//!
//! Classic panorama registration, seeded by the motion sensor:
//! 1. coarse correlation finds the offset of each overlapping pair,
//! 2. corner patches are matched around it, RANSAC keeps those that agree on one rotation,
//! 3. one bundle adjustment solves all rotations and the shared focal length together. A closed
//!    ring distributes its drift that way (PM-16).
//!
//! Gravity (pitch, roll) and the sensor's step from photo to photo stay in as weak priors. They
//! carry photos without texture, such as a white wall.

use crate::blend::by_elevation;
use crate::frame::{downsample_luma, FrameDescriptor, ProxyFrame};
use crate::math::{sample_luma_bilinear, wrap_pi, CameraModel, CameraPose, Mat3, Vec3};
use crate::parallel::map_parallel;
use crate::{CancelGuard, PanoramaMode, StitchError};

#[derive(Debug, Clone)]
pub struct AlignmentConfig {
    pub enable_alignment: bool,
    pub enable_gain_compensation: bool,
    pub enable_360_loop_closure: bool,
    /// Search radius (degrees) for photos taken right after each other.
    pub search_range_deg: f64,
    /// Search radius (degrees) for all other pairs, sensor drift adds up between them.
    pub loop_search_range_deg: f64,
    /// Search radius (degrees) along a vertical sweep. The arm lifts the phone while it tilts, indoors
    /// that moves the picture as if it had turned ten degrees further.
    pub tilt_search_range_deg: f64,
    /// Correlation needed to trust the coarse offset.
    pub min_zncc: f64,
}

impl Default for AlignmentConfig {
    fn default() -> Self {
        Self {
            enable_alignment: true,
            enable_gain_compensation: true,
            enable_360_loop_closure: true,
            search_range_deg: 6.0,
            loop_search_range_deg: 14.0,
            tilt_search_range_deg: 18.0,
            min_zncc: 0.45,
        }
    }
}

#[derive(Debug, Clone)]
pub struct AlignmentResult {
    pub poses: Vec<CameraPose>,
    /// Refined horizontal field of view per frame.
    pub hfovs_deg: Vec<f64>,
    pub gains: Vec<f32>,
    pub pairs_matched: usize,
    pub loop_closure_applied: bool,
    pub max_correction_deg: f64,
}

/// Matching directions in both camera frames (`x/z`, `y/z` for the initial focal length).
#[derive(Debug, Clone, Copy)]
struct Match {
    a: [f64; 2],
    b: [f64; 2],
}

struct Pair {
    i: usize,
    j: usize,
    matches: Vec<Match>,
    closes_loop: bool,
}

pub(crate) fn align_and_compensate(
    descriptors: &[FrameDescriptor],
    proxies: &[ProxyFrame],
    mode: PanoramaMode,
    config: &AlignmentConfig,
    cancel: CancelGuard<'_>,
) -> Result<AlignmentResult, StitchError> {
    let n = descriptors.len();
    let small: Vec<ProxyFrame> = proxies.iter().map(|p| downsample_luma(p, 256)).collect();
    let mut result = AlignmentResult {
        poses: descriptors.iter().map(|d| d.pose).collect(),
        hfovs_deg: descriptors.iter().map(|d| d.hfov_deg).collect(),
        gains: vec![1.0; n],
        pairs_matched: 0,
        loop_closure_applied: false,
        max_correction_deg: 0.0,
    };

    if n >= 2 && config.enable_alignment {
        let candidates = overlapping_pairs(descriptors, mode, config);
        let corners = map_parallel(proxies.len(), |i| Ok(detect_corners(&proxies[i])))?;
        let find = |k: usize, search: Search| {
            cancel.check()?;
            let (i, j, _) = candidates[k];
            Ok(match_pair(
                [&descriptors[i], &descriptors[j]],
                [&small[i], &small[j]],
                [&proxies[i], &proxies[j]],
                &corners[i],
                search,
                config.min_zncc,
            ))
        };
        let vertical = mode == PanoramaMode::Vertical;
        let mut found = map_parallel(candidates.len(), |k| {
            let (i, j, _) = candidates[k];
            let search = if vertical {
                Search {
                    side: config.search_range_deg,
                    // Always further in the direction of the sweep. Backwards only the sensor's error counts.
                    up: (-config.search_range_deg * 0.5, config.tilt_search_range_deg),
                }
            } else if j == i + 1 {
                Search::around(config.search_range_deg)
            } else {
                Search::around(config.loop_search_range_deg)
            };
            find(k, search)
        })?;
        if vertical {
            // A ceiling or floor alone may fit in many places. The same arm moved the phone all along,
            // so the pairs with clear details tell roughly where to look.
            let step = |k: usize| {
                let (i, j, _) = candidates[k];
                descriptors[j].pose.pitch_deg - descriptors[i].pose.pitch_deg
            };
            let mut extra: Vec<f64> = (0..found.len())
                .filter_map(|k| Some(found[k].as_ref()?.tilt? / step(k).max(5.0)))
                .collect();
            extra.sort_by(|a, b| a.total_cmp(b));
            if extra.len() >= 2 {
                let extra = extra[extra.len() / 2];
                let again = map_parallel(found.len(), |k| {
                    if found[k].as_ref().is_some_and(|f| f.tilt.is_some()) {
                        return Ok(None);
                    }
                    let (middle, radius) = (extra * step(k), config.search_range_deg);
                    let search = Search {
                        side: radius,
                        up: (middle - radius, middle + radius),
                    };
                    find(k, search).map(Some)
                })?;
                for (old, new) in found.iter_mut().zip(again) {
                    if let Some(new) = new {
                        *old = new;
                    }
                }
            }
        }
        let pairs: Vec<Pair> = found
            .into_iter()
            .zip(&candidates)
            .filter_map(|(found, &(i, j, closes_loop))| {
                Some(Pair {
                    i,
                    j,
                    matches: found?.matches,
                    closes_loop,
                })
            })
            .collect();

        result.pairs_matched = pairs.len();
        result.loop_closure_applied = pairs.iter().any(|p| p.closes_loop);
        if !pairs.is_empty() {
            let initial: Vec<Mat3> = descriptors
                .iter()
                .map(|d| d.pose.camera_to_world())
                .collect();
            let priors = Priors::new(descriptors, mode);
            let (rotations, zoom) = bundle_adjust(&initial, &pairs, &priors, cancel)?;
            for (i, rot) in rotations.iter().enumerate() {
                result.poses[i] = CameraPose::from_matrix(*rot);
                let half = (descriptors[i].hfov_deg.to_radians() * 0.5).tan() / zoom;
                result.hfovs_deg[i] = (2.0 * half.atan()).to_degrees();
                let moved = rotation_vector(rot.mul_mat(initial[i].transpose())).norm();
                result.max_correction_deg = result.max_correction_deg.max(moved.to_degrees());
            }
        }
    }

    cancel.check()?;
    if n >= 2 && config.enable_gain_compensation {
        let cams: Vec<CameraModel> = small
            .iter()
            .zip(&result.poses)
            .zip(&result.hfovs_deg)
            .map(|((p, &pose), &hfov)| CameraModel::new(p.width, p.height, hfov, pose))
            .collect();
        result.gains = compute_exposure_gains(&small, &cams, cancel)?;
    }
    Ok(result)
}

fn overlapping_pairs(
    descriptors: &[FrameDescriptor],
    mode: PanoramaMode,
    config: &AlignmentConfig,
) -> Vec<(usize, usize, bool)> {
    // Continuous yaw along the capture. Two photos that overlap but lie a turn apart close the ring.
    let mut turned = vec![0.0f64; descriptors.len()];
    for i in 1..descriptors.len() {
        let step = descriptors[i].pose.yaw_deg - descriptors[i - 1].pose.yaw_deg;
        turned[i] = turned[i - 1] + wrap_pi(step.to_radians()).to_degrees();
    }
    let reach: Vec<f64> = descriptors
        .iter()
        .map(|d| {
            let cam = CameraModel::new(d.width, d.height, d.hfov_deg, d.pose);
            // Mean of short and long side: corners alone give no useful overlap.
            (cam.hfov_rad + cam.vfov_rad) * 0.25
        })
        .collect();
    let slack = config.loop_search_range_deg.to_radians() * 0.5;
    let mut pairs = Vec::new();
    if mode == PanoramaMode::Vertical {
        // Neighbors only. The next but one may not overlap at all although the sensor says so.
        let order = by_elevation(descriptors);
        return order.windows(2).map(|w| (w[0], w[1], false)).collect();
    }
    for i in 0..descriptors.len() {
        for j in i + 1..descriptors.len() {
            let cos = descriptors[i]
                .pose
                .forward()
                .dot(descriptors[j].pose.forward());
            if cos.clamp(-1.0, 1.0).acos() > (reach[i] + reach[j]) * 0.95 + slack {
                continue;
            }
            let closes = mode != PanoramaMode::Vertical && (turned[i] - turned[j]).abs() > 180.0;
            if closes && !config.enable_360_loop_closure {
                continue;
            }
            pairs.push((i, j, closes));
        }
    }
    pairs
}

/// Degrees to look for photo `b` around the place the sensor names.
#[derive(Clone, Copy)]
struct Search {
    side: f64,
    up: (f64, f64),
}

impl Search {
    fn around(radius: f64) -> Self {
        Self {
            side: radius,
            up: (-radius, radius),
        }
    }

    fn widest(self) -> f64 {
        self.side.max(-self.up.0).max(self.up.1)
    }
}

struct Found {
    matches: Vec<Match>,
    /// Degrees `b` looks higher than the sensor says, if details in both photos agree on it.
    tilt: Option<f64>,
}

/// Best offset of camera `b` around its own right and up axes. Unlike yaw and pitch this also
/// works at the poles.
fn coarse_offset(
    a: (&ProxyFrame, &CameraModel),
    b: (&ProxyFrame, &CameraModel),
    search: Search,
    min_zncc: f64,
) -> Option<Mat3> {
    const GRID: u32 = 20;
    const FINE: f64 = 0.25;
    let reach = search.widest().to_radians();
    let margin = 1.3f64.max(1.0 + reach * b.1.focal_px / b.1.cy); // rays just outside of b may enter it under a candidate offset
    let mut rays: Vec<(Vec3, f64)> = Vec::new();
    for gy in 1..GRID {
        for gx in 1..GRID {
            let px = f64::from(gx) / f64::from(GRID) * f64::from(a.0.width - 1);
            let py = f64::from(gy) / f64::from(GRID) * f64::from(a.0.height - 1);
            let local = b.1.rot_c2w.mul_transpose_vec(a.1.pixel_to_world(px, py));
            if local.z > 1e-4
                && (local.x / local.z * b.1.focal_px).abs() < b.1.cx * margin
                && (local.y / local.z * b.1.focal_px).abs() < b.1.cy * margin
            {
                let luma = sample_luma_bilinear(&a.0.luma, a.0.width, a.0.height, px, py);
                rays.push((local, f64::from(luma)));
            }
        }
    }
    if rays.len() < 24 {
        return None;
    }

    let mut level = *b.1;
    level.rot_c2w = Mat3::identity();
    let score = |right: f64, up: f64| -> f64 {
        let turn = Mat3::rot_yaw(right.to_radians()).mul_mat(Mat3::rot_pitch(up.to_radians()));
        let (mut n, mut sa, mut sb, mut saa, mut sbb, mut sab) = (0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        for &(ray, va) in &rays {
            if let Some((qx, qy, _)) = level.world_to_pixel(turn.mul_transpose_vec(ray)) {
                let vb = f64::from(sample_luma_bilinear(
                    &b.0.luma, b.0.width, b.0.height, qx, qy,
                ));
                n += 1.0;
                sa += va;
                sb += vb;
                saa += va * va;
                sbb += vb * vb;
                sab += va * vb;
            }
        }
        let (var_a, var_b) = (saa - sa * sa / n, sbb - sb * sb / n);
        if n < 20.0 || var_a < 12.0 * n || var_b < 12.0 * n {
            return -1.0;
        }
        (sab - sa * sb / n) / (var_a * var_b).sqrt()
    };

    let mut best = (-1.0, 0.0, (search.up.0 + search.up.1) * 0.5);
    let near = Search::around(1.0);
    for (range, step) in [(search, 1.0), (near, FINE)] {
        let (_, right, up) = best;
        let steps = |radius: f64| (radius / step).round() as i32;
        // The first pass covers the range itself, the second one the surroundings of its best place.
        let up = if step == FINE { up } else { 0.0 };
        for iy in steps(range.up.0)..=steps(range.up.1) {
            for ix in -steps(range.side)..=steps(range.side) {
                let candidate = (right + f64::from(ix) * step, up + f64::from(iy) * step);
                let s = score(candidate.0, candidate.1);
                if s > best.0 {
                    best = (s, candidate.0, candidate.1);
                }
            }
        }
    }
    // The correlation peak is smooth, a parabola finds its top between the steps.
    let top = |low: f64, high: f64| {
        let bend = low - 2.0 * best.0 + high;
        if low > -1.0 && high > -1.0 && bend < -1e-9 {
            FINE * (0.5 * (low - high) / bend).clamp(-0.5, 0.5)
        } else {
            0.0
        }
    };
    let (_, right, up) = best;
    best.1 += top(score(right - FINE, up), score(right + FINE, up));
    best.2 += top(score(right, up - FINE), score(right, up + FINE));
    (best.0 >= min_zncc)
        .then(|| Mat3::rot_yaw(best.1.to_radians()).mul_mat(Mat3::rot_pitch(best.2.to_radians())))
}

/// Shi-Tomasi corners, the best one per grid cell so they spread over the whole photo.
fn detect_corners(p: &ProxyFrame) -> Vec<(f64, f64)> {
    const CELLS: usize = 18;
    const BORDER: usize = PATCH as usize + 2;
    let (w, h) = (p.width as usize, p.height as usize);
    if w < 4 * BORDER || h < 4 * BORDER {
        return Vec::new();
    }
    let at = |x: usize, y: usize| p.luma[y * w + x];
    let mut best = vec![(0.0f32, 0usize, 0usize); CELLS * CELLS];
    for y in BORDER..h - BORDER {
        for x in BORDER..w - BORDER {
            // Every second pixel in a checkerboard is plenty, the match refines the position anyway.
            if (x + y) % 2 == 1 {
                continue;
            }
            let (mut xx, mut yy, mut xy) = (0.0f32, 0.0f32, 0.0f32);
            for v in [y - 2, y, y + 2] {
                for u in [x - 2, x, x + 2] {
                    let gx = at(u + 1, v) - at(u - 1, v);
                    let gy = at(u, v + 1) - at(u, v - 1);
                    xx += gx * gx;
                    yy += gy * gy;
                    xy += gx * gy;
                }
            }
            let strength = 0.5 * (xx + yy - ((xx - yy) * (xx - yy) + 4.0 * xy * xy).sqrt());
            let cell = &mut best[y * CELLS / h * CELLS + x * CELLS / w];
            if strength > cell.0 {
                *cell = (strength, x, y);
            }
        }
    }
    best.iter()
        .filter(|c| c.0 > 12.0)
        .map(|c| (c.1 as f64, c.2 as f64))
        .collect()
}

/// Half patch size and search radius around the coarse prediction, in proxy pixels.
const PATCH: i32 = 6;
const REACH: i32 = 14;

fn match_pair(
    desc: [&FrameDescriptor; 2],
    small: [&ProxyFrame; 2],
    proxy: [&ProxyFrame; 2],
    corners: &[(f64, f64)],
    search: Search,
    min_zncc: f64,
) -> Option<Found> {
    let cam = |p: &ProxyFrame, d: &FrameDescriptor| {
        CameraModel::new(p.width, p.height, d.hfov_deg, d.pose)
    };
    let offset = coarse_offset(
        (small[0], &cam(small[0], desc[0])),
        (small[1], &cam(small[1], desc[1])),
        search,
        min_zncc,
    );
    let cam_a = cam(proxy[0], desc[0]);
    let mut cam_b = cam(proxy[1], desc[1]);
    let sensor = cam_b.rot_c2w.transpose().mul_mat(cam_a.rot_c2w);
    cam_b.rot_c2w = cam_b.rot_c2w.mul_mat(offset.unwrap_or(Mat3::identity()));

    let mut matches: Vec<Match> = corners
        .iter()
        .filter_map(|&c| match_corner(proxy[0], &cam_a, proxy[1], &cam_b, c))
        .collect();
    if let Some(rotation) = ransac_rotation(&mut matches) {
        // Repeating patterns may agree on a wrong turn. The sensor knows better than that.
        let turn = rotation_vector(rotation.mul_mat(sensor.transpose())).norm();
        if turn.to_degrees() < search.widest() * 1.5 + 2.0 {
            // Turning b up shows a's rays further down in it.
            let tilt = rotation_vector(rotation.mul_mat(sensor.transpose())).x;
            return Some(Found {
                matches,
                tilt: Some(tilt.to_degrees()),
            });
        }
    }
    offset
        .and_then(|_| matches_of_offset(&cam_a, &cam_b))
        .map(|matches| Found {
            matches,
            tilt: None,
        })
}

/// Soft scenes such as sky have too few corners. The coarse offset of the whole overlap still
/// holds, a handful of points carries it into the bundle adjustment.
fn matches_of_offset(cam_a: &CameraModel, cam_b: &CameraModel) -> Option<Vec<Match>> {
    const GRID: u32 = 8;
    let mut matches = Vec::new();
    for k in 0..GRID * GRID {
        let x = (f64::from(k % GRID) + 0.5) / f64::from(GRID) * 2.0 * cam_a.cx;
        let y = (f64::from(k / GRID) + 0.5) / f64::from(GRID) * 2.0 * cam_a.cy;
        if let Some((qx, qy, _)) = cam_b.world_to_pixel(cam_a.pixel_to_world(x, y)) {
            matches.push(Match {
                a: on_image_plane(cam_a, x, y),
                b: on_image_plane(cam_b, qx, qy),
            });
        }
    }
    (matches.len() >= 4).then_some(matches)
}

fn on_image_plane(cam: &CameraModel, x: f64, y: f64) -> [f64; 2] {
    [(x - cam.cx) / cam.focal_px, (cam.cy - y) / cam.focal_px]
}

fn match_corner(
    a: &ProxyFrame,
    cam_a: &CameraModel,
    b: &ProxyFrame,
    cam_b: &CameraModel,
    (px, py): (f64, f64),
) -> Option<Match> {
    let project = |x: f64, y: f64| cam_b.world_to_pixel(cam_a.pixel_to_world(x, y));
    let (qx, qy, _) = project(px, py)?;
    let (rx, ry, _) = project(px + 4.0, py)?;
    let (dx, dy, _) = project(px, py + 4.0)?;
    // Local shape of a's pixel grid in b, so rotated and stretched patches still correlate.
    let (ux, uy) = ((rx - qx) / 4.0, (ry - qy) / 4.0);
    let (vx, vy) = ((dx - qx) / 4.0, (dy - qy) / 4.0);

    let side = (2 * PATCH + 1) as usize;
    let mut patch = [0.0f32; ((2 * PATCH + 1) * (2 * PATCH + 1)) as usize];
    let mut mean = 0.0;
    for (k, value) in patch.iter_mut().enumerate() {
        let x = px as i32 - PATCH + (k % side) as i32;
        let y = py as i32 - PATCH + (k / side) as i32;
        *value = a.luma[(y as u32 * a.width + x as u32) as usize];
        mean += *value;
    }
    mean /= patch.len() as f32;
    let mut energy = 0.0;
    for value in &mut patch {
        *value -= mean;
        energy += *value * *value;
    }

    let span = REACH + PATCH;
    let window = (2 * span + 1) as usize;
    let mut area = vec![0.0f32; window * window];
    for (k, value) in area.iter_mut().enumerate() {
        let s = f64::from((k % window) as i32 - span);
        let t = f64::from((k / window) as i32 - span);
        let x = qx + s * ux + t * vx;
        let y = qy + s * uy + t * vy;
        if x < 0.0 || y < 0.0 || x > f64::from(b.width - 1) || y > f64::from(b.height - 1) {
            *value = f32::NAN; // poisons every candidate that needs it
        } else {
            *value = sample_luma_bilinear(&b.luma, b.width, b.height, x, y);
        }
    }

    let shifts = (2 * REACH + 1) as usize;
    let mut scores = vec![-1.0f32; shifts * shifts];
    let count = patch.len() as f32;
    for sy in 0..shifts {
        for sx in 0..shifts {
            let (mut sum, mut square, mut cross) = (0.0f32, 0.0f32, 0.0f32);
            for row in 0..side {
                let start = (sy + row) * window + sx;
                for (va, vb) in patch[row * side..][..side]
                    .iter()
                    .zip(&area[start..][..side])
                {
                    sum += vb;
                    square += vb * vb;
                    cross += va * vb;
                }
            }
            let var = square - sum * sum / count;
            if var > 4.0 * count {
                scores[sy * shifts + sx] = cross / (var * energy).sqrt();
            }
        }
    }
    let (k, &best) = scores
        .iter()
        .enumerate()
        .max_by(|l, r| l.1.total_cmp(r.1))?;
    let (sx, sy) = (k % shifts, k / shifts);
    if best < 0.8 || sx == 0 || sy == 0 || sx + 1 == shifts || sy + 1 == shifts {
        return None;
    }
    // A second, separate peak almost as good: repeating texture, no telling which one is right.
    let rival = scores.iter().enumerate().any(|(o, &s)| {
        let (ox, oy) = (o % shifts, o / shifts);
        s > best - 0.04
            && (ox.abs_diff(sx) > 3 || oy.abs_diff(sy) > 3)
            && (ox == 0 || scores[o - 1] <= s)
            && (oy == 0 || scores[o - shifts] <= s)
            && (ox + 1 == shifts || scores[o + 1] <= s)
            && (oy + 1 == shifts || scores[o + shifts] <= s)
    });
    if rival {
        return None;
    }
    let peak = |l: f32, r: f32| {
        let bend = l - 2.0 * best + r;
        if bend < -1e-6 {
            f64::from((0.5 * (l - r) / bend).clamp(-0.5, 0.5))
        } else {
            0.0
        }
    };
    let s = (sx as i32 - REACH) as f64 + peak(scores[k - 1], scores[k + 1]);
    let t = (sy as i32 - REACH) as f64 + peak(scores[k - shifts], scores[k + shifts]);
    let (x, y) = (qx + s * ux + t * vx, qy + s * uy + t * vy);
    Some(Match {
        a: on_image_plane(cam_a, px, py),
        b: on_image_plane(cam_b, x, y),
    })
}

fn ray(p: [f64; 2]) -> Vec3 {
    Vec3::new(p[0], p[1], 1.0).normalized()
}

/// Rotation `b <- a` most matches agree on. Drops all others.
fn ransac_rotation(matches: &mut Vec<Match>) -> Option<Mat3> {
    const TOLERANCE: f64 = 0.009; // half a degree, near objects never fit exactly
    if matches.len() < 8 {
        return None;
    }
    let rays: Vec<(Vec3, Vec3)> = matches.iter().map(|m| (ray(m.a), ray(m.b))).collect();
    let fits = |r: &Mat3, (a, b): &(Vec3, Vec3)| r.mul_vec(*a).minus(*b).norm() < TOLERANCE;
    let mut best = (0, Mat3::identity());
    let mut seed = 0x9e37_79b9u32; // fixed, equal input gives equal output
    let mut random = |n: usize| {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        seed as usize % n
    };
    for _ in 0..400 {
        let (one, two) = (rays[random(rays.len())], rays[random(rays.len())]);
        let Some(frame_a) = Mat3::frame(one.0, two.0) else {
            continue;
        };
        let Some(frame_b) = Mat3::frame(one.1, two.1) else {
            continue;
        };
        let rotation = frame_b.mul_mat(frame_a.transpose());
        let count = rays.iter().filter(|pair| fits(&rotation, pair)).count();
        if count > best.0 {
            best = (count, rotation);
        }
    }
    if best.0 < 8 || best.0 * 4 < rays.len() {
        return None;
    }
    let mut keep = rays.iter().map(|pair| fits(&best.1, pair));
    matches.retain(|_| keep.next().unwrap_or(false));
    Some(best.1)
}

/// How far to trust the sensor, as information matrices in world axes.
struct Priors {
    /// Absolute attitude.
    level: [[f64; 3]; 3],
    /// Turn from one photo to the next.
    step: [[f64; 3]; 3],
}

impl Priors {
    fn new(descriptors: &[FrameDescriptor], mode: PanoramaMode) -> Self {
        let mut level = [[0.0; 3]; 3];
        let mut step = [[0.0; 3]; 3];
        for (k, sigma) in [GRAVITY, HEADING, GRAVITY].into_iter().enumerate() {
            level[k][k] = 1.0 / sigma / sigma;
            step[k][k] = 1.0 / STEP / STEP;
        }
        if mode == PanoramaMode::Vertical {
            // Around the axis of the sweep the pictures decide, see `tilt_search_range_deg`.
            let mut axis = Vec3::new(0.0, 0.0, 0.0);
            for d in descriptors {
                let right = d.pose.right();
                axis = Vec3::new(axis.x + right.x, 0.0, axis.z + right.z);
            }
            let u = axis.normalized();
            let u = [u.x, u.y, u.z];
            for (m, sigma, loose) in [(&mut level, GRAVITY, TILT), (&mut step, STEP, TILT_STEP)] {
                let less = 1.0 / sigma / sigma - 1.0 / loose / loose;
                for (r, row) in m.iter_mut().enumerate() {
                    for (c, value) in row.iter_mut().enumerate() {
                        *value -= less * u[r] * u[c];
                    }
                }
            }
        }
        Self { level, step }
    }

    fn level(&self, first: bool) -> [[f64; 3]; 3] {
        let mut m = self.level;
        if first {
            m[1][1] = 1.0 / FIXED / FIXED;
        }
        m
    }
}

fn times(m: &[[f64; 3]; 3], v: Vec3) -> [f64; 3] {
    m.map(|row| row[0] * v.x + row[1] * v.y + row[2] * v.z)
}

fn cost_of(m: &[[f64; 3]; 3], v: Vec3) -> f64 {
    let w = times(m, v);
    v.x * w[0] + v.y * w[1] + v.z * w[2]
}

/// Levenberg-Marquardt over all rotations and one zoom factor. Returns `(rotations, zoom)`.
fn bundle_adjust(
    initial: &[Mat3],
    pairs: &[Pair],
    priors: &Priors,
    cancel: CancelGuard<'_>,
) -> Result<(Vec<Mat3>, f64), StitchError> {
    let n = initial.len();
    let size = 3 * n + 1;
    let mut rot = initial.to_vec();
    let mut zoom = 0.0f64; // logarithm
    let mut damping = 1e-3;
    let mut cost = total_cost(initial, &rot, zoom, pairs, priors);

    for _ in 0..40 {
        cancel.check()?;
        let mut h = vec![0.0f64; size * size];
        let mut g = vec![0.0f64; size];
        for pair in pairs {
            for m in &pair.matches {
                let Some(r0) = reprojection(&rot[pair.i], &rot[pair.j], zoom, m) else {
                    continue;
                };
                let weight = huber_weight(r0) / OBSERVATION / OBSERVATION;
                // Seven columns: rotation of i, rotation of j, zoom.
                let mut jac = [[0.0f64; 7]; 2];
                for (axis, column) in (0..7).enumerate() {
                    const EPS: f64 = 1e-6;
                    let mut step = [0.0; 3];
                    step[axis % 3] = EPS;
                    let turn = Mat3::exp(Vec3::new(step[0], step[1], step[2]));
                    let moved = match axis {
                        0..=2 => reprojection(&turn.mul_mat(rot[pair.i]), &rot[pair.j], zoom, m),
                        3..=5 => reprojection(&rot[pair.i], &turn.mul_mat(rot[pair.j]), zoom, m),
                        _ => reprojection(&rot[pair.i], &rot[pair.j], zoom + EPS, m),
                    };
                    if let Some(r1) = moved {
                        jac[0][column] = (r1[0] - r0[0]) / EPS;
                        jac[1][column] = (r1[1] - r0[1]) / EPS;
                    }
                }
                let index = |c: usize| match c {
                    0..=2 => 3 * pair.i + c,
                    3..=5 => 3 * pair.j + c - 3,
                    _ => size - 1,
                };
                for (row, r) in jac.iter().zip(r0) {
                    for c in 0..7 {
                        g[index(c)] += weight * row[c] * r;
                        for d in 0..7 {
                            h[index(c) * size + index(d)] += weight * row[c] * row[d];
                        }
                    }
                }
            }
        }
        // Priors, their Jacobians are close to identity.
        for i in 0..n {
            let e = rotation_vector(rot[i].mul_mat(initial[i].transpose()));
            let level = priors.level(i == 0);
            for (r, value) in times(&level, e).into_iter().enumerate() {
                g[3 * i + r] += value;
                for c in 0..3 {
                    h[(3 * i + r) * size + 3 * i + c] += level[r][c];
                }
            }
            if i > 0 {
                let e = step_error(initial, &rot, i);
                for (r, value) in times(&priors.step, e).into_iter().enumerate() {
                    let (a, b) = (3 * (i - 1), 3 * i);
                    g[b + r] += value;
                    g[a + r] -= value;
                    for (c, w) in priors.step[r].into_iter().enumerate() {
                        h[(a + r) * size + a + c] += w;
                        h[(b + r) * size + b + c] += w;
                        h[(a + r) * size + b + c] -= w;
                        h[(b + r) * size + a + c] -= w;
                    }
                }
            }
        }
        g[size - 1] += zoom / ZOOM / ZOOM;
        h[size * size - 1] += 1.0 / ZOOM / ZOOM;

        let mut improved = false;
        for _ in 0..6 {
            let mut damped = h.clone();
            for k in 0..size {
                damped[k * size + k] *= 1.0 + damping;
            }
            let Some(delta) = solve_cholesky(&mut damped, &g) else {
                damping *= 10.0;
                continue;
            };
            let trial: Vec<Mat3> = rot
                .iter()
                .enumerate()
                .map(|(i, r)| {
                    let k = 3 * i;
                    Mat3::exp(Vec3::new(-delta[k], -delta[k + 1], -delta[k + 2])).mul_mat(*r)
                })
                .collect();
            let trial_zoom = zoom - delta[size - 1];
            let trial_cost = total_cost(initial, &trial, trial_zoom, pairs, priors);
            if trial_cost < cost {
                improved = cost - trial_cost > cost * 1e-6;
                (rot, zoom, cost) = (trial, trial_zoom, trial_cost);
                damping = (damping * 0.2).max(1e-9);
                break;
            }
            damping *= 10.0;
        }
        if !improved {
            break;
        }
    }
    Ok((rot, zoom.exp()))
}

// Standard deviations in radians, zoom as a fraction.
const OBSERVATION: f64 = 0.0015;
const GRAVITY: f64 = 0.012;
const HEADING: f64 = 0.35;
const FIXED: f64 = 0.0001;
const STEP: f64 = 0.02;
const TILT: f64 = 1.0;
const TILT_STEP: f64 = 0.15;
const ZOOM: f64 = 0.03;
/// Matches further off than this count less and less.
const HUBER: f64 = 0.002;

fn huber_weight(r: [f64; 2]) -> f64 {
    let len = r[0].hypot(r[1]);
    if len <= HUBER {
        1.0
    } else {
        HUBER / len
    }
}

/// Pixel error of a match divided by the initial focal length.
fn reprojection(ri: &Mat3, rj: &Mat3, zoom: f64, m: &Match) -> Option<[f64; 2]> {
    let f = zoom.exp();
    let world = ri.mul_vec(Vec3::new(m.a[0] / f, m.a[1] / f, 1.0));
    let local = rj.mul_transpose_vec(world);
    if local.z < 0.05 {
        return None;
    }
    Some([
        local.x / local.z * f - m.b[0],
        local.y / local.z * f - m.b[1],
    ])
}

/// Difference between the refined and the sensor's turn from photo `i - 1` to photo `i`.
fn step_error(initial: &[Mat3], rot: &[Mat3], i: usize) -> Vec3 {
    let now = rot[i].mul_mat(initial[i].transpose());
    let before = rot[i - 1].mul_mat(initial[i - 1].transpose());
    rotation_vector(now.mul_mat(before.transpose()))
}

fn total_cost(initial: &[Mat3], rot: &[Mat3], zoom: f64, pairs: &[Pair], priors: &Priors) -> f64 {
    let mut cost = (zoom / ZOOM).powi(2);
    for pair in pairs {
        for m in &pair.matches {
            // A match that leaves the image plane is as bad as it gets.
            let len =
                reprojection(&rot[pair.i], &rot[pair.j], zoom, m).map_or(1.0, |r| r[0].hypot(r[1]));
            let robust = if len <= HUBER {
                len * len
            } else {
                HUBER * (2.0 * len - HUBER)
            };
            cost += robust / OBSERVATION / OBSERVATION;
        }
    }
    for i in 0..rot.len() {
        let e = rotation_vector(rot[i].mul_mat(initial[i].transpose()));
        cost += cost_of(&priors.level(i == 0), e);
        if i > 0 {
            cost += cost_of(&priors.step, step_error(initial, rot, i));
        }
    }
    cost
}

/// Solves `a * x = b` for a symmetric positive definite `a`, which is overwritten.
fn solve_cholesky(a: &mut [f64], b: &[f64]) -> Option<Vec<f64>> {
    let n = b.len();
    for c in 0..n {
        for r in c..n {
            let mut sum = a[r * n + c];
            for k in 0..c {
                sum -= a[r * n + k] * a[c * n + k];
            }
            if r == c {
                if sum <= 0.0 {
                    return None;
                }
                a[c * n + c] = sum.sqrt();
            } else {
                a[r * n + c] = sum / a[c * n + c];
            }
        }
    }
    let mut x = b.to_vec();
    for r in 0..n {
        for k in 0..r {
            x[r] -= a[r * n + k] * x[k];
        }
        x[r] /= a[r * n + r];
    }
    for r in (0..n).rev() {
        for k in r + 1..n {
            x[r] -= a[k * n + r] * x[k];
        }
        x[r] /= a[r * n + r];
    }
    Some(x)
}

fn rotation_vector(r: Mat3) -> Vec3 {
    let m = &r.m;
    let axis = Vec3::new(m[2][1] - m[1][2], m[0][2] - m[2][0], m[1][0] - m[0][1]);
    let sin = axis.norm() * 0.5;
    let cos = (m[0][0] + m[1][1] + m[2][2] - 1.0) * 0.5;
    let scale = if sin > 1e-9 {
        sin.atan2(cos) / (2.0 * sin)
    } else {
        0.5
    };
    Vec3::new(axis.x * scale, axis.y * scale, axis.z * scale)
}

/// Computes per-frame multiplicative exposure gains in `[0.5, 2.0]` from aligned proxy overlaps.
fn compute_exposure_gains(
    proxies: &[ProxyFrame],
    cams: &[CameraModel],
    cancel: CancelGuard<'_>,
) -> Result<Vec<f32>, StitchError> {
    let n = proxies.len();
    if n < 2 {
        return Ok(vec![1.0; n]);
    }

    // Accumulate pairwise log-luminance ratios: log(g_i) - log(g_j) ≈ log(mean_j / mean_i).
    let mut adj: Vec<Vec<(usize, f64, f64)>> = vec![Vec::new(); n];

    for i in 0..n {
        cancel.check()?;
        let diag_i = cams[i].half_diag_rad();
        let fwd_i = cams[i].pixel_to_world(cams[i].cx, cams[i].cy);
        for j in (i + 1)..n {
            let diag_j = cams[j].half_diag_rad();
            let fwd_j = cams[j].pixel_to_world(cams[j].cx, cams[j].cy);
            if fwd_i.dot(fwd_j).clamp(-1.0, 1.0).acos() > diag_i + diag_j {
                continue;
            }

            let mut sum_i = 0.0f64;
            let mut sum_j = 0.0f64;
            let mut count = 0usize;

            let grid = 12u32;
            for gy in 1..grid {
                let py = (f64::from(gy) / f64::from(grid)) * f64::from(proxies[i].height - 1);
                for gx in 1..grid {
                    let px = (f64::from(gx) / f64::from(grid)) * f64::from(proxies[i].width - 1);
                    let ray = cams[i].pixel_to_world(px, py);
                    if let Some((qx, qy, _)) = cams[j].world_to_pixel(ray) {
                        let li = f64::from(sample_luma_bilinear(
                            &proxies[i].luma,
                            proxies[i].width,
                            proxies[i].height,
                            px,
                            py,
                        ));
                        let lj = f64::from(sample_luma_bilinear(
                            &proxies[j].luma,
                            proxies[j].width,
                            proxies[j].height,
                            qx,
                            qy,
                        ));
                        // Exclude clipped highlights and crushed shadows from exposure matching.
                        if li > 12.0 && li < 245.0 && lj > 12.0 && lj < 245.0 {
                            sum_i += li;
                            sum_j += lj;
                            count += 1;
                        }
                    }
                }
            }

            if count >= 12 {
                let mean_i = sum_i / count as f64;
                let mean_j = sum_j / count as f64;
                let log_ratio = (mean_j / mean_i).ln().clamp(-0.9, 0.9);
                let w = (count as f64 / 32.0).clamp(0.5, 4.0);
                // log_g[i] wants log_g[j] + log_ratio
                adj[i].push((j, log_ratio, w));
                adj[j].push((i, -log_ratio, w));
            }
        }
    }

    let mut log_g = vec![0.0f64; n];
    let prior_w = 0.08;
    for _ in 0..80 {
        cancel.check()?;
        for i in 0..n {
            if adj[i].is_empty() {
                continue;
            }
            let mut num = 0.0f64;
            let mut den = prior_w;
            for &(nbr, ratio, w) in &adj[i] {
                num += w * (log_g[nbr] + ratio);
                den += w;
            }
            log_g[i] = num / den;
        }
        // Keep geometric mean gain centered at 1.0 (zero mean in log space).
        let mean_log = log_g.iter().sum::<f64>() / n as f64;
        for v in &mut log_g {
            *v -= mean_log;
        }
    }

    Ok(log_g
        .into_iter()
        .map(|lg| lg.exp().clamp(0.5, 2.0) as f32)
        .collect())
}
