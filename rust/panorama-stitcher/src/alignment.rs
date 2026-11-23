//! Proxy-based angular alignment, 360° loop-closure drift distribution (PM-16),
//! and global exposure/gain compensation.
//!
//! Operates strictly on small downsampled `ProxyFrame`s so RAM remains minimal even for
//! 30+ full-resolution source photos.

use std::f64::consts::PI;

use crate::frame::{FrameDescriptor, ProxyFrame};
use crate::math::{sample_luma_bilinear, wrap_pi, CameraModel, CameraPose, Vec3};
use crate::{CancelGuard, CancellationToken, PanoramaMode, StitchError};

/// Configuration for the proxy alignment and exposure-compensation pass.
#[derive(Debug, Clone)]
pub struct AlignmentConfig {
    pub enable_alignment: bool,
    pub enable_gain_compensation: bool,
    pub enable_360_loop_closure: bool,
    /// Half-width of the coarse angular search window (degrees) for ordinary neighbor pairs.
    pub search_range_deg: f64,
    /// Wider half-width (degrees) used for 360° wrap-around loop-closure pairs.
    pub loop_search_range_deg: f64,
    /// Minimum ZNCC correlation score in `[0, 1]` required to accept a pairwise match.
    pub min_zncc: f64,
}

impl Default for AlignmentConfig {
    fn default() -> Self {
        Self {
            enable_alignment: true,
            enable_gain_compensation: true,
            enable_360_loop_closure: true,
            search_range_deg: 7.0,
            loop_search_range_deg: 12.0,
            min_zncc: 0.45,
        }
    }
}

/// Output of the alignment and gain-compensation stage.
#[derive(Debug, Clone)]
pub struct AlignmentResult {
    pub poses: Vec<CameraPose>,
    pub gains: Vec<f32>,
    pub pairs_matched: usize,
    pub loop_closure_applied: bool,
    pub max_correction_deg: f64,
}

#[derive(Debug, Clone, Copy)]
struct PairConstraint {
    i: usize,
    j: usize,
    /// Visually measured `wrap_pi(yaw_j - yaw_i)` in radians.
    dyaw_rad: f64,
    /// Visually measured `pitch_j - pitch_i` in radians.
    dpitch_rad: f64,
    weight: f64,
    is_loop_closure: bool,
}

/// Runs proxy-based pairwise angular refinement, global circular pose-graph optimization,
/// and global exposure gain compensation.
pub fn align_and_compensate(
    descriptors: &[FrameDescriptor],
    proxies: &[ProxyFrame],
    mode: PanoramaMode,
    config: &AlignmentConfig,
) -> AlignmentResult {
    align_and_compensate_with_cancel(descriptors, proxies, mode, config, CancelGuard::none())
        .expect("uncancellable alignment cannot be cancelled")
}

/// Cancellable variant of [`align_and_compensate`].
pub fn align_and_compensate_cancellable(
    descriptors: &[FrameDescriptor],
    proxies: &[ProxyFrame],
    mode: PanoramaMode,
    config: &AlignmentConfig,
    cancel: Option<&CancellationToken>,
) -> Result<AlignmentResult, StitchError> {
    align_and_compensate_with_cancel(
        descriptors,
        proxies,
        mode,
        config,
        CancelGuard::single(cancel),
    )
}

pub(crate) fn align_and_compensate_with_cancel(
    descriptors: &[FrameDescriptor],
    proxies: &[ProxyFrame],
    mode: PanoramaMode,
    config: &AlignmentConfig,
    cancel: CancelGuard<'_>,
) -> Result<AlignmentResult, StitchError> {
    cancel.check()?;
    let n = descriptors.len();
    let initial_poses: Vec<CameraPose> = descriptors.iter().map(|d| d.pose).collect();
    let mut refined_poses = initial_poses.clone();
    let mut pairs_matched = 0usize;
    let mut loop_closure_applied = false;

    if n >= 2 && config.enable_alignment {
        let proxy_cams: Vec<CameraModel> = descriptors
            .iter()
            .zip(proxies.iter())
            .map(|(d, p)| CameraModel::new(p.width, p.height, d.hfov_deg, d.pose))
            .collect();

        let constraints =
            detect_and_match_pairs(descriptors, proxies, &proxy_cams, mode, config, cancel)?;
        pairs_matched = constraints.len();
        loop_closure_applied = constraints.iter().any(|c| c.is_loop_closure);

        if !constraints.is_empty() {
            refined_poses = solve_pose_graph(&initial_poses, &constraints, mode, cancel)?;
        }
    }

    cancel.check()?;
    let mut max_correction_deg = 0.0f64;
    for (init, refn) in initial_poses.iter().zip(refined_poses.iter()) {
        let dy = wrap_pi((refn.yaw_deg - init.yaw_deg).to_radians())
            .to_degrees()
            .abs();
        let dp = (refn.pitch_deg - init.pitch_deg).abs();
        max_correction_deg = max_correction_deg.max(dy).max(dp);
    }

    let gains = if n >= 2 && config.enable_gain_compensation {
        let aligned_proxy_cams: Vec<CameraModel> = descriptors
            .iter()
            .zip(proxies.iter())
            .zip(refined_poses.iter())
            .map(|((d, p), &pose)| CameraModel::new(p.width, p.height, d.hfov_deg, pose))
            .collect();
        compute_exposure_gains(proxies, &aligned_proxy_cams, cancel)?
    } else {
        vec![1.0f32; n]
    };

    Ok(AlignmentResult {
        poses: refined_poses,
        gains,
        pairs_matched,
        loop_closure_applied,
        max_correction_deg,
    })
}

