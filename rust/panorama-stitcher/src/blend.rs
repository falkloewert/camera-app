//! Canvas planner and full-resolution strip renderer.
//!
//! Key guarantees:
//! - Full native resolution by default (`output_scale = 1.0`, PM-17).
//! - Transverse spherical projection for Vertical panoramas (portrait, zero polar stretching, PM-18).
//! - Exact 2:1 equirectangular canvas for 360° Photo Spheres (Feature 1).
//! - Rendering in strips within a memory budget, seamless across 0°/360°. [`crate::seam`] decides
//!   which photo is visible where.

use std::f64::consts::{FRAC_PI_2, PI, TAU};

use std::sync::Mutex;

use crate::frame::{Cutout, CutoutCache, FrameCacheStats, FrameDescriptor, FrameInput};
use crate::math::{
    dir_to_yaw_pitch, sample_camera_grid, wrap_pi, CameraModel, CameraPose, Mat3, OutputProjection,
    Vec3,
};
use crate::parallel::threads;
use crate::seam::SeamPlan;
use crate::{CancelGuard, PanoramaMode, StitchConfig, StitchError};

/// Summary metrics emitted by the streaming strip renderer.
#[derive(Debug, Clone, Copy)]
pub struct RenderReport {
    pub strips_rendered: u32,
    pub strip_working_bytes: u64,
    pub cache_stats: FrameCacheStats,
}

/// Plans the full-resolution `OutputProjection` for all aligned frames.
pub fn plan_output_projection(
    descriptors: &[FrameDescriptor],
    poses: &[CameraPose],
    config: &StitchConfig,
) -> Result<OutputProjection, StitchError> {
    if descriptors.is_empty() {
        return Err(StitchError::InsufficientFrames(
            "At least 1 frame is required to plan a panorama canvas".to_string(),
        ));
    }

    let scale = f64::from(config.output_scale.clamp(0.05, 1.0));
    let mut focals: Vec<f64> = descriptors
        .iter()
        .zip(poses.iter())
        .map(|(d, &pose)| CameraModel::new(d.width, d.height, d.hfov_deg, pose).focal_px)
        .collect();
    focals.sort_by(|a, b| a.total_cmp(b));
    let median_focal = focals[focals.len() / 2];
    let mut px_per_rad = median_focal * scale;

    if let Some(max_w) = config.max_output_width {
        if max_w >= 64 {
            let max_full_px_per_rad = f64::from(max_w) / TAU;
            if config.mode == PanoramaMode::PhotoSphere360 && px_per_rad > max_full_px_per_rad {
                px_per_rad = max_full_px_per_rad;
            }
        }
    }

    let cams: Vec<CameraModel> = descriptors
        .iter()
        .zip(poses.iter())
        .map(|(d, &pose)| CameraModel::new(d.width, d.height, d.hfov_deg, pose))
        .collect();

    match config.mode {
        PanoramaMode::PhotoSphere360 => {
            // Exact 2:1 equirectangular sphere; ensure even dimensions and JPEG SOF0 bounds.
            let raw_h = ((PI * px_per_rad).round() as u32).clamp(32, 32_766);
            let height = (raw_h & !1).max(32);
            let width = height * 2;
            let exact_px_per_rad = f64::from(width) / TAU;

            Ok(OutputProjection::Equirectangular {
                width,
                height,
                full_pano_width: width,
                full_pano_height: height,
                cropped_left: 0,
                cropped_top: 0,
                yaw_min: -PI,
                pitch_max: FRAC_PI_2,
                px_per_rad: exact_px_per_rad,
                wrap_horizontal: true,
            })
        }
        PanoramaMode::Horizontal => {
            let canvas = plan_horizontal_projection(&cams, px_per_rad, config.max_output_width)?;
            Ok(crop_to_covered(canvas, &cams, KEEP))
        }
        PanoramaMode::Free => {
            let canvas = plan_horizontal_projection(&cams, px_per_rad, config.max_output_width)?;
            Ok(crop_to_covered(canvas, &cams, 0.0))
        }
        PanoramaMode::Vertical => {
            let canvas =
                plan_vertical_projection(descriptors, &cams, px_per_rad, config.max_output_width)?;
            Ok(crop_to_covered(canvas, &cams, KEEP))
        }
    }
}

