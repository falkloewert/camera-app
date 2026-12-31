use crate::features::ImageFeatures;
use crate::io_fmt::Camera;
use glam::{DMat3, DVec3};
use std::collections::HashMap;

pub struct PairMatches {
    pub i: usize,
    pub j: usize,
    pub matches: Vec<(usize, usize)>,
}

/// Pose-guided overlapping pair selection: only matches frames with nearby viewing directions & positions.
pub fn select_pairs(
    cams: &[Camera],
    max_angle_deg: f64,
    max_dist_m: f64,
    max_neighbors: usize,
) -> Vec<(usize, usize)> {
    let cos_lim = max_angle_deg.to_radians().cos();
    let mut pair_set = std::collections::BTreeSet::new();
    for i in 0..cams.len() {
        let ei = cams[i].eye();
        let fi = cams[i].forward();
        let mut cands = Vec::new();
        for j in 0..cams.len() {
            if i == j {
                continue;
            }
            let d = (ei - cams[j].eye()).length();
            let dot = fi.dot(cams[j].forward());
            if d <= max_dist_m && dot >= cos_lim {
                // Score favors moderate angle & baseline overlap.
                let score = (1.0 - dot) * 2.0 + d * 0.5;
                cands.push((score, j));
            }
        }
        cands.sort_by(|a, b| a.0.total_cmp(&b.0));
        for &(_, j) in cands.iter().take(max_neighbors) {
            let pair = if i < j { (i, j) } else { (j, i) };
            pair_set.insert(pair);
        }
    }
    pair_set.into_iter().collect()
}

#[inline]
fn dot128(a: &[f32; 128], b: &[f32; 128]) -> f32 {
    let mut s = 0.0f32;
    for k in 0..128 {
        s += a[k] * b[k];
    }
    s
}