fn detect_and_match_pairs(
    descriptors: &[FrameDescriptor],
    proxies: &[ProxyFrame],
    cams: &[CameraModel],
    mode: PanoramaMode,
    config: &AlignmentConfig,
    cancel: CancelGuard<'_>,
) -> Result<Vec<PairConstraint>, StitchError> {
    let n = descriptors.len();
    let mut constraints = Vec::new();

    for i in 0..n {
        cancel.check()?;
        let fwd_i = descriptors[i].pose.forward();
        let diag_i = cams[i].half_diag_rad();
        for j in (i + 1)..n {
            cancel.check()?;
            let fwd_j = descriptors[j].pose.forward();
            let diag_j = cams[j].half_diag_rad();

            // Quick cone overlap test with extra slack for sensor drift (up to ~14°).
            let angular_sep = fwd_i.dot(fwd_j).clamp(-1.0, 1.0).acos();
            let max_sep = diag_i + diag_j + 14.0_f64.to_radians();
            if angular_sep > max_sep {
                continue;
            }

            // Detect wrap-around loop-closure edge in sequential 360° sweeps.
            let is_loop_pair = config.enable_360_loop_closure
                && matches!(
                    mode,
                    PanoramaMode::Horizontal | PanoramaMode::PhotoSphere360
                )
                && n >= 4
                && (j - i) > (n / 2)
                && (descriptors[i].pose.pitch_deg - descriptors[j].pose.pitch_deg).abs() < 25.0;

            if !config.enable_360_loop_closure && is_loop_pair {
                continue;
            }

            let search_deg = if is_loop_pair {
                config.loop_search_range_deg
            } else {
                config.search_range_deg
            };

            if let Some(c) = match_pair_zncc(
                i,
                j,
                &descriptors[i],
                &descriptors[j],
                &proxies[i],
                &proxies[j],
                &cams[i],
                &cams[j],
                search_deg,
                config.min_zncc,
                is_loop_pair,
            ) {
                constraints.push(c);
            }
        }
    }

    Ok(constraints)
}

