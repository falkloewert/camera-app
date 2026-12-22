//! Streaming strip canvas planner and full-resolution Feather & Multi-Band blender.
//!
//! Key guarantees:
//! - Full native resolution by default (`output_scale = 1.0`, PM-17).
//! - Transverse spherical projection for Vertical panoramas (portrait, zero polar stretching, PM-18).
//! - Exact 2:1 equirectangular canvas for 360° Photo Spheres (Feature 1).
//! - Strip-by-strip rendering through a bounded LRU `FrameCache` with normalized-convolution
//!   2-band multi-band blending and seamless 360° horizontal wrap-around.

use std::f64::consts::{FRAC_PI_2, PI, TAU};

use crate::frame::{FrameCache, FrameCacheStats, FrameDescriptor, FrameInput};
use crate::math::{
    dir_to_yaw_pitch, sample_camera_grid, sample_rgb_bilinear, wrap_pi, CameraModel, CameraPose,
    CanvasFootprint, Mat3, OutputProjection,
};
use crate::{BlendMode, CancelGuard, CancellationToken, PanoramaMode, StitchConfig, StitchError};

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
            Ok(crop_to_covered(canvas, &cams))
        }
        PanoramaMode::Vertical => {
            let canvas = plan_vertical_projection(&cams, px_per_rad, config.max_output_width)?;
            Ok(crop_to_covered(canvas, &cams))
        }
    }
}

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