/// How a free sweep is looked at (view to world): straight at the middle of all photos, so nothing is
/// stretched like at the poles, and turned such that the most of it fits into a rectangle. An upright
/// picture is worth more, the more the harder it would be turned.
pub(crate) fn middle_view(
    descriptors: &[FrameDescriptor],
    poses: &[CameraPose],
) -> Result<Mat3, StitchError> {
    /// Pixels per radian of the trial canvas, about one per degree.
    const TRIAL: f64 = 60.0;
    let cams: Vec<CameraModel> = descriptors
        .iter()
        .zip(poses)
        .map(|(d, &pose)| CameraModel::new(d.width, d.height, d.hfov_deg, pose))
        .collect();
    let sum = |axis: Vec3| {
        cams.iter().fold(Vec3::new(0.0, 0.0, 0.0), |a, cam| {
            let b = cam.rot_c2w.mul_vec(axis);
            Vec3::new(a.x + b.x, a.y + b.y, a.z + b.z)
        })
    };
    let forward = sum(Vec3::new(0.0, 0.0, 1.0));
    if forward.norm() < 0.2 * cams.len() as f64 {
        return Ok(Mat3::identity()); // all around, no middle
    }
    let forward = forward.normalized();
    // Looking almost straight up or down gravity says nothing about upright, but how the phone was held does.
    let up = if forward.x.hypot(forward.z) > 0.35 {
        Vec3::new(0.0, 1.0, 0.0)
    } else {
        sum(Vec3::new(0.0, 1.0, 0.0))
    };
    let right = up.cross(forward).normalized();
    let up = forward.cross(right);
    let upright = Mat3 {
        m: [
            [right.x, up.x, forward.x],
            [right.y, up.y, forward.y],
            [right.z, up.z, forward.z],
        ],
    };

    let mut best = (0.0, upright);
    for step in 0..=24i32 {
        // 0, 5, -5, 10, -10 … 60 degrees
        let roll = f64::from((step + 1) / 2 * if step % 2 == 0 { -5 } else { 5 });
        let view = upright.mul_mat(Mat3::rot_roll(roll.to_radians()));
        let turned: Vec<CameraModel> = cams
            .iter()
            .map(|cam| CameraModel {
                rot_c2w: view.transpose().mul_mat(cam.rot_c2w),
                ..*cam
            })
            .collect();
        let canvas = plan_horizontal_projection(&turned, TRIAL, None)?;
        let canvas = crop_to_covered(canvas, &turned, 0.0);
        let area = f64::from(canvas.width()) * f64::from(canvas.height());
        let worth = area * (1.0 - roll.abs() / 180.0);
        if worth > best.0 * 1.0001 {
            best = (worth, view);
        }
    }
    Ok(best.1)
}

/// Least part of the canvas a clean border may leave. Otherwise the ragged picture is the better one.
const KEEP: f64 = 0.25;