#[allow(clippy::too_many_arguments)]
fn match_pair_zncc(
    i: usize,
    j: usize,
    desc_i: &FrameDescriptor,
    desc_j: &FrameDescriptor,
    proxy_i: &ProxyFrame,
    proxy_j: &ProxyFrame,
    cam_i: &CameraModel,
    cam_j: &CameraModel,
    search_deg: f64,
    min_zncc: f64,
    is_loop_closure: bool,
) -> Option<PairConstraint> {
    // Near the zenith/nadir poles Euler yaw becomes degenerate; skip unstable pole-to-pole pairs.
    if desc_i.pose.pitch_deg.abs() > 78.0 || desc_j.pose.pitch_deg.abs() > 78.0 {
        return None;
    }

    // Collect world rays from a 16x16 grid on proxy i that fall near or inside proxy j.
    let grid = 16u32;
    let margin_x = f64::from(proxy_j.width) * 0.14;
    let margin_y = f64::from(proxy_j.height) * 0.14;
    let mut sample_rays: Vec<Vec3> = Vec::with_capacity(256);
    let mut sample_a: Vec<f32> = Vec::with_capacity(256);

    for gy in 1..grid {
        let py = (f64::from(gy) / f64::from(grid)) * f64::from(proxy_i.height - 1);
        for gx in 1..grid {
            let px = (f64::from(gx) / f64::from(grid)) * f64::from(proxy_i.width - 1);
            let ray = cam_i.pixel_to_world(px, py);
            // Loose pre-filter with extended margin so rays stay inside proxy j under candidate shifts.
            let p_c = cam_j.rot_c2w.mul_transpose_vec(ray);
            if p_c.z <= 1e-4 {
                continue;
            }
            let inv_z = cam_j.focal_px / p_c.z;
            let qx = cam_j.cx + p_c.x * inv_z;
            let qy = cam_j.cy - p_c.y * inv_z;
            if qx >= -margin_x
                && qx <= f64::from(proxy_j.width - 1) + margin_x
                && qy >= -margin_y
                && qy <= f64::from(proxy_j.height - 1) + margin_y
            {
                let val =
                    sample_luma_bilinear(&proxy_i.luma, proxy_i.width, proxy_i.height, px, py);
                sample_rays.push(ray);
                sample_a.push(val);
            }
        }
    }

    if sample_rays.len() < 24 {
        return None;
    }

    // Check texture variance in overlap region (avoid locking onto featureless sky).
    let mean_a = sample_a.iter().copied().sum::<f32>() / sample_a.len() as f32;
    let var_a = sample_a
        .iter()
        .map(|&v| {
            let d = v - mean_a;
            d * d
        })
        .sum::<f32>()
        / sample_a.len() as f32;
    if var_a < 12.0 {
        return None;
    }

    let eval_shift = |dyaw_deg: f64, dpitch_deg: f64| -> Option<(f64, usize)> {
        let cand_pose = CameraPose::new(
            desc_j.pose.yaw_deg + dyaw_deg,
            (desc_j.pose.pitch_deg + dpitch_deg).clamp(-89.0, 89.0),
            desc_j.pose.roll_deg,
        );
        let cand_cam = CameraModel::new(proxy_j.width, proxy_j.height, desc_j.hfov_deg, cand_pose);

        let mut sum_a = 0.0f64;
        let mut sum_b = 0.0f64;
        let mut pairs: [(f64, f64); 256] = [(0.0, 0.0); 256];
        let mut count = 0usize;

        for (&ray, &va) in sample_rays.iter().zip(sample_a.iter()) {
            if let Some((qx, qy, _)) = cand_cam.world_to_pixel(ray) {
                let vb = f64::from(sample_luma_bilinear(
                    &proxy_j.luma,
                    proxy_j.width,
                    proxy_j.height,
                    qx,
                    qy,
                ));
                let vaf = f64::from(va);
                if count < pairs.len() {
                    pairs[count] = (vaf, vb);
                    sum_a += vaf;
                    sum_b += vb;
                    count += 1;
                }
            }
        }

        if count < 20 {
            return None;
        }
        let inv_n = 1.0 / count as f64;
        let ma = sum_a * inv_n;
        let mb = sum_b * inv_n;

        let mut num = 0.0f64;
        let mut da2 = 0.0f64;
        let mut db2 = 0.0f64;
        for &(va, vb) in &pairs[..count] {
            let da = va - ma;
            let db = vb - mb;
            num += da * db;
            da2 += da * da;
            db2 += db * db;
        }
        let denom = (da2 * db2).sqrt();
        if denom < 1e-6 {
            return None;
        }
        Some((num / denom, count))
    };

    let mut best_dyaw = 0.0f64;
    let mut best_dpitch = 0.0f64;
    let mut best_score = f64::NEG_INFINITY;
    let mut best_count = 0usize;

    // 3-stage coarse-to-fine search: 1.0° -> 0.25° -> 0.05°
    let stages: [(f64, f64); 3] = [(search_deg, 1.0), (1.0, 0.25), (0.25, 0.05)];
    for &(radius, step) in &stages {
        let center_y = best_dyaw;
        let center_p = best_dpitch;
        let steps = (radius / step).round() as i32;
        for ip in -steps..=steps {
            let cand_p = center_p + f64::from(ip) * step;
            if cand_p.abs() > search_deg + 0.5 {
                continue;
            }
            for iy in -steps..=steps {
                let cand_y = center_y + f64::from(iy) * step;
                if cand_y.abs() > search_deg + 0.5 {
                    continue;
                }
                if let Some((score, cnt)) = eval_shift(cand_y, cand_p) {
                    if score > best_score {
                        best_score = score;
                        best_dyaw = cand_y;
                        best_dpitch = cand_p;
                        best_count = cnt;
                    }
                }
            }
        }
    }

    if best_score < min_zncc || best_count < 20 {
        return None;
    }

    let measured_yaw_j = (desc_j.pose.yaw_deg + best_dyaw).to_radians();
    let measured_yaw_i = desc_i.pose.yaw_deg.to_radians();
    let measured_dyaw = wrap_pi(measured_yaw_j - measured_yaw_i);
    let measured_dpitch =
        ((desc_j.pose.pitch_deg + best_dpitch) - desc_i.pose.pitch_deg).to_radians();

    // Weight by correlation sharpness and overlap support.
    let weight = best_score.powi(2) * (best_count as f64 / 64.0).clamp(0.5, 4.0);

    Some(PairConstraint {
        i,
        j,
        dyaw_rad: measured_dyaw,
        dpitch_rad: measured_dpitch,
        weight,
        is_loop_closure,
    })
}