fn plan_vertical_projection(
    cams: &[CameraModel],
    mut px_per_rad: f64,
    max_output_width: Option<u32>,
) -> Result<OutputProjection, StitchError> {
    // Compute circular mean yaw of all camera optical axes as the central vertical meridian.
    let mut sum_x = 0.0f64;
    let mut sum_z = 0.0f64;
    for cam in cams {
        let fwd = cam.pixel_to_world(cam.cx, cam.cy);
        let horiz_len = (fwd.x * fwd.x + fwd.z * fwd.z).sqrt();
        if horiz_len > 1e-3 {
            sum_x += fwd.x;
            sum_z += fwd.z;
        }
    }
    let center_yaw = if sum_x * sum_x + sum_z * sum_z > 1e-8 {
        sum_x.atan2(sum_z)
    } else {
        0.0
    };
    let rot_center_yaw = Mat3::rot_yaw(center_yaw);

    // Measure transverse (alpha) and vertical sweep (beta) extents without pole distortion.
    let mut min_alpha = f64::INFINITY;
    let mut max_alpha = f64::NEG_INFINITY;
    let mut min_beta = f64::INFINITY;
    let mut max_beta = f64::NEG_INFINITY;

    for cam in cams {
        sample_camera_grid(cam, 8, |dir| {
            let q = rot_center_yaw.mul_transpose_vec(dir);
            let alpha = q.x.clamp(-1.0, 1.0).asin();
            let beta = q.y.atan2(q.z);
            min_alpha = min_alpha.min(alpha);
            max_alpha = max_alpha.max(alpha);
            min_beta = min_beta.min(beta);
            max_beta = max_beta.max(beta);
        });
    }

    // Clamp vertical sweep to 180° ([-PI/2, +PI/2]) per PM-18 spec.
    min_beta = min_beta.max(-FRAC_PI_2);
    max_beta = max_beta.min(FRAC_PI_2);
    if max_beta - min_beta < 0.05 {
        min_beta = -0.25;
        max_beta = 0.25;
    }

    let alpha_span = (max_alpha - min_alpha).clamp(0.05, PI * 0.85);
    let beta_span = (max_beta - min_beta).clamp(0.05, PI);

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
fn crop_to_covered(canvas: OutputProjection, cams: &[CameraModel]) -> OutputProjection {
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
    // Never trade most of the picture for a clean border.
    if new_w < 16
        || new_h < 16
        || u64::from(new_w) * u64::from(new_h) * 4 < u64::from(w) * u64::from(h)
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

/// Renders the entire panorama strip-by-strip into `on_strip`, strictly bounding both
/// strip-accumulator memory and cached decoded source frames to `config.memory_budget_bytes`.
#[allow(clippy::too_many_arguments)]
pub fn render_streaming_strips<F>(
    inputs: &[FrameInput],
    descriptors: &[FrameDescriptor],
    poses: &[CameraPose],
    gains: &[f32],
    projection: &OutputProjection,
    config: &StitchConfig,
    progress_cb: Option<&mut dyn FnMut(f32)>,
    on_strip: F,
) -> Result<RenderReport, StitchError>
where
    F: FnMut(&[u8], u32) -> Result<(), StitchError>,
{
    render_streaming_strips_with_cancel(
        inputs,
        descriptors,
        poses,
        gains,
        projection,
        config,
        progress_cb,
        CancelGuard::none(),
        on_strip,
    )
}

/// Cancellable variant of [`render_streaming_strips`].
#[allow(clippy::too_many_arguments)]
pub fn render_streaming_strips_cancellable<F>(
    inputs: &[FrameInput],
    descriptors: &[FrameDescriptor],
    poses: &[CameraPose],
    gains: &[f32],
    projection: &OutputProjection,
    config: &StitchConfig,
    progress_cb: Option<&mut dyn FnMut(f32)>,
    cancel: Option<&CancellationToken>,
    on_strip: F,
) -> Result<RenderReport, StitchError>
where
    F: FnMut(&[u8], u32) -> Result<(), StitchError>,
{
    render_streaming_strips_with_cancel(
        inputs,
        descriptors,
        poses,
        gains,
        projection,
        config,
        progress_cb,
        CancelGuard::single(cancel),
        on_strip,
    )
}

#[allow(clippy::too_many_arguments)]
pub(crate) fn render_streaming_strips_with_cancel<F>(
    inputs: &[FrameInput],
    descriptors: &[FrameDescriptor],
    poses: &[CameraPose],
    gains: &[f32],
    projection: &OutputProjection,
    config: &StitchConfig,
    mut progress_cb: Option<&mut dyn FnMut(f32)>,
    cancel: CancelGuard<'_>,
    mut on_strip: F,
) -> Result<RenderReport, StitchError>
where
    F: FnMut(&[u8], u32) -> Result<(), StitchError>,
{
    cancel.check()?;
    let out_w = projection.width() as usize;
    let out_h = projection.height();
    let wrap_x = projection.wraps_horizontally();

    let cams: Vec<CameraModel> = descriptors
        .iter()
        .zip(poses.iter())
        .map(|(d, &pose)| CameraModel::new(d.width, d.height, d.hfov_deg, pose))
        .collect();
    let footprints: Vec<CanvasFootprint> = cams
        .iter()
        .map(|cam| projection.frame_footprint(cam))
        .collect();

    // Estimate bytes per output row needed by strip accumulators + RGB strip buffer.
    let bytes_per_pixel_strip: u64 = match config.blend_mode {
        // acc_rgb(12) + acc_w(4) + out_rgb(3) = 19 bytes/px
        BlendMode::Feather => 19,
        // low(16) + high(16) + out_rgb(3) + local patch (~24) ≈ 59 bytes/px
        BlendMode::MultiBand => 59,
    };
    let bytes_per_row = (out_w as u64).saturating_mul(bytes_per_pixel_strip).max(1);

    // Reserve at most 35% of memory_budget_bytes for strip buffers; keep strip height a multiple
    // of 16 rows (aligns directly to JPEG 4:2:0 MCU bands!) within [16, 128].
    let strip_budget = (config.memory_budget_bytes as f64 * 0.35) as u64;
    let max_rows_by_budget = (strip_budget / bytes_per_row) as u32;
    let strip_height = ((max_rows_by_budget / 16) * 16).clamp(16, 128);

    let blur_radius: usize = match config.blend_mode {
        BlendMode::Feather => 0,
        BlendMode::MultiBand => (out_w / 140).clamp(4, 14),
    };

    let strip_working_bytes = (strip_height as u64).saturating_mul(bytes_per_row);
    let cache_budget = config
        .memory_budget_bytes
        .saturating_sub(strip_working_bytes);
    let mut cache = FrameCache::new(inputs, descriptors, cache_budget);

    // Reusable strip buffers (allocated ONCE, reused across all strips!).
    let max_strip_pixels = out_w * strip_height as usize;
    let mut low_acc = vec![[0.0f32; 4]; max_strip_pixels];
    let mut high_acc = if config.blend_mode == BlendMode::MultiBand {
        vec![[0.0f32; 4]; max_strip_pixels]
    } else {
        Vec::new()
    };
    let mut out_strip_rgb = vec![0u8; max_strip_pixels * 3];

    let mut strips_rendered = 0u32;
    let mut y0 = 0u32;

    while y0 < out_h {
        cancel.check()?;
        let y1 = (y0 + strip_height).min(out_h);
        let cur_h = (y1 - y0) as usize;
        let strip_pixels = out_w * cur_h;

        low_acc[..strip_pixels].fill([0.0; 4]);
        if config.blend_mode == BlendMode::MultiBand {
            high_acc[..strip_pixels].fill([0.0; 4]);
        }

        for i in 0..inputs.len() {
            cancel.check()?;
            let fp = footprints[i];
            if !fp.overlaps_strip(y0, y1) {
                continue;
            }
            let frame = cache.get(i)?;
            let gain = gains[i];

            match config.blend_mode {
                BlendMode::Feather => {
                    accumulate_frame_feather(
                        &frame.rgb,
                        frame.width,
                        frame.height,
                        &cams[i],
                        fp,
                        gain,
                        projection,
                        y0,
                        cur_h,
                        out_w,
                        wrap_x,
                        &mut low_acc[..strip_pixels],
                    );
                }
                BlendMode::MultiBand => {
                    accumulate_frame_multiband(
                        &frame.rgb,
                        frame.width,
                        frame.height,
                        &cams[i],
                        fp,
                        gain,
                        projection,
                        y0,
                        cur_h,
                        out_w,
                        out_h,
                        wrap_x,
                        blur_radius,
                        &mut low_acc[..strip_pixels],
                        &mut high_acc[..strip_pixels],
                    );
                }
            }
        }

        cancel.check()?;
        // Finalize strip pixels to RGB24.
        let strip_rgb = &mut out_strip_rgb[..strip_pixels * 3];
        match config.blend_mode {
            BlendMode::Feather => {
                for (p, acc) in low_acc[..strip_pixels].iter().enumerate() {
                    let dst = p * 3;
                    if acc[3] > 0.0 {
                        let inv_w = 1.0 / acc[3];
                        strip_rgb[dst] = (acc[0] * inv_w).clamp(0.0, 255.0).round() as u8;
                        strip_rgb[dst + 1] = (acc[1] * inv_w).clamp(0.0, 255.0).round() as u8;
                        strip_rgb[dst + 2] = (acc[2] * inv_w).clamp(0.0, 255.0).round() as u8;
                    } else {
                        strip_rgb[dst] = 0;
                        strip_rgb[dst + 1] = 0;
                        strip_rgb[dst + 2] = 0;
                    }
                }
            }
            BlendMode::MultiBand => {
                for p in 0..strip_pixels {
                    let dst = p * 3;
                    let lw = low_acc[p][3];
                    if lw > 0.0 {
                        let inv_lw = 1.0 / lw;
                        let hw = high_acc[p][3];
                        let inv_hw = if hw > 0.0 { 1.0 / hw } else { 0.0 };
                        for c in 0..3 {
                            let val = low_acc[p][c] * inv_lw + high_acc[p][c] * inv_hw;
                            strip_rgb[dst + c] = val.clamp(0.0, 255.0).round() as u8;
                        }
                    } else {
                        strip_rgb[dst] = 0;
                        strip_rgb[dst + 1] = 0;
                        strip_rgb[dst + 2] = 0;
                    }
                }
            }
        }

        on_strip(strip_rgb, cur_h as u32)?;
        strips_rendered += 1;
        y0 = y1;

        if let Some(cb) = progress_cb.as_deref_mut() {
            let frac = 0.2 + 0.8 * (f32::from(y0 as u16) / f32::from((out_h as u16).max(1)));
            cb(frac.clamp(0.0, 1.0));
        }
        cancel.check()?;
    }

    let cache_stats = cache.stats();
    cache.clear();

    Ok(RenderReport {
        strips_rendered,
        strip_working_bytes,
        cache_stats,
    })
}

#[allow(clippy::too_many_arguments)]
fn accumulate_frame_feather(
    rgb: &[u8],
    src_w: u32,
    src_h: u32,
    cam: &CameraModel,
    fp: CanvasFootprint,
    gain: f32,
    projection: &OutputProjection,
    strip_y0: u32,
    strip_h: usize,
    out_w: usize,
    wrap_x: bool,
    acc: &mut [[f32; 4]],
) {
    let local_y0 = fp.y_start.max(strip_y0);
    let local_y1 = fp.y_end.min(strip_y0 + strip_h as u32);

    for y in local_y0..local_y1 {
        let row_off = (y - strip_y0) as usize * out_w;
        let y_i32 = y as i32;
        for x_unwrapped in fp.x_start..fp.x_end {
            let ray = projection.output_to_world(x_unwrapped, y_i32);
            if let Some((px, py, edge_dist)) = cam.world_to_pixel(ray) {
                let sample = sample_rgb_bilinear(rgb, src_w, src_h, px, py);
                let w = (edge_dist as f32).powf(1.5) + 1e-5;
                let dst_x = if wrap_x {
                    x_unwrapped.rem_euclid(out_w as i32) as usize
                } else {
                    x_unwrapped as usize
                };
                let slot = &mut acc[row_off + dst_x];
                slot[0] += sample[0] * gain * w;
                slot[1] += sample[1] * gain * w;
                slot[2] += sample[2] * gain * w;
                slot[3] += w;
            }
        }
    }
}

/// Two-band Burt-Adelson-style multi-band blending in streaming strip coordinates.
///
/// Warps each frame into a compact local strip patch with a vertical halo of `blur_radius` rows
/// (guaranteeing seamless results across strip boundaries!), splits into smooth low-frequency and
/// crisp high-frequency components via normalized separable box blur (2 passes = triangular filter,
/// zero dark edge halos), and blends low frequencies with wide smooth feather weights while
/// blending high frequencies with sharp center-preferring weights to eliminate double-edge ghosting.
#[allow(clippy::too_many_arguments)]
fn accumulate_frame_multiband(
    rgb: &[u8],
    src_w: u32,
    src_h: u32,
    cam: &CameraModel,
    fp: CanvasFootprint,
    gain: f32,
    projection: &OutputProjection,
    strip_y0: u32,
    strip_h: usize,
    out_w: usize,
    out_h: u32,
    wrap_x: bool,
    blur_radius: usize,
    low_acc: &mut [[f32; 4]],
    high_acc: &mut [[f32; 4]],
) {
    let patch_w = fp.width();
    if patch_w == 0 {
        return;
    }

    let halo = blur_radius as i32;
    let strip_y0_i32 = strip_y0 as i32;
    let strip_y1_i32 = (strip_y0 as usize + strip_h) as i32;
    let patch_y0 = (strip_y0_i32 - halo).max(0);
    let patch_y1 = (strip_y1_i32 + halo).min(out_h as i32);
    let patch_h = (patch_y1 - patch_y0) as usize;
    let patch_len = patch_w * patch_h;

    // Each element stores [r, g, b, valid_mask (0 or 1)] and edge distance in separate compact Vec.
    let mut warped = vec![[0.0f32; 4]; patch_len];
    let mut edges = vec![0.0f32; patch_len];

    for py_idx in 0..patch_h {
        let y_i32 = patch_y0 + py_idx as i32;
        let row_off = py_idx * patch_w;
        for px_idx in 0..patch_w {
            let x_unwrapped = fp.x_start + px_idx as i32;
            let ray = projection.output_to_world(x_unwrapped, y_i32);
            if let Some((sx, sy, edge_dist)) = cam.world_to_pixel(ray) {
                let sample = sample_rgb_bilinear(rgb, src_w, src_h, sx, sy);
                warped[row_off + px_idx] =
                    [sample[0] * gain, sample[1] * gain, sample[2] * gain, 1.0];
                edges[row_off + px_idx] = edge_dist as f32;
            }
        }
    }

    // Two-pass separable box blur produces a smooth triangular low-pass filter in O(patch_len).
    let mut low = warped.clone();
    let mut tmp = vec![[0.0f32; 4]; patch_len];
    for _ in 0..2 {
        box_blur_horizontal(&low, &mut tmp, patch_w, patch_h, blur_radius);
        box_blur_vertical(&tmp, &mut low, patch_w, patch_h, blur_radius);
    }

    // Accumulate only the non-halo core rows belonging to [strip_y0 .. strip_y1].
    let core_y_start = (strip_y0_i32 - patch_y0) as usize;
    let core_y_end = core_y_start + strip_h;

    for (local_row, py_idx) in (core_y_start..core_y_end).enumerate() {
        let dst_row_off = local_row * out_w;
        let src_row_off = py_idx * patch_w;
        for px_idx in 0..patch_w {
            let idx = src_row_off + px_idx;
            let orig = warped[idx];
            if orig[3] <= 0.5 {
                continue;
            }
            let lp = low[idx];
            let lp_norm = if lp[3] > 1e-5 { 1.0 / lp[3] } else { 0.0 };
            let low_r = lp[0] * lp_norm;
            let low_g = lp[1] * lp_norm;
            let low_b = lp[2] * lp_norm;

            let high_r = orig[0] - low_r;
            let high_g = orig[1] - low_g;
            let high_b = orig[2] - low_b;

            let ed = edges[idx];
            let w_low = ed.powf(1.5) + 1e-5;
            let w_high = ed.powf(6.0) + 1e-6;

            let x_unwrapped = fp.x_start + px_idx as i32;
            let dst_x = if wrap_x {
                x_unwrapped.rem_euclid(out_w as i32) as usize
            } else {
                x_unwrapped as usize
            };
            let dst_idx = dst_row_off + dst_x;

            let la = &mut low_acc[dst_idx];
            la[0] += low_r * w_low;
            la[1] += low_g * w_low;
            la[2] += low_b * w_low;
            la[3] += w_low;

            let ha = &mut high_acc[dst_idx];
            ha[0] += high_r * w_high;
            ha[1] += high_g * w_high;
            ha[2] += high_b * w_high;
            ha[3] += w_high;
        }
    }
}

fn box_blur_horizontal(src: &[[f32; 4]], dst: &mut [[f32; 4]], w: usize, h: usize, radius: usize) {
    if radius == 0 || w == 0 {
        dst.copy_from_slice(src);
        return;
    }
    let r = radius.min(w.saturating_sub(1));
    let mut prefix = vec![[0.0f32; 4]; w + 1];
    for y in 0..h {
        let off = y * w;
        prefix[0] = [0.0; 4];
        for x in 0..w {
            let p = src[off + x];
            let prev = prefix[x];
            prefix[x + 1] = [
                prev[0] + p[0],
                prev[1] + p[1],
                prev[2] + p[2],
                prev[3] + p[3],
            ];
        }
        for x in 0..w {
            let x0 = x.saturating_sub(r);
            let x1 = (x + r + 1).min(w);
            let inv = 1.0 / (x1 - x0) as f32;
            let hi = prefix[x1];
            let lo = prefix[x0];
            dst[off + x] = [
                (hi[0] - lo[0]) * inv,
                (hi[1] - lo[1]) * inv,
                (hi[2] - lo[2]) * inv,
                (hi[3] - lo[3]) * inv,
            ];
        }
    }
}

fn box_blur_vertical(src: &[[f32; 4]], dst: &mut [[f32; 4]], w: usize, h: usize, radius: usize) {
    if radius == 0 || h == 0 {
        dst.copy_from_slice(src);
        return;
    }
    let r = radius.min(h.saturating_sub(1));
    let mut prefix = vec![[0.0f32; 4]; h + 1];
    for x in 0..w {
        prefix[0] = [0.0; 4];
        for y in 0..h {
            let p = src[y * w + x];
            let prev = prefix[y];
            prefix[y + 1] = [
                prev[0] + p[0],
                prev[1] + p[1],
                prev[2] + p[2],
                prev[3] + p[3],
            ];
        }
        for y in 0..h {
            let y0 = y.saturating_sub(r);
            let y1 = (y + r + 1).min(h);
            let inv = 1.0 / (y1 - y0) as f32;
            let hi = prefix[y1];
            let lo = prefix[y0];
            dst[y * w + x] = [
                (hi[0] - lo[0]) * inv,
                (hi[1] - lo[1]) * inv,
                (hi[2] - lo[2]) * inv,
                (hi[3] - lo[3]) * inv,
            ];
        }
    }
}