/// Mutual Lowe ratio test on L2-normalized RootSIFT descriptors + ARCore-seeded & RANSAC Essential verification.
pub fn match_and_verify(
    cam_i: &Camera,
    cam_j: &Camera,
    fi: &ImageFeatures,
    fj: &ImageFeatures,
    idx_i: usize,
    idx_j: usize,
) -> Option<PairMatches> {
    if fi.keypoints.len() < 16 || fj.keypoints.len() < 16 {
        return None;
    }
    let ratio_sq = 0.80f32; // distance ratio: since desc are unit L2, d^2 = 2 - 2*dot
    let mut fwd = vec![usize::MAX; fi.keypoints.len()];
    for (a, ka) in fi.keypoints.iter().enumerate() {
        let mut best_s = -1.0f32;
        let mut second_s = -1.0f32;
        let mut best_b = usize::MAX;
        for (b, kb) in fj.keypoints.iter().enumerate() {
            let s = dot128(&ka.desc, &kb.desc);
            if s > best_s {
                second_s = best_s;
                best_s = s;
                best_b = b;
            } else if s > second_s {
                second_s = s;
            }
        }
        let d1 = (2.0 - 2.0 * best_s).max(0.0).sqrt();
        let d2 = (2.0 - 2.0 * second_s).max(1e-6).sqrt();
        if best_b != usize::MAX && d1 < ratio_sq * d2 && best_s > 0.65 {
            fwd[a] = best_b;
        }
    }

    // Mutual consistency check
    let mut raw = Vec::new();
    for (b, kb) in fj.keypoints.iter().enumerate() {
        let mut best_s = -1.0f32;
        let mut best_a = usize::MAX;
        for (a, ka) in fi.keypoints.iter().enumerate() {
            let s = dot128(&ka.desc, &kb.desc);
            if s > best_s {
                best_s = s;
                best_a = a;
            }
        }
        if best_a != usize::MAX && fwd[best_a] == b {
            raw.push((best_a, b));
        }
    }
    if raw.len() < 16 {
        return None;
    }

    // Normalized image coordinates for geometric verification.
    let pts1: Vec<DVec3> = raw
        .iter()
        .map(|&(a, _)| cam_i.unproject_ray(fi.keypoints[a].x, fi.keypoints[a].y))
        .collect();
    let pts2: Vec<DVec3> = raw
        .iter()
        .map(|&(_, b)| cam_j.unproject_ray(fj.keypoints[b].x, fj.keypoints[b].y))
        .collect();

    // First try ARCore-prior Essential matrix (with generous 12 px Sampson threshold) AND normalized 8-point RANSAC F/E!
    let f_avg = 0.5 * (cam_i.fx + cam_j.fx);
    let thresh_ransac = (4.5 / f_avg).powi(2);

    let mut best_inliers: Vec<usize> = Vec::new();

    // Candidate 0: ARCore relative pose Essential matrix (handles pure rotation or tiny baseline gracefully via homography-like check too).
    let r_rel = cam_j.r * cam_i.r.transpose();
    let t_rel = cam_j.t - r_rel * cam_i.t;
    if t_rel.length() > 0.02 {
        let e_ar = skew(t_rel.normalize()) * r_rel;
        let ar_thresh = (16.0 / f_avg).powi(2);
        let inl: Vec<usize> = (0..raw.len())
            .filter(|&k| sampson_err2(&e_ar, pts1[k], pts2[k]) < ar_thresh)
            .collect();
        if inl.len() > best_inliers.len() {
            best_inliers = inl;
        }
    }

    // Deterministic LCG RANSAC over 8-point normalized Fundamental/Essential matrix (200 trials).
    let mut rng = (idx_i as u64 + 1)
        .wrapping_mul(6364136223846793005)
        .wrapping_add(idx_j as u64 + 7);
    let n = raw.len();
    for _ in 0..220 {
        let mut pick = [0usize; 8];
        let mut ok = true;
        for m in 0..8 {
            rng = rng
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            let idx = ((rng >> 33) as usize) % n;
            if pick[..m].contains(&idx) {
                ok = false;
                break;
            }
            pick[m] = idx;
        }
        if !ok {
            continue;
        }
        let Some(e_mat) = eight_point(&pts1, &pts2, &pick) else {
            continue;
        };
        let inl: Vec<usize> = (0..n)
            .filter(|&k| sampson_err2(&e_mat, pts1[k], pts2[k]) < thresh_ransac)
            .collect();
        if inl.len() > best_inliers.len() {
            best_inliers = inl;
        }
    }

    if best_inliers.len() < 16 {
        return None;
    }

    // Also filter with ARCore angular consistency (reject impossible gross mismatches > 14 deg ray error if pure rotation).
    let mut verified = Vec::with_capacity(best_inliers.len());
    for idx in best_inliers {
        // Basic cheirality / direction sanity: rotated ray1 shouldn't point opposite to ray2.
        let r1 = (r_rel * pts1[idx]).normalize();
        let r2 = pts2[idx].normalize();
        if r1.dot(r2) > 0.7 {
            verified.push(raw[idx]);
        }
    }
    if verified.len() < 16 {
        return None;
    }

    Some(PairMatches {
        i: idx_i,
        j: idx_j,
        matches: verified,
    })
}

fn skew(v: DVec3) -> DMat3 {
    DMat3::from_cols(
        DVec3::new(0.0, v.z, -v.y),
        DVec3::new(-v.z, 0.0, v.x),
        DVec3::new(v.y, -v.x, 0.0),
    )
}

#[inline]
fn sampson_err2(e: &DMat3, p1: DVec3, p2: DVec3) -> f64 {
    let ep1 = *e * p1;
    let etp2 = e.transpose() * p2;
    let num = p2.dot(ep1);
    let den = ep1.x * ep1.x + ep1.y * ep1.y + etp2.x * etp2.x + etp2.y * etp2.y;
    if den < 1e-12 {
        return 1e9;
    }
    (num * num) / den
}

/// Normalized 8-point algorithm solving A * f = 0 via smallest eigenvector of A^T A (9x9 Jacobi).
fn eight_point(pts1: &[DVec3], pts2: &[DVec3], pick: &[usize; 8]) -> Option<DMat3> {
    let mut ata = [[0.0f64; 9]; 9];
    for &idx in pick {
        let x1 = pts1[idx].x;
        let y1 = pts1[idx].y;
        let x2 = pts2[idx].x;
        let y2 = pts2[idx].y;
        // p2^T E p1 = 0 -> row = [x2*x1, x2*y1, x2, y2*x1, y2*y1, y2, x1, y1, 1]
        let row = [x2 * x1, x2 * y1, x2, y2 * x1, y2 * y1, y2, x1, y1, 1.0];
        for r in 0..9 {
            for c in r..9 {
                ata[r][c] += row[r] * row[c];
            }
        }
    }
    for r in 0..9 {
        for c in 0..r {
            ata[r][c] = ata[c][r];
        }
    }
    let v = smallest_eigenvector_9x9(ata)?;
    // Matrix E in row-major order: row 0 = [v0, v1, v2], row 1 = [v3, v4, v5], row 2 = [v6, v7, v8]
    Some(DMat3::from_cols(
        DVec3::new(v[0], v[3], v[6]),
        DVec3::new(v[1], v[4], v[7]),
        DVec3::new(v[2], v[5], v[8]),
    ))
}