/// Weighted circular Gauss-Seidel pose-graph solver.
///
/// Minimizes pairwise angular residuals across all matched overlaps (including 360° loop-closure
/// edges and cross-row spherical links) with a light anchor prior toward sensor poses.
fn solve_pose_graph(
    initial: &[CameraPose],
    constraints: &[PairConstraint],
    mode: PanoramaMode,
    cancel: CancelGuard<'_>,
) -> Result<Vec<CameraPose>, StitchError> {
    let n = initial.len();
    let mut yaws: Vec<f64> = initial
        .iter()
        .map(|p| wrap_pi(p.yaw_deg.to_radians()))
        .collect();
    let mut pitches: Vec<f64> = initial.iter().map(|p| p.pitch_deg.to_radians()).collect();

    let init_yaws = yaws.clone();
    let init_pitches = pitches.clone();

    // Build adjacency list for fast iteration.
    // Tuple: (neighbor, signed_dyaw_to_self, signed_dpitch_to_self, weight)
    // Meaning: self_yaw should equal neighbor_yaw + signed_dyaw_to_self.
    let mut adj: Vec<Vec<(usize, f64, f64, f64)>> = vec![Vec::new(); n];
    for c in constraints {
        // c states: yaw[j] - yaw[i] = dyaw_rad
        // => yaw[i] wants yaw[j] - dyaw_rad
        // => yaw[j] wants yaw[i] + dyaw_rad
        adj[c.i].push((c.j, -c.dyaw_rad, -c.dpitch_rad, c.weight));
        adj[c.j].push((c.i, c.dyaw_rad, c.dpitch_rad, c.weight));
    }

    // Weak prior anchors disconnected nodes and global frame without fighting visual constraints.
    let prior_weight = 0.02;
    let damping = 0.7;

    for _iter in 0..160 {
        cancel.check()?;
        for idx in 0..n {
            if adj[idx].is_empty() {
                continue;
            }
            let mut sum_dy = prior_weight * wrap_pi(init_yaws[idx] - yaws[idx]);
            let mut sum_dp = prior_weight * (init_pitches[idx] - pitches[idx]);
            let mut sum_w = prior_weight;

            // Anchor frame 0 slightly more strongly to keep global heading stable.
            if idx == 0 {
                let anchor_w = 0.25;
                sum_dy += anchor_w * wrap_pi(init_yaws[0] - yaws[0]);
                sum_dp += anchor_w * (init_pitches[0] - pitches[0]);
                sum_w += anchor_w;
            }

            for &(nbr, target_dy, target_dp, w) in &adj[idx] {
                let desired_yaw = wrap_pi(yaws[nbr] + target_dy);
                let desired_pitch = pitches[nbr] + target_dp;
                sum_dy += w * wrap_pi(desired_yaw - yaws[idx]);
                sum_dp += w * (desired_pitch - pitches[idx]);
                sum_w += w;
            }

            let step_y = damping * (sum_dy / sum_w);
            let step_p = damping * (sum_dp / sum_w);

            // In horizontal mode, keep pitch drift gentle unless clearly indicated.
            let pitch_scale = if mode == PanoramaMode::Horizontal {
                0.85
            } else {
                1.0
            };

            yaws[idx] = wrap_pi(yaws[idx] + step_y);
            pitches[idx] = (pitches[idx] + step_p * pitch_scale).clamp(-PI * 0.495, PI * 0.495);
        }
    }

    Ok(initial
        .iter()
        .enumerate()
        .map(|(i, p)| CameraPose {
            yaw_deg: yaws[i].to_degrees(),
            pitch_deg: pitches[i].to_degrees(),
            roll_deg: p.roll_deg,
        })
        .collect())
}

/// Computes per-frame multiplicative exposure gains in `[0.72, 1.38]` from aligned proxy overlaps.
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
                let log_ratio = (mean_j / mean_i).ln().clamp(-0.5, 0.5);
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
        .map(|lg| lg.exp().clamp(0.72, 1.38) as f32)
        .collect())
}
