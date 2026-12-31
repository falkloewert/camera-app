use crate::features::ImageFeatures;
use crate::io_fmt::Camera;
use glam::{DMat3, DVec3};

type ObsBlock = (usize, usize, [[f64; 3]; 6]);

#[derive(Debug, Clone)]
pub struct Track3D {
    pub xyz: DVec3,
    pub obs: Vec<(usize, usize)>,
}

/// Computes `(u, v, du_dp, dv_dp, xd, yd, xn, yn, r2)` under the OpenCV radial distortion model.
#[inline]
fn project_and_deriv(cam: &Camera, p: DVec3) -> (f64, f64, DVec3, DVec3, f64, f64, f64, f64, f64) {
    let inv_z = 1.0 / p.z;
    let xn = p.x * inv_z;
    let yn = p.y * inv_z;
    let r2 = xn * xn + yn * yn;
    let rad = 1.0 + cam.k1 * r2 + cam.k2 * r2 * r2;
    let drad_dr2 = cam.k1 + 2.0 * cam.k2 * r2;
    let xd = rad * xn;
    let yd = rad * yn;
    let u = cam.fx * xd + cam.cx;
    let v = cam.fy * yd + cam.cy;

    let dxd_dxn = rad + 2.0 * xn * xn * drad_dr2;
    let dxd_dyn = 2.0 * xn * yn * drad_dr2;
    let dyd_dxn = dxd_dyn;
    let dyd_dyn = rad + 2.0 * yn * yn * drad_dr2;

    let du_dp = DVec3::new(
        cam.fx * dxd_dxn * inv_z,
        cam.fx * dxd_dyn * inv_z,
        -cam.fx * (dxd_dxn * xn + dxd_dyn * yn) * inv_z,
    );
    let dv_dp = DVec3::new(
        cam.fy * dyd_dxn * inv_z,
        cam.fy * dyd_dyn * inv_z,
        -cam.fy * (dyd_dxn * xn + dyd_dyn * yn) * inv_z,
    );
    (u, v, du_dp, dv_dp, xd, yd, xn, yn, r2)
}

/// Multi-view linear triangulation (normal equations) + 4 Gauss-Newton steps per track.
pub fn triangulate_tracks(
    cams: &[Camera],
    feats: &[ImageFeatures],
    raw_tracks: &[Vec<(usize, usize)>],
    min_parallax_deg: f64,
    max_reproj_px: f64,
) -> Vec<Track3D> {
    let min_cos = min_parallax_deg.to_radians().cos();
    let mut out = Vec::new();
    for obs in raw_tracks {
        let Some(mut xyz) = linear_triangulate(cams, feats, obs) else {
            continue;
        };
        for _ in 0..4 {
            let mut h = DMat3::ZERO;
            let mut g = DVec3::ZERO;
            let mut ok = true;
            for &(ci, ki) in obs {
                let cam = &cams[ci];
                let kp = &feats[ci].keypoints[ki];
                let p = cam.r * xyz + cam.t;
                if p.z < 0.2 {
                    ok = false;
                    break;
                }
                let (u, v, du_dp, dv_dp, ..) = project_and_deriv(cam, p);
                let rx = u - kp.x;
                let ry = v - kp.y;
                let ju = cam.r.transpose() * du_dp;
                let jv = cam.r.transpose() * dv_dp;
                h += outer3(ju, ju) + outer3(jv, jv);
                g += ju * rx + jv * ry;
            }
            if !ok {
                break;
            }
            h += DMat3::IDENTITY * 1e-4;
            if h.determinant().abs() < 1e-12 {
                break;
            }
            let step = -(h.inverse() * g);
            xyz += step;
            if step.length_squared() < 1e-10 {
                break;
            }
        }

        let mut valid = true;
        let mut rays = Vec::with_capacity(obs.len());
        for &(ci, ki) in obs {
            let cam = &cams[ci];
            let kp = &feats[ci].keypoints[ki];
            let Some((u, v, z)) = cam.project(xyz) else {
                valid = false;
                break;
            };
            if !(0.25..=45.0).contains(&z) {
                valid = false;
                break;
            }
            let err = ((u - kp.x).powi(2) + (v - kp.y).powi(2)).sqrt();
            if err > max_reproj_px {
                valid = false;
                break;
            }
            rays.push((xyz - cam.eye()).normalize());
        }
        if !valid {
            continue;
        }
        let mut has_parallax = false;
        'par: for a in 0..rays.len() {
            for b in (a + 1)..rays.len() {
                if rays[a].dot(rays[b]) < min_cos {
                    has_parallax = true;
                    break 'par;
                }
            }
        }
        if has_parallax {
            out.push(Track3D {
                xyz,
                obs: obs.clone(),
            });
        }
    }
    out
}