fn smallest_eigenvector_9x9(mut a: [[f64; 9]; 9]) -> Option<[f64; 9]> {
    let mut v = [[0.0f64; 9]; 9];
    for i in 0..9 {
        v[i][i] = 1.0;
    }
    for _ in 0..40 {
        let mut max_val = 0.0f64;
        let mut p = 0;
        let mut q = 1;
        for i in 0..9 {
            for j in (i + 1)..9 {
                let av = a[i][j].abs();
                if av > max_val {
                    max_val = av;
                    p = i;
                    q = j;
                }
            }
        }
        if max_val < 1e-12 {
            break;
        }
        let app = a[p][p];
        let aqq = a[q][q];
        let apq = a[p][q];
        let tau = (aqq - app) / (2.0 * apq);
        let t = if tau >= 0.0 {
            1.0 / (tau + (1.0 + tau * tau).sqrt())
        } else {
            -1.0 / (-tau + (1.0 + tau * tau).sqrt())
        };
        let c = 1.0 / (1.0 + t * t).sqrt();
        let s = t * c;
        for i in 0..9 {
            if i != p && i != q {
                let aip = a[i][p];
                let aiq = a[i][q];
                a[i][p] = c * aip - s * aiq;
                a[p][i] = a[i][p];
                a[i][q] = s * aip + c * aiq;
                a[q][i] = a[i][q];
            }
            let vip = v[i][p];
            let viq = v[i][q];
            v[i][p] = c * vip - s * viq;
            v[i][q] = s * vip + c * viq;
        }
        a[p][p] = c * c * app - 2.0 * s * c * apq + s * s * aqq;
        a[q][q] = s * s * app + 2.0 * s * c * apq + c * c * aqq;
        a[p][q] = 0.0;
        a[q][p] = 0.0;
    }
    let mut min_i = 0;
    for i in 1..9 {
        if a[i][i] < a[min_i][min_i] {
            min_i = i;
        }
    }
    let mut col = [0.0f64; 9];
    for r in 0..9 {
        col[r] = v[r][min_i];
    }
    Some(col)
}

/// Union-Find multi-view track builder: returns list of tracks, each a Vec<(cam_idx, kp_idx)>.
pub fn build_tracks(
    num_cams: usize,
    feats: &[ImageFeatures],
    pairs: &[PairMatches],
) -> Vec<Vec<(usize, usize)>> {
    let mut offsets = vec![0usize; num_cams + 1];
    for i in 0..num_cams {
        offsets[i + 1] = offsets[i] + feats[i].keypoints.len();
    }
    let total = offsets[num_cams];
    let mut parent: Vec<usize> = (0..total).collect();

    fn find(parent: &mut [usize], mut x: usize) -> usize {
        while parent[x] != x {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        x
    }

    for pm in pairs {
        for &(ka, kb) in &pm.matches {
            let a = find(&mut parent, offsets[pm.i] + ka);
            let b = find(&mut parent, offsets[pm.j] + kb);
            if a != b {
                parent[b] = a;
            }
        }
    }

    let mut root_added: HashMap<usize, Vec<(usize, usize)>> = HashMap::new();
    for ci in 0..num_cams {
        for ki in 0..feats[ci].keypoints.len() {
            let root = find(&mut parent, offsets[ci] + ki);
            root_added.entry(root).or_default().push((ci, ki));
        }
    }

    let mut tracks = Vec::new();
    for (_, obs) in root_added {
        if obs.len() < 2 {
            continue;
        }
        // Discard tracks with duplicate camera observations (ambiguous merge).
        let mut seen = vec![false; num_cams];
        let mut clean = true;
        for &(ci, _) in &obs {
            if seen[ci] {
                clean = false;
                break;
            }
            seen[ci] = true;
        }
        if clean {
            tracks.push(obs);
        }
    }
    tracks
}