fn plan_horizontal_projection(
    cams: &[CameraModel],
    mut px_per_rad: f64,
    max_output_width: Option<u32>,
) -> Result<OutputProjection, StitchError> {
    // Collect yaw samples on the unit circle to detect 360° coverage vs partial arc accurately.
    let mut yaws = Vec::with_capacity(cams.len() * 25);
    let mut min_pitch = f64::INFINITY;
    let mut max_pitch = f64::NEG_INFINITY;

    for cam in cams {
        sample_camera_grid(cam, 6, |dir| {
            let (y, p) = dir_to_yaw_pitch(dir);
            yaws.push(y.rem_euclid(TAU));
            min_pitch = min_pitch.min(p);
            max_pitch = max_pitch.max(p);
        });
    }

    yaws.sort_by(|a, b| a.total_cmp(b));
    let (largest_gap, gap_start_yaw) = find_largest_circular_gap(&yaws);
    let yaw_span = (TAU - largest_gap).clamp(0.05, TAU);
    let is_full_360 = yaw_span >= 345.0_f64.to_radians();

    if let Some(max_w) = max_output_width {
        if max_w >= 64 {
            let projected_w = if is_full_360 {
                TAU * px_per_rad
            } else {
                yaw_span * px_per_rad
            };
            if projected_w > f64::from(max_w) {
                px_per_rad *= f64::from(max_w) / projected_w;
            }
        }
    }

    // Clamp to JPEG 16-bit SOF0 limit while keeping full_pano_width exact 2:1 to full_pano_height.
    let max_rad_scale = 65_532.0 / TAU;
    if px_per_rad > max_rad_scale {
        px_per_rad = max_rad_scale;
    }

    let full_pano_height = ((PI * px_per_rad).round() as u32).clamp(32, 32_766) & !1;
    let full_pano_width = full_pano_height * 2;
    let exact_px_per_rad = f64::from(full_pano_width) / TAU;

    let pitch_max = max_pitch.clamp(-FRAC_PI_2 + 0.01, FRAC_PI_2);
    let pitch_min = min_pitch.clamp(-FRAC_PI_2, pitch_max - 0.01);

    let cropped_top = (((FRAC_PI_2 - pitch_max) * exact_px_per_rad).round() as i64)
        .clamp(0, i64::from(full_pano_height.saturating_sub(16))) as u32;
    let cropped_bottom = (((FRAC_PI_2 - pitch_min) * exact_px_per_rad).round() as i64)
        .clamp(i64::from(cropped_top + 16), i64::from(full_pano_height))
        as u32;
    let height = (cropped_bottom - cropped_top).max(16);
    let exact_pitch_max = FRAC_PI_2 - f64::from(cropped_top) / exact_px_per_rad;

    let (width, yaw_min, cropped_left, wrap_horizontal) = if is_full_360 {
        (full_pano_width, -PI, 0u32, true)
    } else {
        // Start right after the largest uncovered gap on the circle.
        let start_yaw = wrap_pi(gap_start_yaw + largest_gap);
        let width = ((yaw_span * exact_px_per_rad).round() as u32).clamp(16, full_pano_width);
        let left = (full_pano_width.saturating_sub(width)) / 2;
        (width, start_yaw, left, false)
    };

    Ok(OutputProjection::Equirectangular {
        width,
        height,
        full_pano_width,
        full_pano_height,
        cropped_left,
        cropped_top,
        yaw_min,
        pitch_max: exact_pitch_max,
        px_per_rad: exact_px_per_rad,
        wrap_horizontal,
    })
}

/// Photos in the order of their elevation, as the sensor saw it.
pub(crate) fn by_elevation(descriptors: &[FrameDescriptor]) -> Vec<usize> {
    let mut order: Vec<usize> = (0..descriptors.len()).collect();
    order.sort_by(|&a, &b| {
        let pitch = |i: usize| descriptors[i].pose.pitch_deg;
        pitch(a).total_cmp(&pitch(b))
    });
    order
}