fn linear_triangulate(
    cams: &[Camera],
    feats: &[ImageFeatures],
    obs: &[(usize, usize)],
) -> Option<DVec3> {
    let mut ata = DMat3::ZERO;
    let mut atb = DVec3::ZERO;
    for &(ci, ki) in obs {
        let cam = &cams[ci];
        let kp = &feats[ci].keypoints[ki];
        let xn = (kp.x - cam.cx) / cam.fx;
        let yn = (kp.y - cam.cy) / cam.fy;
        let r0 = DVec3::new(cam.r.x_axis.x, cam.r.y_axis.x, cam.r.z_axis.x);
        let r1 = DVec3::new(cam.r.x_axis.y, cam.r.y_axis.y, cam.r.z_axis.y);
        let r2 = DVec3::new(cam.r.x_axis.z, cam.r.y_axis.z, cam.r.z_axis.z);
        let a1 = r0 - xn * r2;
        let b1 = xn * cam.t.z - cam.t.x;
        let a2 = r1 - yn * r2;
        let b2 = yn * cam.t.z - cam.t.y;
        ata += outer3(a1, a1) + outer3(a2, a2);
        atb += a1 * b1 + a2 * b2;
    }
    if ata.determinant().abs() < 1e-10 {
        return None;
    }
    Some(ata.inverse() * atb)
}

pub fn reprojection_stats(
    cams: &[Camera],
    feats: &[ImageFeatures],
    tracks: &[Track3D],
) -> (f64, f64, usize) {
    let mut errs = Vec::new();
    for tr in tracks {
        for &(ci, ki) in &tr.obs {
            if let Some((u, v, _)) = cams[ci].project(tr.xyz) {
                let kp = &feats[ci].keypoints[ki];
                errs.push(((u - kp.x).powi(2) + (v - kp.y).powi(2)).sqrt());
            }
        }
    }
    if errs.is_empty() {
        return (0.0, 0.0, 0);
    }
    errs.sort_by(f64::total_cmp);
    let mean = errs.iter().sum::<f64>() / errs.len() as f64;
    (errs[errs.len() / 2], mean, errs.len())
}

pub fn filter_track_outliers(
    cams: &[Camera],
    feats: &[ImageFeatures],
    tracks: &mut Vec<Track3D>,
    max_err_px: f64,
) {
    tracks.retain_mut(|tr| {
        tr.obs.retain(|&(ci, ki)| {
            if let Some((u, v, z)) = cams[ci].project(tr.xyz) {
                let kp = &feats[ci].keypoints[ki];
                let e = ((u - kp.x).powi(2) + (v - kp.y).powi(2)).sqrt();
                z > 0.25 && z < 45.0 && e <= max_err_px
            } else {
                false
            }
        });
        tr.obs.len() >= 2
    });
}

