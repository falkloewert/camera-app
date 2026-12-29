use crate::features::ImageFeatures;
use crate::io_fmt::Camera;
use glam::{DMat3, DVec3};

#[derive(Debug, Clone)]
pub struct Track3D {
    pub xyz: DVec3,
    pub obs: Vec<(usize, usize)>,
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
        // Refine 3D point with 4 Gauss-Newton iterations.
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
                let inv_z = 1.0 / p.z;
                let u = cam.fx * p.x * inv_z + cam.cx;
                let v = cam.fy * p.y * inv_z + cam.cy;
                let rx = u - kp.x;
                let ry = v - kp.y;
                let r0 = DVec3::new(cam.r.x_axis.x, cam.r.y_axis.x, cam.r.z_axis.x);
                let r1 = DVec3::new(cam.r.x_axis.y, cam.r.y_axis.y, cam.r.z_axis.y);
                let r2 = DVec3::new(cam.r.x_axis.z, cam.r.y_axis.z, cam.r.z_axis.z);
                let ju = (cam.fx * inv_z) * r0 - (cam.fx * p.x * inv_z * inv_z) * r2;
                let jv = (cam.fy * inv_z) * r1 - (cam.fy * p.y * inv_z * inv_z) * r2;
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

        // Check positive depth, max range (45m for huge churches!), parallax, and reprojection error.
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
    // Each observation gives 2 linear equations in world X:
    // (r0 - xn*r2) . X = xn*tz - tx
    // (r1 - yn*r2) . X = yn*tz - ty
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
    errs.sort_by(|a, b| a.total_cmp(b));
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
/// Jointly optimizes all 6-DoF camera poses and 3D landmarks with Huber robust loss
/// and a soft metric ARCore prior (keeping metric scale & Y-up gravity anchored).
pub fn bundle_adjust(
    cams: &mut [Camera],
    orig_poses: &[(DMat3, DVec3)],
    feats: &[ImageFeatures],
    tracks: &mut [Track3D],
    max_iters: usize,
    huber_delta: f64,
    arcore_prior_sigma_m: f64,
) {
    let nc = cams.len();
    let dim = nc * 6;
    let orig_eyes: Vec<DVec3> = orig_poses
        .iter()
        .map(|(r, t)| -(r.transpose() * *t))
        .collect();
    let prior_w_pos = 1.0 / (arcore_prior_sigma_m * arcore_prior_sigma_m); // soft metric anchor
    let prior_w_rot = 1.0 / (0.08 * 0.08); // ~4.5 deg soft gravity/orientation anchor

    let mut lambda = 1e-2f64;
    let mut prev_cost = total_cost(
        cams,
        &orig_eyes,
        orig_poses,
        feats,
        tracks,
        huber_delta,
        prior_w_pos,
        prior_w_rot,
    );

    for _iter in 0..max_iters {
        // Normal equation blocks:
        // S (dim x dim) = U - W * V^-1 * W^T
        // rhs (dim)     = g_c - W * V^-1 * g_p
        let mut s_mat = vec![0.0f64; dim * dim];
        let mut rhs = vec![0.0f64; dim];

        // Per-point cached inverse & right-hand sides for back-substitution.
        let mut v_inv_list = Vec::with_capacity(tracks.len());
        let mut gp_list = Vec::with_capacity(tracks.len());
        let mut w_list: Vec<Vec<(usize, [[f64; 3]; 6])>> = Vec::with_capacity(tracks.len());

        // Soft ARCore metric prior on camera poses (fixes gauge freedom & metric scale).
        for ci in 0..nc {
            let p_err = cams[ci].r * orig_eyes[ci] + cams[ci].t; // = R * (orig_eye - eye)
                                                                 // dp_err / d(omega) = -[R * orig_eye]_x, dp_err / d(dt) = I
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
            // Rotation prior: log(R * R0^T)
            let dr = cams[ci].r * orig_poses[ci].0.transpose();
            let w_err = so3_log(dr);
            for a in 0..3 {
                rhs[off + a] -= prior_w_rot * [w_err.x, w_err.y, w_err.z][a];
                s_mat[(off + a) * dim + (off + a)] += prior_w_rot;
            }
        }

        // Accumulate observations & form Schur complement per 3D landmark.
        for tr in tracks.iter() {
            let mut v_mat = DMat3::ZERO;
            let mut g_p = DVec3::ZERO;
            let mut w_obs: Vec<(usize, [[f64; 3]; 6])> = Vec::with_capacity(tr.obs.len());

            for &(ci, ki) in &tr.obs {
                let cam = &cams[ci];
                let kp = &feats[ci].keypoints[ki];
                let p = cam.r * tr.xyz + cam.t;
                if p.z < 0.15 {
                    continue;
                }
                let inv_z = 1.0 / p.z;
                let xn = p.x * inv_z;
                let yn = p.y * inv_z;
                let rx = cam.fx * xn + cam.cx - kp.x;
                let ry = cam.fy * yn + cam.cy - kp.y;
                let err = (rx * rx + ry * ry).sqrt();
                let w = if err <= huber_delta {
                    1.0
                } else {
                    huber_delta / err
                };

                // d(u,v)/dp:
                let du_dp = DVec3::new(cam.fx * inv_z, 0.0, -cam.fx * xn * inv_z);
                let dv_dp = DVec3::new(0.0, cam.fy * inv_z, -cam.fy * yn * inv_z);

                // J_p = d(u,v)/dp * R (rows of R^T)
                let ju_p = cam.r.transpose() * du_dp;
                let jv_p = cam.r.transpose() * dv_dp;

                // J_c (2x6): dp/d(omega) = -[p]_x, dp/d(dt) = I
                // Row 0 of -[p]_x is [0, p.z, -p.y]; Row 1 is [-p.z, 0, p.x]; Row 2 is [p.y, -p.x, 0]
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

                // Accumulate U_i and g_c_i into s_mat and rhs
                let off = ci * 6;
                for a in 0..6 {
                    rhs[off + a] -= w * (ju_c[a] * rx + jv_c[a] * ry);
                    for b in 0..6 {
                        s_mat[(off + a) * dim + (off + b)] +=
                            w * (ju_c[a] * ju_c[b] + jv_c[a] * jv_c[b]);
                    }
                }

                // Accumulate V_j and g_p_j
                v_mat += (outer3(ju_p, ju_p) + outer3(jv_p, jv_p)) * w;
                g_p += (ju_p * rx + jv_p * ry) * w;

                // W_ij = J_c^T * W * J_p (6x3)
                let mut wij = [[0.0f64; 3]; 6];
                let jup_a = [ju_p.x, ju_p.y, ju_p.z];
                let jvp_a = [jv_p.x, jv_p.y, jv_p.z];
                for a in 0..6 {
                    for b in 0..3 {
                        wij[a][b] = w * (ju_c[a] * jup_a[b] + jv_c[a] * jvp_a[b]);
                    }
                }
                w_obs.push((ci, wij));
            }

            // Damped V_j
            v_mat +=
                DMat3::IDENTITY * (lambda * (v_mat.x_axis.x.abs().max(1.0) * 0.0 + 1.0) + 1e-4);
            let det = v_mat.determinant();
            let v_inv = if det.abs() > 1e-12 {
                v_mat.inverse()
            } else {
                DMat3::ZERO
            };

            // Schur complement subtraction: S -= W * V^-1 * W^T, rhs += W * V^-1 * g_p
            let vinv_gp = v_inv * g_p;
            let vinv_gp_a = [vinv_gp.x, vinv_gp.y, vinv_gp.z];
            let mut w_vinv: Vec<(usize, [[f64; 3]; 6])> = Vec::with_capacity(w_obs.len());
            for &(ci, wij) in &w_obs {
                let off = ci * 6;
                let mut y = [[0.0f64; 3]; 6];
                for a in 0..6 {
                    let row_v = DVec3::new(wij[a][0], wij[a][1], wij[a][2]);
                    let prod = v_inv * row_v;
                    y[a] = [prod.x, prod.y, prod.z];
                    rhs[off + a] += wij[a][0] * vinv_gp_a[0]
                        + wij[a][1] * vinv_gp_a[1]
                        + wij[a][2] * vinv_gp_a[2];
                }
                w_vinv.push((ci, y));
            }
            for idx_a in 0..w_obs.len() {
                let (ci, y_a) = w_vinv[idx_a];
                let off_i = ci * 6;
                for idx_b in 0..w_obs.len() {
                    let (cj, w_b) = w_obs[idx_b];
                    let off_j = cj * 6;
                    for a in 0..6 {
                        for b in 0..6 {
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

        // LM damping on camera diagonal blocks
        for d in 0..dim {
            let diag = s_mat[d * dim + d];
            s_mat[d * dim + d] = diag + lambda * diag.abs().max(1.0) + 1e-4;
        }

        let Some(delta_c) = solve_cholesky(&mut s_mat, &rhs, dim) else {
            lambda *= 10.0;
            continue;
        };

        // Trial camera & point update
        let mut trial_cams = cams.to_vec();
        for ci in 0..nc {
            let off = ci * 6;
            let omega = DVec3::new(delta_c[off], delta_c[off + 1], delta_c[off + 2]);
            let dt = DVec3::new(delta_c[off + 3], delta_c[off + 4], delta_c[off + 5]);
            let dr = so3_exp(omega);
            trial_cams[ci].r = dr * trial_cams[ci].r;
            trial_cams[ci].t += dt;
        }
        let mut trial_tracks = tracks.to_vec();
        for (ti, tr) in trial_tracks.iter_mut().enumerate() {
            let mut wt_dc = DVec3::ZERO;
            for &(ci, wij) in &w_list[ti] {
                let off = ci * 6;
                let mut v = [0.0f64; 3];
                for a in 0..6 {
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
            feats,
            &trial_tracks,
            huber_delta,
            prior_w_pos,
            prior_w_rot,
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
    feats: &[ImageFeatures],
    tracks: &[Track3D],
    huber_delta: f64,
    prior_w_pos: f64,
    prior_w_rot: f64,
) -> f64 {
    let mut cost = 0.0;
    for (ci, cam) in cams.iter().enumerate() {
        let p_err = cam.r * orig_eyes[ci] + cam.t;
        cost += 0.5 * prior_w_pos * p_err.length_squared();
        let w_err = so3_log(cam.r * orig_poses[ci].0.transpose());
        cost += 0.5 * prior_w_rot * w_err.length_squared();
    }
    for tr in tracks {
        for &(ci, ki) in &tr.obs {
            let cam = &cams[ci];
            let p = cam.r * tr.xyz + cam.t;
            if p.z < 0.15 {
                cost += 500.0;
                continue;
            }
            let kp = &feats[ci].keypoints[ki];
            let rx = cam.fx * p.x / p.z + cam.cx - kp.x;
            let ry = cam.fy * p.y / p.z + cam.cy - kp.y;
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
fn solve_cholesky(a: &mut [f64], b: &[f64], n: usize) -> Option<Vec<f64>> {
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