/// `descriptors` still carry the sensor's poses, `cams` the refined ones.
///
/// Tilting a phone at arm's length also lifts it. Near things then pass by faster than the phone
/// turns, and the refined photos fan out over more than the 180° between nadir and zenith. The
/// canvas follows them instead of cutting off what no longer fits.
fn plan_vertical_projection(
    descriptors: &[FrameDescriptor],
    cams: &[CameraModel],
    mut px_per_rad: f64,
    max_output_width: Option<u32>,
) -> Result<OutputProjection, StitchError> {
    // The common axis of the sweep is level and defines the central meridian.
    let (mut sum_x, mut sum_z) = (0.0f64, 0.0f64);
    for cam in cams {
        let right = cam.rot_c2w.mul_vec(Vec3::new(1.0, 0.0, 0.0));
        sum_x += right.x;
        sum_z += right.z;
    }
    let center_yaw = if sum_x * sum_x + sum_z * sum_z > 1e-8 {
        (-sum_z).atan2(sum_x)
    } else {
        0.0
    };
    let rot_center_yaw = Mat3::rot_yaw(center_yaw);

    // Measure transverse (alpha) and vertical sweep (beta) extents without pole distortion.
    let mut min_alpha = f64::INFINITY;
    let mut max_alpha = f64::NEG_INFINITY;
    let mut min_beta = f64::INFINITY;
    let mut max_beta = f64::NEG_INFINITY;
    // Elevation of the current photo, unwrapped along the sweep, and of nadir and zenith as seen by the end photos.
    let mut center = 0.0f64;
    let mut nadir = f64::NEG_INFINITY;
    let mut zenith = f64::INFINITY;
    let order = by_elevation(descriptors);
    for (rank, &i) in order.iter().enumerate() {
        let cam = &cams[i];
        let forward = rot_center_yaw.mul_transpose_vec(cam.pixel_to_world(cam.cx, cam.cy));
        center += wrap_pi(forward.y.atan2(forward.z) - center);
        let sensor = descriptors[i].pose.pitch_deg.to_radians();
        if rank == 0 {
            nadir = center - (sensor + FRAC_PI_2);
        }
        if rank + 1 == order.len() {
            zenith = center + (FRAC_PI_2 - sensor);
        }
        sample_camera_grid(cam, 8, |dir| {
            let q = rot_center_yaw.mul_transpose_vec(dir);
            let alpha = q.x.clamp(-1.0, 1.0).asin();
            let beta = center + wrap_pi(q.y.atan2(q.z) - center);
            min_alpha = min_alpha.min(alpha);
            max_alpha = max_alpha.max(alpha);
            min_beta = min_beta.min(beta);
            max_beta = max_beta.max(beta);
        });
    }

    // Nothing beyond straight down and straight up (PM-18), and never more than one turn.
    min_beta = min_beta.max(nadir);
    max_beta = max_beta.min(zenith);
    let excess = (max_beta - min_beta - TAU * 0.97).max(0.0);
    min_beta += excess * 0.5;
    max_beta -= excess * 0.5;
    if max_beta - min_beta < 0.05 {
        min_beta = center - 0.25;
        max_beta = center + 0.25;
    }

    let alpha_span = (max_alpha - min_alpha).clamp(0.05, PI * 0.85);
    let beta_span = (max_beta - min_beta).clamp(0.05, TAU);

    if let Some(max_dim) = max_output_width {
        if max_dim >= 64 {
            let max_extent = (alpha_span.max(beta_span)) * px_per_rad;
            if max_extent > f64::from(max_dim) {
                px_per_rad *= f64::from(max_dim) / max_extent;
            }
        }
    }

    let max_dim_cap = 65_532.0;
    if beta_span * px_per_rad > max_dim_cap {
        px_per_rad = max_dim_cap / beta_span;
    }

    let width = ((alpha_span * px_per_rad).round() as u32).clamp(16, 65_532);
    let height = ((beta_span * px_per_rad).round() as u32).clamp(16, 65_532);

    Ok(OutputProjection::TransverseVertical {
        width,
        height,
        center_yaw,
        rot_center_yaw,
        alpha_min: min_alpha,
        beta_max: max_beta,
        px_per_rad,
    })
}

