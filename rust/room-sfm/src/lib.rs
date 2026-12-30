#![allow(clippy::needless_range_loop)]

pub mod ba;
pub mod exposure;
pub mod features;
pub mod io_fmt;
pub mod matching;

use glam::{DMat3, DVec3};
use rayon::prelude::*;
use std::path::Path;
use std::time::Instant;

#[derive(Debug, Clone)]
pub struct SfmReport {
    pub frames: usize,
    pub keypoints: usize,
    pub verified_pairs: usize,
    pub candidate_pairs: usize,
    pub landmarks: usize,
    pub observations: usize,
    pub landmarks_over_5m: usize,
    pub max_landmark_depth_m: f64,
    pub before_median_px: f64,
    pub before_mean_px: f64,
    pub after_median_px: f64,
    pub after_mean_px: f64,
    pub pos_correction_median_cm: f64,
    pub pos_correction_max_cm: f64,
    pub rot_correction_median_deg: f64,
    pub rot_correction_max_deg: f64,
    pub focal_scale_pct: f64,
    pub k1: f64,
    pub k2: f64,
    pub exposure_gain_min: f32,
    pub exposure_gain_max: f32,
    pub elapsed_secs: f64,
}

/// Refines ARCore camera poses, shared lens distortion (k1, k2) & focal length, equalizes
/// cross-view exposure, and triangulates multi-view 3D landmarks (including >5m far surfaces)
/// from a Nerfstudio/Brush capture directory.
pub fn refine_capture_package(in_dir: &Path, out_dir: &Path) -> Result<SfmReport, String> {
    let t0 = Instant::now();
    let (scene, mut cameras) = io_fmt::load_dataset(in_dir)?;
    if cameras.len() < 2 {
        return Err("At least 2 frames are required for pose refinement".to_string());
    }
    let orig_poses: Vec<(DMat3, DVec3)> = cameras.iter().map(|c| (c.r, c.t)).collect();
    let orig_fx = cameras[0].fx;

    let feats: Vec<features::ImageFeatures> = cameras
        .par_iter()
        .map(|cam| features::extract_features(&in_dir.join(&cam.file_path), 960, 1600))
        .collect::<Result<Vec<_>, _>>()?;
    let keypoints: usize = feats.iter().map(|f| f.keypoints.len()).sum();

    let pairs = matching::select_pairs(&cameras, 65.0, 4.5, 16);
    let pair_matches: Vec<matching::PairMatches> = pairs
        .par_iter()
        .filter_map(|&(i, j)| {
            matching::match_and_verify(&cameras[i], &cameras[j], &feats[i], &feats[j], i, j)
        })
        .collect();

    let gains = exposure::estimate_exposure_gains(cameras.len(), &feats, &pair_matches);
    let exposure_gain_min = gains.iter().map(|g| g.g).fold(f32::INFINITY, f32::min);
    let exposure_gain_max = gains.iter().map(|g| g.g).fold(f32::NEG_INFINITY, f32::max);

    let raw_tracks = matching::build_tracks(cameras.len(), &feats, &pair_matches);
    let mut tracks = ba::triangulate_tracks(&cameras, &feats, &raw_tracks, 1.5, 25.0);
    let (before_median_px, before_mean_px, _) = ba::reprojection_stats(&cameras, &feats, &tracks);

    if !tracks.is_empty() {
        // Pass 1: poses + 3D points (fixes gross ARCore drift).
        ba::bundle_adjust(
            &mut cameras,
            &orig_poses,
            orig_fx,
            &feats,
            &mut tracks,
            18,
            3.0,
            0.08,
            false,
        );
        // Re-triangulate with cleaned poses, then Pass 2: joint poses + shared focal/k1/k2 + points.
        tracks = ba::triangulate_tracks(&cameras, &feats, &raw_tracks, 1.5, 4.0);
        ba::bundle_adjust(
            &mut cameras,
            &orig_poses,
            orig_fx,
            &feats,
            &mut tracks,
            22,
            1.5,
            0.05,
            true,
        );
        ba::filter_track_outliers(&cameras, &feats, &mut tracks, 2.5);
    }
    let (after_median_px, after_mean_px, observations) =
        ba::reprojection_stats(&cameras, &feats, &tracks);

    let mut pos_deltas = Vec::with_capacity(cameras.len());
    let mut ang_deltas = Vec::with_capacity(cameras.len());
    for (cam, (r0, t0_v)) in cameras.iter().zip(orig_poses.iter()) {
        let eye_new = -(cam.r.transpose() * cam.t);
        let eye_old = -(r0.transpose() * *t0_v);
        pos_deltas.push((eye_new - eye_old).length() * 100.0);
        let dr = cam.r * r0.transpose();
        let tr = ((dr.x_axis.x + dr.y_axis.y + dr.z_axis.z - 1.0) * 0.5).clamp(-1.0, 1.0);
        ang_deltas.push(tr.acos().to_degrees());
    }
    pos_deltas.sort_by(f64::total_cmp);
    ang_deltas.sort_by(f64::total_cmp);

    let mut max_depth = 0.0f64;
    let mut over_5m = 0usize;
    for tr in &tracks {
        let mut d_min = f64::MAX;
        for &(ci, _) in &tr.obs {
            let pc = cameras[ci].r * tr.xyz + cameras[ci].t;
            if pc.z < d_min {
                d_min = pc.z;
            }
        }
        if d_min > max_depth {
            max_depth = d_min;
        }
        if d_min > 5.0 {
            over_5m += 1;
        }
    }

    io_fmt::write_refined_dataset(
        in_dir,
        out_dir,
        &scene,
        &cameras,
        &orig_poses,
        &feats,
        &tracks,
        &gains,
    )?;

    Ok(SfmReport {
        frames: cameras.len(),
        keypoints,
        verified_pairs: pair_matches.len(),
        candidate_pairs: pairs.len(),
        landmarks: tracks.len(),
        observations,
        landmarks_over_5m: over_5m,
        max_landmark_depth_m: max_depth,
        before_median_px,
        before_mean_px,
        after_median_px,
        after_mean_px,
        pos_correction_median_cm: pos_deltas[pos_deltas.len() / 2],
        pos_correction_max_cm: *pos_deltas.last().unwrap_or(&0.0),
        rot_correction_median_deg: ang_deltas[ang_deltas.len() / 2],
        rot_correction_max_deg: *ang_deltas.last().unwrap_or(&0.0),
        focal_scale_pct: ((cameras[0].fx / orig_fx) - 1.0) * 100.0,
        k1: cameras[0].k1,
        k2: cameras[0].k2,
        exposure_gain_min,
        exposure_gain_max,
        elapsed_secs: t0.elapsed().as_secs_f64(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::features::{ImageFeatures, Keypoint};
    use crate::io_fmt::Camera;
    use crate::matching::PairMatches;

    fn make_cam(eye: DVec3, look_at: DVec3, fx: f64, k1: f64, k2: f64) -> Camera {
        let fwd = (look_at - eye).normalize();
        let right = fwd.cross(DVec3::Y).normalize();
        let up = right.cross(fwd);
        let r = DMat3::from_cols(right, -up, fwd).transpose();
        let t = -(r * eye);
        Camera {
            file_path: String::new(),
            w: 1920,
            h: 1080,
            fx,
            fy: fx,
            cx: 960.0,
            cy: 540.0,
            k1,
            k2,
            r,
            t,
        }
    }

    #[test]
    fn bundle_adjustment_removes_arcore_drift_and_triangulates_far_vault() {
        let true_cams: Vec<Camera> = (0..8)
            .map(|i| {
                let x = (i as f64 - 3.5) * 0.45;
                let y = 1.5 + 0.15 * (i as f64 * 0.8).sin();
                make_cam(
                    DVec3::new(x, y, 0.0),
                    DVec3::new(0.0, 4.0, -14.0),
                    1400.0,
                    0.0,
                    0.0,
                )
            })
            .collect();

        let mut true_pts = Vec::new();
        for ix in -4..=4 {
            for iy in 0..=4 {
                true_pts.push(DVec3::new(ix as f64 * 1.1, 1.0 + iy as f64 * 1.4, -18.0));
                true_pts.push(DVec3::new(ix as f64 * 0.6, 0.8 + iy as f64 * 0.6, -4.5));
            }
        }

        let mut feats: Vec<ImageFeatures> = (0..true_cams.len())
            .map(|_| ImageFeatures {
                keypoints: Vec::new(),
            })
            .collect();
        let mut raw_tracks = Vec::new();
        for &pt in &true_pts {
            let mut obs = Vec::new();
            for (ci, cam) in true_cams.iter().enumerate() {
                if let Some((u, v, z)) = cam.project(pt) {
                    if z > 0.5 && u > 10.0 && u < 1910.0 && v > 10.0 && v < 1070.0 {
                        let ki = feats[ci].keypoints.len();
                        feats[ci].keypoints.push(Keypoint {
                            x: u,
                            y: v,
                            rgb: [128, 128, 128],
                            patch_rgb: [0.3, 0.3, 0.3],
                            desc: [0.0; 128],
                        });
                        obs.push((ci, ki));
                    }
                }
            }
            if obs.len() >= 3 {
                raw_tracks.push(obs);
            }
        }

        let mut drifted = true_cams.clone();
        for (i, cam) in drifted.iter_mut().enumerate().skip(1) {
            let s = if i % 2 == 0 { 1.0 } else { -1.0 };
            let angle = 0.018 * s * ((i % 3 + 1) as f64 * 0.45);
            let dr = DMat3::from_rotation_y(angle) * DMat3::from_rotation_x(angle * 0.5);
            let eye_drifted = cam.eye() + DVec3::new(0.03 * s, 0.015 * s, -0.02 * s);
            cam.r = dr * cam.r;
            cam.t = -(cam.r * eye_drifted);
        }
        let orig_poses: Vec<(DMat3, DVec3)> = drifted.iter().map(|c| (c.r, c.t)).collect();

        let mut tracks = ba::triangulate_tracks(&drifted, &feats, &raw_tracks, 1.0, 60.0);
        assert!(tracks.len() > 40);
        let (before_med, _, _) = ba::reprojection_stats(&drifted, &feats, &tracks);
        assert!(before_med > 2.5);

        ba::bundle_adjust(
            &mut drifted,
            &orig_poses,
            1400.0,
            &feats,
            &mut tracks,
            25,
            3.0,
            0.12,
            false,
        );
        let (after_med, after_mean, _) = ba::reprojection_stats(&drifted, &feats, &tracks);
        assert!(after_med < 0.35 && after_mean < 0.5);

        let far_count = tracks
            .iter()
            .filter(|tr| (drifted[0].r * tr.xyz + drifted[0].t).z > 15.0)
            .count();
        assert!(far_count >= 15);
    }

    #[test]
    fn bundle_adjustment_recovers_radial_distortion_and_focal_scale() {
        let true_fx = 1428.0; // +2% vs initial 1400
        let true_k1 = -0.10;
        let true_k2 = 0.03;
        let true_cams: Vec<Camera> = (0..10)
            .map(|i| {
                let ang = (i as f64 - 4.5) * 0.18;
                let eye = DVec3::new(
                    ang.sin() * 1.4,
                    1.4 + 0.1 * (i as f64).cos(),
                    ang.cos() * 0.5,
                );
                make_cam(eye, DVec3::new(0.0, 1.4, -3.5), true_fx, true_k1, true_k2)
            })
            .collect();

        let mut true_pts = Vec::new();
        for ix in -5i32..=5 {
            for iy in -3i32..=3 {
                let z = -3.0 - ((ix + iy).abs() % 3) as f64 * 0.8;
                true_pts.push(DVec3::new(ix as f64 * 0.55, 1.4 + iy as f64 * 0.45, z));
            }
        }

        let mut feats: Vec<ImageFeatures> = (0..true_cams.len())
            .map(|_| ImageFeatures {
                keypoints: Vec::new(),
            })
            .collect();
        let mut raw_tracks = Vec::new();
        for &pt in &true_pts {
            let mut obs = Vec::new();
            for (ci, cam) in true_cams.iter().enumerate() {
                if let Some((u, v, z)) = cam.project(pt) {
                    if z > 0.5 && u > 10.0 && u < 1910.0 && v > 10.0 && v < 1070.0 {
                        let ki = feats[ci].keypoints.len();
                        feats[ci].keypoints.push(Keypoint {
                            x: u,
                            y: v,
                            rgb: [128, 128, 128],
                            patch_rgb: [0.3, 0.3, 0.3],
                            desc: [0.0; 128],
                        });
                        obs.push((ci, ki));
                    }
                }
            }
            if obs.len() >= 3 {
                raw_tracks.push(obs);
            }
        }

        // Start with pinhole (k1=0, k2=0) and 2% wrong focal length + slight pose drift.
        let mut est = true_cams.clone();
        for (i, cam) in est.iter_mut().enumerate() {
            cam.fx = 1400.0;
            cam.fy = 1400.0;
            cam.k1 = 0.0;
            cam.k2 = 0.0;
            if i > 0 {
                let s = if i % 2 == 0 { 1.0 } else { -1.0 };
                let eye = cam.eye() + DVec3::new(0.015 * s, -0.01 * s, 0.01 * s);
                cam.t = -(cam.r * eye);
            }
        }
        let orig_poses: Vec<(DMat3, DVec3)> = est.iter().map(|c| (c.r, c.t)).collect();
        let mut tracks = ba::triangulate_tracks(&est, &feats, &raw_tracks, 1.5, 80.0);
        let (before_med, _, _) = ba::reprojection_stats(&est, &feats, &tracks);
        assert!(
            before_med > 2.0,
            "expected distortion error > 2px, got {before_med}"
        );

        ba::bundle_adjust(
            &mut est,
            &orig_poses,
            1400.0,
            &feats,
            &mut tracks,
            30,
            3.0,
            0.10,
            true,
        );
        let (after_med, _, _) = ba::reprojection_stats(&est, &feats, &tracks);
        assert!(
            after_med < 0.4,
            "expected sub-pixel convergence, got {after_med:.3}"
        );
        assert!(
            (est[0].k1 - true_k1).abs() < 0.03,
            "expected k1 near {true_k1}, got {}",
            est[0].k1
        );
    }

    #[test]
    fn exposure_normalization_removes_brightness_flicker() {
        // 5 cameras observing 12 shared patches with artificial exposure scales [0.7, 0.85, 1.0, 1.2, 1.4].
        let scales = [0.7f32, 0.85, 1.0, 1.2, 1.4];
        let feats: Vec<ImageFeatures> = scales
            .iter()
            .map(|&s| ImageFeatures {
                keypoints: (0..12)
                    .map(|k| {
                        let base = 0.25 + 0.02 * k as f32;
                        Keypoint {
                            x: k as f64 * 10.0,
                            y: 100.0,
                            rgb: [128, 128, 128],
                            patch_rgb: [base * s, base * s, base * s],
                            desc: [0.0; 128],
                        }
                    })
                    .collect(),
            })
            .collect();
        let mut pairs = Vec::new();
        for i in 0..4 {
            pairs.push(PairMatches {
                i,
                j: i + 1,
                matches: (0..12).map(|k| (k, k)).collect(),
            });
        }
        let gains = exposure::estimate_exposure_gains(5, &feats, &pairs);
        // After multiplying each camera's scale by its gain, all 5 effective brightnesses must match closely.
        let eff: Vec<f32> = scales
            .iter()
            .zip(gains.iter())
            .map(|(s, g)| s * g.g)
            .collect();
        let min_e = eff.iter().copied().fold(f32::INFINITY, f32::min);
        let max_e = eff.iter().copied().fold(f32::NEG_INFINITY, f32::max);
        assert!(
            (max_e / min_e) < 1.05,
            "expected equalized brightness ratio < 1.05, got {:.3} ({eff:?})",
            max_e / min_e
        );
    }
}