/// Schur-Complement Levenberg-Marquardt Sparse Bundle Adjustment.
/// Jointly optimizes all 6-DoF camera poses, 3D landmarks, and optionally shared lens intrinsics
/// `(focal_scale, k1, k2)` with Huber robust loss and a soft metric ARCore prior.
#[allow(clippy::too_many_arguments)]
pub fn bundle_adjust(
    cams: &mut [Camera],
    orig_poses: &[(DMat3, DVec3)],
    orig_fx: f64,
    feats: &[ImageFeatures],
    tracks: &mut [Track3D],
    max_iters: usize,
    huber_delta: f64,
    arcore_prior_sigma_m: f64,
    optimize_intrinsics: bool,
) {
    let nc = cams.len();
    let intr_off = nc * 6;
    let dim = if optimize_intrinsics {
        intr_off + 3
    } else {
        intr_off
    };
    let orig_eyes: Vec<DVec3> = orig_poses
        .iter()
        .map(|(r, t)| -(r.transpose() * *t))
        .collect();
    let prior_w_pos = 1.0 / (arcore_prior_sigma_m * arcore_prior_sigma_m);
    let prior_w_rot = 1.0 / (0.08 * 0.08);
    // Gentle priors on shared intrinsics: focal +/-3%, k1 +/-0.25, k2 +/-0.20
    let prior_w_f = 1.0 / (0.03 * 0.03);
    let prior_w_k1 = 1.0 / (0.25 * 0.25);
    let prior_w_k2 = 1.0 / (0.20 * 0.20);

    let mut lambda = 1e-2f64;
    let mut prev_cost = total_cost(
        cams,
        &orig_eyes,
        orig_poses,
        orig_fx,
        feats,
        tracks,
        huber_delta,
        prior_w_pos,
        prior_w_rot,
        optimize_intrinsics,
        (prior_w_f, prior_w_k1, prior_w_k2),
    );

    for _iter in 0..max_iters {
        let mut s_mat = vec![0.0f64; dim * dim];
        let mut rhs = vec![0.0f64; dim];

        let mut v_inv_list = Vec::with_capacity(tracks.len());
        let mut gp_list = Vec::with_capacity(tracks.len());
        // Each observation entry holds (var_offset, block_len, W_block_rows)
        let mut w_list: Vec<Vec<ObsBlock>> = Vec::with_capacity(tracks.len());

        // Soft ARCore metric prior on camera poses
        for ci in 0..nc {
            let p_err = cams[ci].r * orig_eyes[ci] + cams[ci].t;
            let re = cams[ci].r * orig_eyes[ci];
            let j_pos = [
                [0.0, re.z, -re.y, 1.0, 0.0, 0.0],
                [-re.z, 0.0, re.x, 0.0, 1.0, 0.0],
                [re.y, -re.x, 0.0, 0.0, 0.0, 1.0],
            ];
            let r_vec = [p_err.x, p_err.y, p_err.z];
            let off = ci * 6;
            for k in 0..3 {
                for a in 0..6 {
                    rhs[off + a] -= prior_w_pos * j_pos[k][a] * r_vec[k];
                    for b in 0..6 {
                        s_mat[(off + a) * dim + (off + b)] +=
                            prior_w_pos * j_pos[k][a] * j_pos[k][b];
                    }
                }
            }
            let dr = cams[ci].r * orig_poses[ci].0.transpose();
            let w_err = so3_log(dr);
            for a in 0..3 {
                rhs[off + a] -= prior_w_rot * [w_err.x, w_err.y, w_err.z][a];
                s_mat[(off + a) * dim + (off + a)] += prior_w_rot;
            }
        }

        // Soft priors on shared intrinsics
        if optimize_intrinsics && !cams.is_empty() {
            let f_err = (cams[0].fx / orig_fx) - 1.0;
            let k1_err = cams[0].k1;
            let k2_err = cams[0].k2;
            rhs[intr_off] -= prior_w_f * f_err;
            s_mat[intr_off * dim + intr_off] += prior_w_f;
            rhs[intr_off + 1] -= prior_w_k1 * k1_err;
            s_mat[(intr_off + 1) * dim + (intr_off + 1)] += prior_w_k1;
            rhs[intr_off + 2] -= prior_w_k2 * k2_err;
            s_mat[(intr_off + 2) * dim + (intr_off + 2)] += prior_w_k2;
        }

        // Accumulate observations & form Schur complement per 3D landmark
        for tr in tracks.iter() {
            let mut v_mat = DMat3::ZERO;
            let mut g_p = DVec3::ZERO;
            let mut w_obs: Vec<ObsBlock> =
                Vec::with_capacity(tr.obs.len() * if optimize_intrinsics { 2 } else { 1 });

            for &(ci, ki) in &tr.obs {
                let cam = &cams[ci];
                let kp = &feats[ci].keypoints[ki];
                let p = cam.r * tr.xyz + cam.t;
                if p.z < 0.15 {
                    continue;
                }
                let (u, v, du_dp, dv_dp, xd, yd, xn, yn, r2) = project_and_deriv(cam, p);
                let rx = u - kp.x;
                let ry = v - kp.y;
                let err = (rx * rx + ry * ry).sqrt();
                let w = if err <= huber_delta {
                    1.0
                } else {
                    huber_delta / err
                };

                let ju_p = cam.r.transpose() * du_dp;
                let jv_p = cam.r.transpose() * dv_dp;

                let ju_c = [
                    du_dp.y * (-p.z) + du_dp.z * p.y,
                    du_dp.x * p.z + du_dp.z * (-p.x),
                    du_dp.x * (-p.y) + du_dp.y * p.x,
                    du_dp.x,
                    du_dp.y,
                    du_dp.z,
                ];
                let jv_c = [
                    dv_dp.y * (-p.z) + dv_dp.z * p.y,
                    dv_dp.x * p.z + dv_dp.z * (-p.x),
                    dv_dp.x * (-p.y) + dv_dp.y * p.x,
                    dv_dp.x,
                    dv_dp.y,
                    dv_dp.z,
                ];

                // Camera block U_i
                let off = ci * 6;
                for a in 0..6 {
                    rhs[off + a] -= w * (ju_c[a] * rx + jv_c[a] * ry);
                    for b in 0..6 {
                        s_mat[(off + a) * dim + (off + b)] +=
                            w * (ju_c[a] * ju_c[b] + jv_c[a] * jv_c[b]);
                    }
                }

                // Point block V_j
                v_mat += (outer3(ju_p, ju_p) + outer3(jv_p, jv_p)) * w;
                g_p += (ju_p * rx + jv_p * ry) * w;

                let jup_a = [ju_p.x, ju_p.y, ju_p.z];
                let jvp_a = [jv_p.x, jv_p.y, jv_p.z];
                let mut wij = [[0.0f64; 3]; 6];
                for a in 0..6 {
                    for b in 0..3 {
                        wij[a][b] = w * (ju_c[a] * jup_a[b] + jv_c[a] * jvp_a[b]);
                    }
                }
                w_obs.push((off, 6, wij));

                if optimize_intrinsics {
                    let ju_i = [cam.fx * xd, cam.fx * xn * r2, cam.fx * xn * r2 * r2];
                    let jv_i = [cam.fy * yd, cam.fy * yn * r2, cam.fy * yn * r2 * r2];

                    // Intrinsics diagonal & cross camera-intrinsics terms
                    for a in 0..3 {
                        rhs[intr_off + a] -= w * (ju_i[a] * rx + jv_i[a] * ry);
                        for b in 0..3 {
                            s_mat[(intr_off + a) * dim + (intr_off + b)] +=
                                w * (ju_i[a] * ju_i[b] + jv_i[a] * jv_i[b]);
                        }
                        for b in 0..6 {
                            let val = w * (ju_i[a] * ju_c[b] + jv_i[a] * jv_c[b]);
                            s_mat[(intr_off + a) * dim + (off + b)] += val;
                            s_mat[(off + b) * dim + (intr_off + a)] += val;
                        }
                    }

                    // Intrinsics-point cross term W_intr_j (3x3 packed in top 3 rows)
                    let mut w_intr = [[0.0f64; 3]; 6];
                    for a in 0..3 {
                        for b in 0..3 {
                            w_intr[a][b] = w * (ju_i[a] * jup_a[b] + jv_i[a] * jvp_a[b]);
                        }
                    }
                    w_obs.push((intr_off, 3, w_intr));
                }
            }

            v_mat += DMat3::IDENTITY * (lambda + 1e-4);
            let det = v_mat.determinant();
            let v_inv = if det.abs() > 1e-12 {
                v_mat.inverse()
            } else {
                DMat3::ZERO
            };

            let vinv_gp = v_inv * g_p;
            let vinv_gp_a = [vinv_gp.x, vinv_gp.y, vinv_gp.z];
            let mut w_vinv: Vec<ObsBlock> = Vec::with_capacity(w_obs.len());
            for &(off, len, wij) in &w_obs {
                let mut y = [[0.0f64; 3]; 6];
                for a in 0..len {
                    let row_v = DVec3::new(wij[a][0], wij[a][1], wij[a][2]);
                    let prod = v_inv * row_v;
                    y[a] = [prod.x, prod.y, prod.z];
                    rhs[off + a] += wij[a][0] * vinv_gp_a[0]
                        + wij[a][1] * vinv_gp_a[1]
                        + wij[a][2] * vinv_gp_a[2];
                }
                w_vinv.push((off, len, y));
            }
            for idx_a in 0..w_obs.len() {
                let (off_i, len_i, y_a) = w_vinv[idx_a];
                for idx_b in 0..w_obs.len() {
                    let (off_j, len_j, w_b) = w_obs[idx_b];
                    for a in 0..len_i {
                        for b in 0..len_j {
                            let dot = y_a[a][0] * w_b[b][0]
                                + y_a[a][1] * w_b[b][1]
                                + y_a[a][2] * w_b[b][2];
                            s_mat[(off_i + a) * dim + (off_j + b)] -= dot;
                        }
                    }
                }
            }

            v_inv_list.push(v_inv);
            gp_list.push(g_p);
            w_list.push(w_obs);
        }

        for d in 0..dim {
            let diag = s_mat[d * dim + d];
            s_mat[d * dim + d] = diag + lambda * diag.abs().max(1.0) + 1e-4;
        }

        let Some(delta_c) = solve_cholesky(&mut s_mat, &rhs, dim) else {
            lambda *= 10.0;
            continue;
        };

        let mut trial_cams = cams.to_vec();
        let (df_scale, dk1, dk2) = if optimize_intrinsics {
            (
                delta_c[intr_off].clamp(-0.04, 0.04),
                delta_c[intr_off + 1].clamp(-0.15, 0.15),
                delta_c[intr_off + 2].clamp(-0.15, 0.15),
            )
        } else {
            (0.0, 0.0, 0.0)
        };
        for ci in 0..nc {
            let off = ci * 6;
            let omega = DVec3::new(delta_c[off], delta_c[off + 1], delta_c[off + 2]);
            let dt = DVec3::new(delta_c[off + 3], delta_c[off + 4], delta_c[off + 5]);
            let dr = so3_exp(omega);
            trial_cams[ci].r = dr * trial_cams[ci].r;
            trial_cams[ci].t += dt;
            if optimize_intrinsics {
                trial_cams[ci].fx *= 1.0 + df_scale;
                trial_cams[ci].fy *= 1.0 + df_scale;
                trial_cams[ci].k1 = (trial_cams[ci].k1 + dk1).clamp(-0.45, 0.45);
                trial_cams[ci].k2 = (trial_cams[ci].k2 + dk2).clamp(-0.35, 0.35);
            }
        }
        let mut trial_tracks = tracks.to_vec();
        for (ti, tr) in trial_tracks.iter_mut().enumerate() {
            let mut wt_dc = DVec3::ZERO;
            for &(off, len, wij) in &w_list[ti] {
                let mut v = [0.0f64; 3];
                for a in 0..len {
                    let dca = delta_c[off + a];
                    v[0] += wij[a][0] * dca;
                    v[1] += wij[a][1] * dca;
                    v[2] += wij[a][2] * dca;
                }
                wt_dc += DVec3::new(v[0], v[1], v[2]);
            }
            let dp = -(v_inv_list[ti] * (gp_list[ti] + wt_dc));
            tr.xyz += dp;
        }

        let new_cost = total_cost(
            &trial_cams,
            &orig_eyes,
            orig_poses,
            orig_fx,
            feats,
            &trial_tracks,
            huber_delta,
            prior_w_pos,
            prior_w_rot,
            optimize_intrinsics,
            (prior_w_f, prior_w_k1, prior_w_k2),
        );

        if new_cost < prev_cost {
            cams.clone_from_slice(&trial_cams);
            tracks.clone_from_slice(&trial_tracks);
            let rel_improv = (prev_cost - new_cost) / prev_cost.max(1e-9);
            prev_cost = new_cost;
            lambda = (lambda * 0.35).max(1e-6);
            if rel_improv < 1e-5 {
                break;
            }
        } else {
            lambda = (lambda * 5.0).min(1e6);
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn total_cost(
    cams: &[Camera],
    orig_eyes: &[DVec3],
    orig_poses: &[(DMat3, DVec3)],
    orig_fx: f64,
    feats: &[ImageFeatures],
    tracks: &[Track3D],
    huber_delta: f64,
    prior_w_pos: f64,
    prior_w_rot: f64,
    optimize_intrinsics: bool,
    intr_priors: (f64, f64, f64),
) -> f64 {
    let mut cost = 0.0;
    for (ci, cam) in cams.iter().enumerate() {
        let p_err = cam.r * orig_eyes[ci] + cam.t;
        cost += 0.5 * prior_w_pos * p_err.length_squared();
        let w_err = so3_log(cam.r * orig_poses[ci].0.transpose());
        cost += 0.5 * prior_w_rot * w_err.length_squared();
    }
    if optimize_intrinsics && !cams.is_empty() {
        let (wf, wk1, wk2) = intr_priors;
        let f_err = (cams[0].fx / orig_fx) - 1.0;
        cost += 0.5 * wf * f_err * f_err
            + 0.5 * wk1 * cams[0].k1 * cams[0].k1
            + 0.5 * wk2 * cams[0].k2 * cams[0].k2;
    }
    for tr in tracks {
        for &(ci, ki) in &tr.obs {
            let cam = &cams[ci];
            let Some((u, v, z)) = cam.project(tr.xyz) else {
                cost += 500.0;
                continue;
            };
            if z < 0.15 {
                cost += 500.0;
                continue;
            }
            let kp = &feats[ci].keypoints[ki];
            let rx = u - kp.x;
            let ry = v - kp.y;
            let e = (rx * rx + ry * ry).sqrt();
            if e <= huber_delta {
                cost += 0.5 * e * e;
            } else {
                cost += huber_delta * (e - 0.5 * huber_delta);
            }
        }
    }
    cost
}

#[inline]
fn outer3(a: DVec3, b: DVec3) -> DMat3 {
    DMat3::from_cols(a * b.x, a * b.y, a * b.z)
}

fn so3_exp(w: DVec3) -> DMat3 {
    let theta = w.length();
    let k = DMat3::from_cols(
        DVec3::new(0.0, w.z, -w.y),
        DVec3::new(-w.z, 0.0, w.x),
        DVec3::new(w.y, -w.x, 0.0),
    );
    if theta < 1e-7 {
        return DMat3::IDENTITY + k;
    }
    let s = theta.sin() / theta;
    let c = (1.0 - theta.cos()) / (theta * theta);
    DMat3::IDENTITY + k * s + (k * k) * c
}

fn so3_log(r: DMat3) -> DVec3 {
    let tr = (r.x_axis.x + r.y_axis.y + r.z_axis.z - 1.0) * 0.5;
    let cos_t = tr.clamp(-1.0, 1.0);
    let theta = cos_t.acos();
    let v = DVec3::new(
        r.y_axis.z - r.z_axis.y,
        r.z_axis.x - r.x_axis.z,
        r.x_axis.y - r.y_axis.x,
    ) * 0.5;
    if theta < 1e-6 {
        return v;
    }
    v * (theta / theta.sin())
}

/// In-place dense Cholesky solver A * x = b for symmetric positive definite A (n x n).
pub(crate) fn solve_cholesky(a: &mut [f64], b: &[f64], n: usize) -> Option<Vec<f64>> {
    for i in 0..n {
        for j in 0..=i {
            let mut sum = a[i * n + j];
            for k in 0..j {
                sum -= a[i * n + k] * a[j * n + k];
            }
            if i == j {
                if sum <= 1e-12 || !sum.is_finite() {
                    return None;
                }
                a[i * n + j] = sum.sqrt();
            } else {
                a[i * n + j] = sum / a[j * n + j];
            }
        }
    }
    let mut y = vec![0.0f64; n];
    for i in 0..n {
        let mut sum = b[i];
        for k in 0..i {
            sum -= a[i * n + k] * y[k];
        }
        y[i] = sum / a[i * n + i];
    }
    let mut x = vec![0.0f64; n];
    for i in (0..n).rev() {
        let mut sum = y[i];
        for k in (i + 1)..n {
            sum -= a[k * n + i] * x[k];
        }
        x[i] = sum / a[i * n + i];
    }
    Some(x)
}