/// Shrinks the canvas to the largest rectangle that every pixel of some frame reaches, so the saved
/// panorama has no black, ragged border. Purely geometric: a coarse coverage mask, no image data.
///
/// A closed 360° ring keeps its full width and loses rows only. If a gap leaves hardly any complete
/// row, the ring becomes an ordinary partial sweep that starts at the gap.
fn crop_to_covered(canvas: OutputProjection, cams: &[CameraModel], keep: f64) -> OutputProjection {
    const CELLS: u32 = 1024;
    let (w, h) = (canvas.width(), canvas.height());
    let wrap = canvas.wraps_horizontally();
    let cell = (f64::from(w.max(h)) / f64::from(CELLS)).max(1.0);
    let nx = (f64::from(w) / cell).ceil() as usize;
    let ny = (f64::from(h) / cell).ceil() as usize;
    let cell_w = f64::from(w) / nx as f64;
    let cell_h = f64::from(h) / ny as f64;

    let row_vertices = nx + 1;
    let mut covered = vec![false; row_vertices * (ny + 1)];
    for iy in 0..=ny {
        let y = ((iy as f64 * cell_h) as i32).min(h as i32 - 1);
        for ix in 0..=nx {
            let x = ((ix as f64 * cell_w) as i32).min(w as i32 - 1);
            let dir = canvas.output_to_world(x, y);
            covered[iy * row_vertices + ix] =
                cams.iter().any(|cam| cam.world_to_pixel(dir).is_some());
        }
    }
    let filled = |ix: usize, iy: usize| {
        let top = iy * row_vertices + ix;
        let bottom = top + row_vertices;
        covered[top] && covered[top + 1] && covered[bottom] && covered[bottom + 1]
    };

    // On a closed canvas, cut at the emptiest column so a partial crop never crosses the seam.
    let start = if wrap {
        (0..nx)
            .min_by_key(|&ix| (0..ny).filter(|&iy| filled(ix, iy)).count())
            .unwrap_or(0)
    } else {
        0
    };
    let best = largest_filled_rect(nx, ny, |ix, iy| filled((ix + start) % nx, iy));
    let rows = largest_filled_rect(1, ny, |_, iy| (0..nx).all(|ix| filled(ix, iy)));
    let closed = wrap && rows.height() > 0 && rows.height() * 2 >= best.height();
    let rect = if closed { rows } else { best };

    // One cell of safety on every open side: frame edges may cut between two mask vertices.
    let top = ((rect.y0 + 1) as f64 * cell_h).ceil() as u32;
    let bottom = (rect.y1.saturating_sub(1) as f64 * cell_h).floor() as u32;
    let (left, right) = if closed {
        (0, w)
    } else {
        (
            ((rect.x0 + 1) as f64 * cell_w).ceil() as u32,
            (rect.x1.saturating_sub(1) as f64 * cell_w).floor() as u32,
        )
    };
    let new_w = right.saturating_sub(left);
    let new_h = bottom.saturating_sub(top);
    if new_w < 16
        || new_h < 16
        || f64::from(new_w) * f64::from(new_h) < keep * f64::from(w) * f64::from(h)
    {
        return canvas;
    }

    match canvas {
        OutputProjection::Equirectangular {
            full_pano_width,
            full_pano_height,
            cropped_top,
            yaw_min,
            pitch_max,
            px_per_rad,
            ..
        } => OutputProjection::Equirectangular {
            width: new_w,
            height: new_h,
            full_pano_width,
            full_pano_height,
            cropped_left: (full_pano_width - new_w) / 2,
            cropped_top: cropped_top + top,
            yaw_min: if closed {
                yaw_min
            } else {
                wrap_pi(yaw_min + (start as f64 * cell_w + f64::from(left)) / px_per_rad)
            },
            pitch_max: pitch_max - f64::from(top) / px_per_rad,
            px_per_rad,
            wrap_horizontal: closed,
        },
        OutputProjection::TransverseVertical {
            center_yaw,
            rot_center_yaw,
            alpha_min,
            beta_max,
            px_per_rad,
            ..
        } => OutputProjection::TransverseVertical {
            width: new_w,
            height: new_h,
            center_yaw,
            rot_center_yaw,
            alpha_min: alpha_min + f64::from(left) / px_per_rad,
            beta_max: beta_max - f64::from(top) / px_per_rad,
            px_per_rad,
        },
    }
}

/// Half-open cell rectangle.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
struct CellRect {
    x0: usize,
    x1: usize,
    y0: usize,
    y1: usize,
}

impl CellRect {
    fn height(&self) -> usize {
        self.y1 - self.y0
    }

    fn area(&self) -> usize {
        (self.x1 - self.x0) * self.height()
    }
}

/// Largest all-filled rectangle, one histogram per row.
fn largest_filled_rect(nx: usize, ny: usize, filled: impl Fn(usize, usize) -> bool) -> CellRect {
    let mut best = CellRect::default();
    let mut heights = vec![0usize; nx + 1]; // trailing 0 closes every open bar
    let mut open: Vec<(usize, usize)> = Vec::new(); // (leftmost column, bar height)
    for iy in 0..ny {
        for (ix, height) in heights.iter_mut().take(nx).enumerate() {
            *height = if filled(ix, iy) { *height + 1 } else { 0 };
        }
        open.clear();
        for (ix, &height) in heights.iter().enumerate() {
            let mut left = ix;
            while let Some(&(x0, bar)) = open.last() {
                if bar < height {
                    break;
                }
                let rect = CellRect {
                    x0,
                    x1: ix,
                    y0: iy + 1 - bar,
                    y1: iy + 1,
                };
                if rect.area() > best.area() {
                    best = rect;
                }
                left = x0;
                open.pop();
            }
            open.push((left, height));
        }
    }
    best
}

fn find_largest_circular_gap(sorted_angles_0_tau: &[f64]) -> (f64, f64) {
    if sorted_angles_0_tau.is_empty() {
        return (TAU, 0.0);
    }
    let mut best_gap = -1.0f64;
    let mut best_start = 0.0f64;
    for w in sorted_angles_0_tau.windows(2) {
        let gap = w[1] - w[0];
        if gap > best_gap {
            best_gap = gap;
            best_start = w[0];
        }
    }
    let wrap_gap = (sorted_angles_0_tau[0] + TAU) - *sorted_angles_0_tau.last().unwrap();
    if wrap_gap > best_gap {
        best_gap = wrap_gap;
        best_start = *sorted_angles_0_tau.last().unwrap();
    }
    (best_gap, best_start)
}

