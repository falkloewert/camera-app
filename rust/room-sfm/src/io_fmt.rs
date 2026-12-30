use crate::ba::Track3D;
use crate::exposure::{apply_exposure_gain, ExposureGain};
use crate::features::ImageFeatures;
use glam::{DMat3, DVec3};
use image::codecs::jpeg::JpegEncoder;
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::Path;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NerfstudioScene {
    pub camera_model: Option<String>,
    pub w: Option<u32>,
    pub h: Option<u32>,
    pub fl_x: Option<f64>,
    pub fl_y: Option<f64>,
    pub cx: Option<f64>,
    pub cy: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub k1: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub k2: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p1: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p2: Option<f64>,
    pub ply_file_path: Option<String>,
    pub frames: Vec<NerfstudioFrame>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NerfstudioFrame {
    pub file_path: String,
    pub w: Option<u32>,
    pub h: Option<u32>,
    pub fl_x: Option<f64>,
    pub fl_y: Option<f64>,
    pub cx: Option<f64>,
    pub cy: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub k1: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub k2: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p1: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p2: Option<f64>,
    pub sharpness: Option<f64>,
    pub transform_matrix: Vec<Vec<f64>>,
}

#[derive(Debug, Clone)]
pub struct Camera {
    pub file_path: String,
    pub w: u32,
    pub h: u32,
    pub fx: f64,
    pub fy: f64,
    pub cx: f64,
    pub cy: f64,
    /// OpenCV radial distortion coefficients (k1, k2).
    pub k1: f64,
    pub k2: f64,
    /// OpenCV world-to-camera rotation (+X right, +Y down, +Z forward).
    pub r: DMat3,
    /// OpenCV world-to-camera translation: p_cam = r * X_world + t.
    pub t: DVec3,
}

impl Camera {
    pub fn eye(&self) -> DVec3 {
        -(self.r.transpose() * self.t)
    }

    pub fn forward(&self) -> DVec3 {
        // Row 2 of R is world direction of +Z_cam (forward).
        DVec3::new(self.r.x_axis.z, self.r.y_axis.z, self.r.z_axis.z).normalize()
    }

    pub fn project(&self, xyz: DVec3) -> Option<(f64, f64, f64)> {
        let p = self.r * xyz + self.t;
        if p.z <= 1e-4 {
            return None;
        }
        let xn = p.x / p.z;
        let yn = p.y / p.z;
        let r2 = xn * xn + yn * yn;
        let radial = 1.0 + self.k1 * r2 + self.k2 * r2 * r2;
        Some((
            self.fx * radial * xn + self.cx,
            self.fy * radial * yn + self.cy,
            p.z,
        ))
    }

    pub fn unproject_ray(&self, u: f64, v: f64) -> DVec3 {
        DVec3::new((u - self.cx) / self.fx, (v - self.cy) / self.fy, 1.0)
    }

    pub fn to_opengl_c2w(&self) -> Vec<Vec<f64>> {
        // c2w_cv = [R^T | eye]. OpenGL c2w flips Y and Z columns.
        let rt = self.r.transpose();
        let right = rt.x_axis;
        let up = -rt.y_axis;
        let back = -rt.z_axis;
        let eye = self.eye();
        vec![
            vec![right.x, up.x, back.x, eye.x],
            vec![right.y, up.y, back.y, eye.y],
            vec![right.z, up.z, back.z, eye.z],
            vec![0.0, 0.0, 0.0, 1.0],
        ]
    }
}

pub fn validate_image_rel_path(rel: &str) -> Result<(), String> {
    let Some(name) = rel.strip_prefix("images/") else {
        return Err(format!("invalid image path (must be images/<name>): {rel}"));
    };
    if name.is_empty()
        || name.starts_with('.')
        || name.contains('/')
        || name.contains('\\')
        || name.contains(':')
        || name.contains("..")
        || !name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_' || b == b'-')
    {
        return Err(format!("invalid image filename: {rel}"));
    }
    let lower = name.to_ascii_lowercase();
    if !(lower.ends_with(".jpg") || lower.ends_with(".jpeg") || lower.ends_with(".png")) {
        return Err(format!("unsupported image extension: {rel}"));
    }
    Ok(())
}

pub fn validate_ply_rel_path(rel: &str) -> Result<(), String> {
    if rel != "points3d.ply" {
        return Err(format!(
            "invalid ply_file_path (only points3d.ply allowed): {rel}"
        ));
    }
    Ok(())
}

pub fn load_dataset(dir: &Path) -> Result<(NerfstudioScene, Vec<Camera>), String> {
    let text = fs::read_to_string(dir.join("transforms.json")).map_err(|e| e.to_string())?;
    let scene: NerfstudioScene = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    if let Some(ref ply_rel) = scene.ply_file_path {
        validate_ply_rel_path(ply_rel)?;
    }
    let mut cams = Vec::with_capacity(scene.frames.len());
    for fr in &scene.frames {
        validate_image_rel_path(&fr.file_path)?;
        let w = fr.w.or(scene.w).ok_or("missing w")?;
        let h = fr.h.or(scene.h).ok_or("missing h")?;
        let fx = fr.fl_x.or(scene.fl_x).ok_or("missing fl_x")?;
        let fy = fr.fl_y.or(scene.fl_y).ok_or("missing fl_y")?;
        let cx = fr.cx.or(scene.cx).unwrap_or(w as f64 * 0.5);
        let cy = fr.cy.or(scene.cy).unwrap_or(h as f64 * 0.5);
        let m = &fr.transform_matrix;
        // OpenGL c2w columns: right, up, back, eye
        let right = DVec3::new(m[0][0], m[1][0], m[2][0]);
        let up = DVec3::new(m[0][1], m[1][1], m[2][1]);
        let back = DVec3::new(m[0][2], m[1][2], m[2][2]);
        let eye = DVec3::new(m[0][3], m[1][3], m[2][3]);
        // OpenCV c2w = [right, -up, -back]
        let r_c2w = DMat3::from_cols(right, -up, -back);
        let r = r_c2w.transpose();
        let t = -(r * eye);
        cams.push(Camera {
            file_path: fr.file_path.clone(),
            w,
            h,
            fx,
            fy,
            cx,
            cy,
            k1: fr.k1.or(scene.k1).unwrap_or(0.0),
            k2: fr.k2.or(scene.k2).unwrap_or(0.0),
            r,
            t,
        });
    }
    Ok((scene, cams))
}

#[derive(Clone, Copy)]
pub struct PlyPoint {
    pub x: f32,
    pub y: f32,
    pub z: f32,
    pub r: u8,
    pub g: u8,
    pub b: u8,
}

fn read_ply(path: &Path) -> Vec<PlyPoint> {
    let Ok(f) = File::open(path) else {
        return Vec::new();
    };
    let mut reader = BufReader::new(f);
    let mut raw = Vec::new();
    if reader.read_to_end(&mut raw).is_err() {
        return Vec::new();
    }
    let marker = b"end_header\n";
    let Some(pos) = raw.windows(marker.len()).position(|w| w == marker) else {
        return Vec::new();
    };
    let payload = &raw[pos + marker.len()..];
    let n = payload.len() / 15;
    let mut out = Vec::with_capacity(n);
    for i in 0..n {
        let off = i * 15;
        let x = f32::from_le_bytes(payload[off..off + 4].try_into().unwrap());
        let y = f32::from_le_bytes(payload[off + 4..off + 8].try_into().unwrap());
        let z = f32::from_le_bytes(payload[off + 8..off + 12].try_into().unwrap());
        out.push(PlyPoint {
            x,
            y,
            z,
            r: payload[off + 12],
            g: payload[off + 13],
            b: payload[off + 14],
        });
    }
    out
}

#[allow(clippy::too_many_arguments)]
pub fn write_refined_dataset(
    in_dir: &Path,
    out_dir: &Path,
    orig_scene: &NerfstudioScene,
    cameras: &[Camera],
    orig_poses: &[(DMat3, DVec3)],
    feats: &[ImageFeatures],
    tracks: &[Track3D],
    gains: &[ExposureGain],
) -> Result<(), String> {
    fs::create_dir_all(out_dir.join("images")).map_err(|e| e.to_string())?;
    if let Some(ref ply_rel) = orig_scene.ply_file_path {
        validate_ply_rel_path(ply_rel)?;
    }
    for cam in cameras {
        validate_image_rel_path(&cam.file_path)?;
    }
    cameras.par_iter().zip(gains.par_iter()).try_for_each(
        |(cam, &gain)| -> Result<(), String> {
            let src = in_dir.join(&cam.file_path);
            let dst = out_dir.join(&cam.file_path);
            let needs_gain = (gain.r - 1.0).abs() >= 0.015
                || (gain.g - 1.0).abs() >= 0.015
                || (gain.b - 1.0).abs() >= 0.015;
            if !needs_gain {
                fs::copy(&src, &dst).map_err(|e| format!("copy {}: {e}", cam.file_path))?;
            } else {
                let mut rgb = image::open(&src)
                    .map_err(|e| format!("open {}: {e}", cam.file_path))?
                    .to_rgb8();
                apply_exposure_gain(&mut rgb, gain);
                let out_f =
                    File::create(&dst).map_err(|e| format!("create {}: {e}", cam.file_path))?;
                let mut enc = JpegEncoder::new_with_quality(BufWriter::new(out_f), 94);
                enc.encode_image(&rgb)
                    .map_err(|e| format!("encode {}: {e}", cam.file_path))?;
            }
            Ok(())
        },
    )?;

    // Build merged points3d.ply:
    // 1) All triangulated SfM landmarks (high precision, includes >5m far geometry!), colored from their observing images.
    // 2) Existing ARCore depth points transformed by their nearest camera's rigid refinement delta (keeps dense coverage on smooth walls!).
    let mut all_points: Vec<PlyPoint> = Vec::with_capacity(tracks.len() + 10_000);
    for tr in tracks {
        let (mut rs, mut gs, mut bs) = (Vec::new(), Vec::new(), Vec::new());
        for &(ci, ki) in &tr.obs {
            let rgb = feats[ci].keypoints[ki].rgb;
            rs.push(rgb[0]);
            gs.push(rgb[1]);
            bs.push(rgb[2]);
        }
        rs.sort();
        gs.sort();
        bs.sort();
        let mid = rs.len() / 2;
        all_points.push(PlyPoint {
            x: tr.xyz.x as f32,
            y: tr.xyz.y as f32,
            z: tr.xyz.z as f32,
            r: rs[mid],
            g: gs[mid],
            b: bs[mid],
        });
    }

    if let Some(ref ply_rel) = orig_scene.ply_file_path {
        let old_pts = read_ply(&in_dir.join(ply_rel));
        // Rigid transform per camera: X_new = R_new^T * (R_old * X_old + t_old - t_new)
        let orig_eyes: Vec<DVec3> = orig_poses
            .iter()
            .map(|(r, t)| -(r.transpose() * *t))
            .collect();
        for p in old_pts {
            let x_old = DVec3::new(p.x as f64, p.y as f64, p.z as f64);
            let mut best_c = 0;
            let mut best_d2 = f64::MAX;
            for (ci, oe) in orig_eyes.iter().enumerate() {
                let d2 = (x_old - *oe).length_squared();
                if d2 < best_d2 {
                    best_d2 = d2;
                    best_c = ci;
                }
            }
            let (r_old, t_old) = orig_poses[best_c];
            let p_cam = r_old * x_old + t_old;
            let x_new = cameras[best_c].r.transpose() * (p_cam - cameras[best_c].t);
            all_points.push(PlyPoint {
                x: x_new.x as f32,
                y: x_new.y as f32,
                z: x_new.z as f32,
                r: p.r,
                g: p.g,
                b: p.b,
            });
        }
    }

    let ply_out = File::create(out_dir.join("points3d.ply")).map_err(|e| e.to_string())?;
    let mut pw = BufWriter::new(ply_out);
    let hdr = format!(
        "ply\nformat binary_little_endian 1.0\nelement vertex {}\nproperty float x\nproperty float y\nproperty float z\nproperty uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n",
        all_points.len()
    );
    pw.write_all(hdr.as_bytes()).map_err(|e| e.to_string())?;
    for p in &all_points {
        pw.write_all(&p.x.to_le_bytes())
            .map_err(|e| e.to_string())?;
        pw.write_all(&p.y.to_le_bytes())
            .map_err(|e| e.to_string())?;
        pw.write_all(&p.z.to_le_bytes())
            .map_err(|e| e.to_string())?;
        pw.write_all(&[p.r, p.g, p.b]).map_err(|e| e.to_string())?;
    }
    pw.flush().map_err(|e| e.to_string())?;

    let mut out_scene = orig_scene.clone();
    out_scene.ply_file_path = Some("points3d.ply".to_string());
    let has_distortion = cameras
        .first()
        .is_some_and(|c| c.k1.abs() > 1e-5 || c.k2.abs() > 1e-5);
    if let Some(first) = cameras.first() {
        out_scene.fl_x = Some(first.fx);
        out_scene.fl_y = Some(first.fy);
        if has_distortion {
            out_scene.camera_model = Some("OPENCV".to_string());
            out_scene.k1 = Some(first.k1);
            out_scene.k2 = Some(first.k2);
            out_scene.p1 = Some(0.0);
            out_scene.p2 = Some(0.0);
        } else {
            out_scene.camera_model = Some("PERSPECTIVE".to_string());
            out_scene.k1 = None;
            out_scene.k2 = None;
            out_scene.p1 = None;
            out_scene.p2 = None;
        }
    }
    for (fr, cam) in out_scene.frames.iter_mut().zip(cameras.iter()) {
        fr.fl_x = Some(cam.fx);
        fr.fl_y = Some(cam.fy);
        if has_distortion {
            fr.k1 = Some(cam.k1);
            fr.k2 = Some(cam.k2);
            fr.p1 = Some(0.0);
            fr.p2 = Some(0.0);
        } else {
            fr.k1 = None;
            fr.k2 = None;
            fr.p1 = None;
            fr.p2 = None;
        }
        fr.transform_matrix = cam.to_opengl_c2w();
    }
    let json = serde_json::to_string_pretty(&out_scene).map_err(|e| e.to_string())?;
    fs::write(out_dir.join("transforms.json"), json).map_err(|e| e.to_string())?;
    println!(
        "[room-sfm] Wrote {} merged 3D points (SfM={} + ARCore={})",
        all_points.len(),
        tracks.len(),
        all_points.len() - tracks.len()
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_image_paths_strictly() {
        assert!(validate_image_rel_path("images/frame_0000.jpg").is_ok());
        assert!(validate_image_rel_path("images/img-12.png").is_ok());
        for bad in [
            "../secret.jpg",
            "images/../secret.jpg",
            "/etc/passwd",
            "/tmp/frame.jpg",
            "images/sub/frame.jpg",
            "images\\frame.jpg",
            "C:\\Windows\\win.ini",
            "\\\\server\\share\\frame.jpg",
            "images/.hidden.jpg",
            "images/frame.txt",
            "frame_0000.jpg",
            "",
        ] {
            assert!(
                validate_image_rel_path(bad).is_err(),
                "expected rejection for {bad}"
            );
        }
    }

    #[test]
    fn validates_ply_path_strictly() {
        assert!(validate_ply_rel_path("points3d.ply").is_ok());
        for bad in [
            "../points3d.ply",
            "/etc/passwd",
            "sub/points3d.ply",
            "C:\\points3d.ply",
            "\\\\host\\share\\points3d.ply",
            "other.ply",
            "",
        ] {
            assert!(
                validate_ply_rel_path(bad).is_err(),
                "expected rejection for {bad}"
            );
        }
    }
}