/// Renders the panorama in strips from top to bottom, all threads on one strip at a time.
///
/// Every photo is decoded once and only its visible part stays in memory. If the budget is too small
/// for all photos of a strip, they take turns.
#[allow(clippy::too_many_arguments)]
pub(crate) fn render_strips<F>(
    inputs: &[FrameInput],
    descriptors: &[FrameDescriptor],
    cams: &[CameraModel],
    gains: &[f32],
    projection: &OutputProjection,
    seams: &SeamPlan,
    memory_budget: u64,
    mut progress: impl FnMut(f32),
    cancel: CancelGuard<'_>,
    mut on_strip: F,
) -> Result<RenderReport, StitchError>
where
    F: FnMut(&[u8], u32) -> Result<(), StitchError>,
{
    let width = projection.width() as usize;
    let height = projection.height();
    // Tall strips keep the number of decoding rounds low. A multiple of 16 matches the JPEG blocks.
    let bytes_per_row = (width * (3 + 16)) as u64;
    let rows = (memory_budget / 4 / bytes_per_row).clamp(16, 384) as u32 / 16 * 16;
    let strip_bytes = bytes_per_row * u64::from(rows);
    let mut cache = CutoutCache::new(
        inputs,
        descriptors,
        &seams.rects,
        memory_budget.saturating_sub(strip_bytes),
    );
    let grid = RayGrid::new(projection);
    let views: Vec<View> = cams.iter().map(|cam| View::new(cam, projection)).collect();
    let spans: Vec<(u32, u32)> = seams.layers.iter().map(|w| w.rows(seams.scale)).collect();

    let mut sums = vec![[0.0f32; 4]; width * rows as usize];
    let mut rgb = vec![0u8; width * rows as usize * 3];
    let mut strips_rendered = 0;
    let mut y0 = 0;
    while y0 < height {
        cancel.check()?;
        let y1 = (y0 + rows).min(height);
        let pixels = width * (y1 - y0) as usize;
        let sums = &mut sums[..pixels];
        sums.fill([0.0; 4]);
        cache.drop_finished(|i| spans[i].1 <= y0);
        let wanted: Vec<usize> = (0..inputs.len())
            .filter(|&i| spans[i].0 < y1 && spans[i].1 > y0)
            .collect();
        let mut open = &wanted[..];
        while !open.is_empty() {
            let (now, later) = open.split_at(cache.batch(open));
            open = later;
            let photos = cache.load(now, cancel)?;
            each_row(sums, width, |row, line| {
                let y = y0 + row as u32;
                for (&i, photo) in now.iter().zip(&photos) {
                    draw_row(line, y, photo, &views[i], gains[i], &grid, seams, i);
                }
            });
        }
        let out = &mut rgb[..pixels * 3];
        finish_rows(sums, out, width, y0, seams);
        cancel.check()?;
        on_strip(out, y1 - y0)?;
        strips_rendered += 1;
        y0 = y1;
        progress(y0 as f32 / height as f32);
    }
    Ok(RenderReport {
        strips_rendered,
        strip_working_bytes: strip_bytes,
        cache_stats: cache.stats,
    })
}

/// Runs `work(row, pixels)` for all rows, shared between the threads.
fn each_row<T: Send>(data: &mut [T], width: usize, work: impl Fn(usize, &mut [T]) + Sync) {
    let rows = Mutex::new(data.chunks_mut(width).enumerate());
    std::thread::scope(|scope| {
        for _ in 0..threads() {
            scope.spawn(|| loop {
                let next = rows.lock().map(|mut r| r.next()).unwrap_or(None);
                let Some((row, line)) = next else {
                    break;
                };
                work(row, line);
            });
        }
    });
}

/// Sine and cosine of every column and row. Rays are products of them, no trigonometry per pixel.
struct RayGrid {
    columns: Vec<(f32, f32)>,
    rows: Vec<(f32, f32)>,
}

impl RayGrid {
    fn new(projection: &OutputProjection) -> Self {
        let (left, top, focal) = match *projection {
            OutputProjection::Equirectangular {
                yaw_min,
                pitch_max,
                px_per_rad,
                ..
            } => (yaw_min, pitch_max, px_per_rad),
            OutputProjection::TransverseVertical {
                alpha_min,
                beta_max,
                px_per_rad,
                ..
            } => (alpha_min, beta_max, px_per_rad),
        };
        let table = |count: u32, start: f64, step: f64| {
            (0..count)
                .map(|i| {
                    let (s, c) = (start + (f64::from(i) + 0.5) * step).sin_cos();
                    (s as f32, c as f32)
                })
                .collect()
        };
        Self {
            columns: table(projection.width(), left, 1.0 / focal),
            rows: table(projection.height(), top, -1.0 / focal),
        }
    }
}

/// Canvas to photo as a linear map of the [`RayGrid`] values.
struct View {
    /// Camera axes in canvas coordinates: x, y (down), z, x and y already times the focal length.
    m: [[f32; 3]; 3],
    transverse: bool,
    cx: f32,
    cy: f32,
}

impl View {
    fn new(cam: &CameraModel, projection: &OutputProjection) -> Self {
        let (r, transverse) = match projection {
            OutputProjection::Equirectangular { .. } => (cam.rot_c2w.transpose(), false),
            OutputProjection::TransverseVertical { rot_center_yaw, .. } => {
                (cam.rot_c2w.transpose().mul_mat(*rot_center_yaw), true)
            }
        };
        let scaled = |row: [f64; 3], f: f64| row.map(|v| (v * f) as f32);
        Self {
            m: [
                scaled(r.m[0], cam.focal_px),
                scaled(r.m[1], -cam.focal_px),
                scaled(r.m[2], 1.0),
            ],
            transverse,
            cx: cam.cx as f32,
            cy: cam.cy as f32,
        }
    }

    /// `(a, b, c)` with `position = a * column.sin + b * column.cos + c`.
    fn row(&self, (s, c): (f32, f32)) -> [[f32; 3]; 3] {
        self.m.map(|[x, y, z]| {
            if self.transverse {
                [x, y * s + z * c, 0.0]
            } else {
                [x * c, z * c, y * s]
            }
        })
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_row(
    line: &mut [[f32; 4]],
    y: u32,
    photo: &Cutout,
    view: &View,
    gain: f32,
    grid: &RayGrid,
    seams: &SeamPlan,
    index: usize,
) {
    let weights = &seams.layers[index];
    let scale = seams.scale as f32;
    let v = (y as f32 + 0.5) * scale - 0.5 - weights.y0 as f32;
    let row = v.floor();
    let blend = v - row;
    let row = row as i32;
    let empty: &[f32] = &[];
    let values = |r: i32| {
        if r >= 0 && r < weights.height as i32 {
            &weights.values[r as usize * weights.width..][..weights.width]
        } else {
            empty
        }
    };
    let (upper, lower) = (values(row), values(row + 1));
    let at = |line: &[f32], x: i32| usize::try_from(x).ok().and_then(|x| line.get(x)).copied();
    let weight =
        |x: i32| at(upper, x).unwrap_or(0.0) * (1.0 - blend) + at(lower, x).unwrap_or(0.0) * blend;
    let has_warp = !weights.warp.is_empty();
    let empty_warp: &[[f32; 2]] = &[];
    let warp_row = |r: i32| {
        if has_warp && r >= 0 && r < weights.height as i32 {
            &weights.warp[r as usize * weights.width..][..weights.width]
        } else {
            empty_warp
        }
    };
    let (warp_u, warp_l) = (warp_row(row), warp_row(row + 1));
    let at_w = |line: &[[f32; 2]], x: i32| {
        usize::try_from(x)
            .ok()
            .and_then(|x| line.get(x))
            .copied()
            .unwrap_or([0.0, 0.0])
    };
    let warp_at = |x: i32| {
        let a = at_w(warp_u, x);
        let b = at_w(warp_l, x);
        [
            a[0] * (1.0 - blend) + b[0] * blend,
            a[1] * (1.0 - blend) + b[1] * blend,
        ]
    };
    let [px, py, pz] = view.row(grid.rows[y as usize]);
    let rect = photo.rect;
    let (left, top) = (view.cx - rect.x0 as f32, view.cy - rect.y0 as f32);
    let (max_x, max_y) = ((rect.width - 1) as f32, (rect.height - 1) as f32);
    let stride = rect.width as usize * 3;
    let width = line.len() as i32;
    // A layer around the whole ring repeats its ends. Draw every canvas pixel once.
    let ring = weights.width as f32 / scale > width as f32 + 2.0;

    for cell in -1..weights.width as i32 {
        let (w0, w1) = (weight(cell), weight(cell + 1));
        if w0 <= 0.0 && w1 <= 0.0 {
            continue;
        }
        let (d0, d1) = if has_warp {
            (warp_at(cell), warp_at(cell + 1))
        } else {
            ([0.0, 0.0], [0.0, 0.0])
        };
        // Full-size pixels between the centers of two small ones.
        let start = |c: i32| (((weights.x0 + c) as f32 + 0.5) / scale - 0.5).ceil() as i32;
        let (mut from, mut to) = (start(cell), start(cell + 1));
        if ring || !seams.wraps {
            (from, to) = (from.max(0), to.min(width));
        }
        for x in from..to {
            let column = x.rem_euclid(width) as usize;
            let u = (x as f32 + 0.5) * scale - 0.5 - (weights.x0 + cell) as f32;
            let w = w0 + (w1 - w0) * u;
            let (s, c) = grid.columns[column];
            let z = pz[0] * s + pz[1] * c + pz[2];
            if w <= 0.0 || z < 1e-3 {
                continue;
            }
            let du = d0[0] + (d1[0] - d0[0]) * u;
            let dv = d0[1] + (d1[1] - d0[1]) * u;
            let inv = 1.0 / z;
            let sx = ((px[0] * s + px[1] * c + px[2]) * inv + left + du).clamp(0.0, max_x);
            let sy = ((py[0] * s + py[1] * c + py[2]) * inv + top + dv).clamp(0.0, max_y);
            let (ix, iy) = (sx as usize, sy as usize);
            let (fx, fy) = (sx - ix as f32, sy - iy as f32);
            let a = iy * stride + ix * 3;
            let right = if (ix as f32) < max_x { 3 } else { 0 };
            let down = if (iy as f32) < max_y { stride } else { 0 };
            let slot = &mut line[column];
            for (n, sum) in slot[..3].iter_mut().enumerate() {
                let p = |o: usize| f32::from(photo.rgb[a + n + o]);
                let upper = p(0) + (p(right) - p(0)) * fx;
                let lower = p(down) + (p(down + right) - p(down)) * fx;
                *sum += (upper + (lower - upper) * fy) * gain * w;
            }
            slot[3] += w;
        }
    }
}

/// Adds the correction map and converts to 8 bits.
fn finish_rows(sums: &[[f32; 4]], out: &mut [u8], width: usize, y0: u32, seams: &SeamPlan) {
    let scale = seams.scale as f32;
    each_row(out, width * 3, |row, line| {
        let v = ((y0 as f32 + row as f32 + 0.5) * scale - 0.5).max(0.0);
        let upper = (v as usize).min(seams.height - 1);
        let lower = (upper + 1).min(seams.height - 1);
        let fy = v - upper as f32;
        let mix = |x: usize| -> [f32; 3] {
            let (a, b) = (
                seams.correction[upper * seams.width + x],
                seams.correction[lower * seams.width + x],
            );
            std::array::from_fn(|n| a[n] + (b[n] - a[n]) * fy)
        };
        for (x, pixel) in line.chunks_exact_mut(3).enumerate() {
            let sum = sums[row * width + x];
            if sum[3] <= 1e-4 {
                pixel.fill(0);
                continue;
            }
            let u = (x as f32 + 0.5) * scale - 0.5;
            let base = u.floor();
            let fx = u - base;
            let column = |c: i32| {
                let last = seams.width as i32;
                let c = if seams.wraps {
                    c.rem_euclid(last)
                } else {
                    c.clamp(0, last - 1)
                };
                mix(c as usize)
            };
            let (a, b) = (column(base as i32), column(base as i32 + 1));
            for n in 0..3 {
                let value = sum[n] / sum[3] + a[n] + (b[n] - a[n]) * fx;
                pixel[n] = value.clamp(0.0, 255.0).round() as u8;
            }
        }
    });
}
