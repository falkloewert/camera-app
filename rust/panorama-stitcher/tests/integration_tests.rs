//! End-to-end integration tests using a procedural 3D spherical synthetic scene raytracer.
//!
//! Covers:
//! - Horizontal 360° panorama with gyro drift + loop-closure seam accuracy (PM-16, PM-17)
//! - Vertical panorama up to 180° (guaranteed portrait, upright, zero polar stretching, PM-18)
//! - Multi-row 360° Photo Sphere (exact 2:1 equirectangular + Immich GPano XMP, Feature 1)
//! - Disk-streaming full-resolution path under a strict RAM budget (PM-17)
//! - GPano XMP APP1 JPEG roundtrip + independent JPEG decoder validation
//! - Panic-safe C-ABI / FFI session lifecycle & progress callback

use std::ffi::{c_void, CStr, CString};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use image::codecs::jpeg::JpegEncoder;
use image::{DynamicImage, ImageFormat, RgbImage};
use panorama_stitcher::ffi::{
    panorama_cancel_token_cancel, panorama_cancel_token_create, panorama_cancel_token_destroy,
    panorama_cancel_token_is_cancelled, panorama_cancel_token_reset,
    panorama_session_add_frame_file, panorama_session_cancel, panorama_session_create,
    panorama_session_create_cancel_token, panorama_session_destroy, panorama_session_last_error,
    panorama_session_reset_cancel, panorama_session_stitch_to_jpeg,
    panorama_session_stitch_to_jpeg_cancellable, panorama_stitcher_version, PanoramaBlendModeC,
    PanoramaCancelToken, PanoramaConfigC, PanoramaModeC, PanoramaSessionHandle, PanoramaStatsC,
    PanoramaStatus,
};
use panorama_stitcher::frame::{probe_descriptors, FrameInput};
use panorama_stitcher::gpano::{extract_xmp_from_jpeg, inject_xmp_into_jpeg, GpanoMetadata};
use panorama_stitcher::math::{
    dir_to_yaw_pitch, CameraModel, CameraPose, Mat3, OutputProjection, Vec3,
};
use panorama_stitcher::{BlendMode, PanoramaMode, StitchConfig, StitchError, StitchSession};

static TEMP_COUNTER: AtomicU64 = AtomicU64::new(0);

struct TempDirGuard {
    path: PathBuf,
}

impl TempDirGuard {
    fn new(prefix: &str) -> Self {
        let id = TEMP_COUNTER.fetch_add(1, Ordering::Relaxed);
        let pid = std::process::id();
        let path = std::env::temp_dir().join(format!("camera_app_pano_{prefix}_{pid}_{id}"));
        fs::create_dir_all(&path).expect("create temp dir");
        Self { path }
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TempDirGuard {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

/// Deterministic, richly textured 3D synthetic environment on the unit sphere.
///
/// Features clear vertical/horizontal landmarks, distinct sky (zenith = bright blue/cyan) vs
/// ground (nadir = warm terracotta/earth), and multi-frequency sinusoidal details so ZNCC
/// alignment can lock accurately anywhere on the sphere.
fn synthetic_world_color(dir: Vec3) -> [u8; 3] {
    let (yaw, pitch) = dir_to_yaw_pitch(dir.normalized());

    // Sky/ground base gradient so upright vertical orientation is unmistakably testable.
    let t = (pitch / std::f64::consts::FRAC_PI_2).clamp(-1.0, 1.0); // -1 nadir, +1 zenith
    let base_r = if t >= 0.0 {
        45.0 + 40.0 * (1.0 - t)
    } else {
        165.0 + 35.0 * (-t)
    };
    let base_g = if t >= 0.0 {
        115.0 + 60.0 * (1.0 - t)
    } else {
        110.0 - 25.0 * (-t)
    };
    let base_b = if t >= 0.0 {
        195.0 + 45.0 * t
    } else {
        65.0 - 15.0 * (-t)
    };

    // High-contrast 3D multi-frequency pattern (continuous across poles AND across ±180° yaw!).
    let tex1 = (dir.x * 19.0).sin() * (dir.z * 17.0).cos();
    let tex2 = ((dir.y * 23.0) + (dir.x * 11.0)).cos();
    let tex3 = (yaw * 7.0 + pitch * 5.0).sin() * pitch.cos().powi(2);

    // Distinct horizon band around |pitch| < 0.06 rad for crisp alignment verification.
    let horizon_boost = if pitch.abs() < 0.05 { 32.0 } else { 0.0 };

    let r = (base_r + 36.0 * tex1 + 18.0 * tex2 + 14.0 * tex3 + horizon_boost).clamp(8.0, 248.0);
    let g =
        (base_g + 28.0 * tex2 - 22.0 * tex1 + 16.0 * tex3 + horizon_boost * 0.6).clamp(8.0, 248.0);
    let b = (base_b - 24.0 * tex1 + 30.0 * tex3 + 14.0 * tex2).clamp(8.0, 248.0);

    [r.round() as u8, g.round() as u8, b.round() as u8]
}

/// Raytraces a synthetic pinhole photograph of `synthetic_world_color` with optional exposure scale.
fn render_synthetic_frame(
    width: u32,
    height: u32,
    hfov_deg: f64,
    true_pose: CameraPose,
    exposure_gain: f32,
) -> Vec<u8> {
    let cam = CameraModel::new(width, height, hfov_deg, true_pose);
    let mut rgb = vec![0u8; (width * height * 3) as usize];
    for y in 0..height {
        let row_off = (y * width) as usize;
        for x in 0..width {
            let dir = cam.pixel_to_world(f64::from(x), f64::from(y));
            let c = synthetic_world_color(dir);
            let idx = (row_off + x as usize) * 3;
            rgb[idx] = (f32::from(c[0]) * exposure_gain).clamp(0.0, 255.0).round() as u8;
            rgb[idx + 1] = (f32::from(c[1]) * exposure_gain).clamp(0.0, 255.0).round() as u8;
            rgb[idx + 2] = (f32::from(c[2]) * exposure_gain).clamp(0.0, 255.0).round() as u8;
        }
    }
    rgb
}

fn save_rgb_png(path: &Path, width: u32, height: u32, rgb: Vec<u8>) {
    let img = RgbImage::from_raw(width, height, rgb).expect("valid rgb buffer");
    img.save_with_format(path, ImageFormat::Png)
        .expect("write png frame");
}

#[test]
fn horizontal_360_panorama_closes_loop_drift_and_matches_ground_truth() {
    let frame_w = 320u32;
    let frame_h = 240u32;
    let hfov_deg = 62.0;
    let count = 10usize;
    let step_deg = 360.0 / count as f64;

    let mut cfg = StitchConfig {
        mode: PanoramaMode::Horizontal,
        blend_mode: BlendMode::MultiBand,
        enable_alignment: true,
        enable_gain_compensation: true,
        enable_360_loop_closure: true,
        pose_heading_deg: 90.0,
        ..StitchConfig::default()
    };
    cfg.memory_budget_bytes = 16 * 1024 * 1024;

    let mut session = StitchSession::new(cfg);

    for i in 0..count {
        let true_yaw = -180.0 + (i as f64) * step_deg;
        let true_pose = CameraPose::new(true_yaw, 0.0, 0.0);

        // Inject synthetic exposure variation (+/- 10%) and cumulative gyro drift (+3.6° across loop).
        let exposure = 1.0 + 0.10 * ((i as f32) * 1.1).sin();
        let rgb = render_synthetic_frame(frame_w, frame_h, hfov_deg, true_pose, exposure);

        let drift_yaw = (i as f64) * 0.4; // +3.6° total cumulative drift by frame 9
        let jitter_pitch = if i == 0 {
            0.0
        } else {
            0.8 * ((i as f64) * 0.9).sin()
        };
        let noisy_pose = CameraPose::new(true_yaw + drift_yaw, jitter_pitch, 0.0);

        session
            .add_frame_rgb(frame_w, frame_h, rgb, noisy_pose, hfov_deg)
            .unwrap();
    }

    let (stitched, stats) = session.stitch_to_rgb(None).expect("stitch horizontal 360");

    // 1. Verify full native resolution (NOT downsampled!): focal_px = 160 / tan(31°) ≈ 266.28
    //    Full 360° width ≈ 2 * PI * 266.28 ≈ 1673 px.
    assert!(
        stats.output_width >= 1550 && stats.output_width <= 1800,
        "expected full native 360° width (~1673px), got {}",
        stats.output_width
    );
    assert!(
        stats.output_width > stats.output_height * 3,
        "horizontal 360° strip should be wide, got {}x{}",
        stats.output_width,
        stats.output_height
    );

    // 2. Verify pairwise matching AND 360° loop closure actually triggered!
    assert!(
        stats.alignment_pairs_matched >= count,
        "expected >= {count} matched pairs including loop closure, got {}",
        stats.alignment_pairs_matched
    );
    assert!(
        stats.loop_closure_applied,
        "360° wrap-around loop closure edge must be detected and applied"
    );

    // 3. Verify seamless 360° end-to-end wrap (left edge col 0 vs right edge col W-1).
    let w = stitched.width as usize;
    let h = stitched.height as usize;
    let mut seam_diff_sum: u64 = 0;
    let mut seam_count: u64 = 0;
    for y in (h / 5)..(4 * h / 5) {
        let left_idx = (y * w) * 3;
        let right_idx = (y * w + (w - 1)) * 3;
        for c in 0..3 {
            seam_diff_sum +=
                stitched.rgb[left_idx + c].abs_diff(stitched.rgb[right_idx + c]) as u64;
            seam_count += 1;
        }
    }
    let seam_mae = seam_diff_sum as f64 / seam_count as f64;
    assert!(
        seam_mae < 10.0,
        "360° wrap seam between first and last column has visible discontinuity: MAE={seam_mae:.2}"
    );

    // 4. Verify GPano metadata is populated with exact full-sphere dimensions.
    let gpano = stats.gpano_metadata.expect("horizontal 360 GPano metadata");
    assert!(gpano.use_panorama_viewer);
    assert_eq!(gpano.projection_type, "equirectangular");
    assert_eq!(gpano.full_pano_width_pixels, stats.output_width);
    assert_eq!(gpano.cropped_area_image_width_pixels, stats.output_width);
    assert_eq!(gpano.cropped_area_left_pixels, 0);
}

#[test]
fn vertical_panorama_is_portrait_upright_and_undistorted_up_to_180_degrees() {
    let frame_w = 240u32;
    let frame_h = 320u32;
    let hfov_deg = 48.0; // Portrait phone orientation: HFOV ~48°, VFOV ~61.5°

    let cfg = StitchConfig {
        mode: PanoramaMode::Vertical,
        blend_mode: BlendMode::Feather,
        enable_alignment: true,
        enable_gain_compensation: true,
        ..StitchConfig::default()
    };
    let mut session = StitchSession::new(cfg);

    // Sweep vertically from -60° (ground) through horizon 0° up to +75° (sky/near zenith).
    let pitches = [-60.0, -28.0, 4.0, 38.0, 72.0];
    for &p in &pitches {
        let true_pose = CameraPose::new(25.0, p, 0.0);
        let rgb = render_synthetic_frame(frame_w, frame_h, hfov_deg, true_pose, 1.0);
        session
            .add_frame_rgb(frame_w, frame_h, rgb, true_pose, hfov_deg)
            .unwrap();
    }

    let (stitched, stats) = session
        .stitch_to_rgb(None)
        .expect("stitch vertical panorama");

    // 1. PM-18: Strictly portrait (height >> width, full native vertical sweep!).
    assert!(
        stats.output_height > stats.output_width * 2,
        "vertical panorama MUST be tall portrait, got {}x{}",
        stats.output_width,
        stats.output_height
    );

    // 2. PM-18: Default GPano XMP must NOT tag transverse vertical strip as equirectangular viewer
    //    (prevents Android/Immich viewers from flipping/stretching it sideways).
    assert!(
        stats.gpano_metadata.is_none(),
        "vertical transverse panorama should omit equirectangular viewer tag by default"
    );

    // 3. Verify upright orientation: top band must be blue sky (B > R), bottom band warm ground (R > B).
    let w = stitched.width as usize;
    let h = stitched.height as usize;
    let avg_band_rgb = |y_start: usize, y_end: usize| -> (f64, f64, f64) {
        let mut r = 0u64;
        let mut g = 0u64;
        let mut b = 0u64;
        let mut n = 0u64;
        for y in y_start..y_end {
            for x in (w / 4)..(3 * w / 4) {
                let idx = (y * w + x) * 3;
                r += u64::from(stitched.rgb[idx]);
                g += u64::from(stitched.rgb[idx + 1]);
                b += u64::from(stitched.rgb[idx + 2]);
                n += 1;
            }
        }
        (
            r as f64 / n as f64,
            g as f64 / n as f64,
            b as f64 / n as f64,
        )
    };

    let (top_r, _top_g, top_b) = avg_band_rgb(h / 12, h / 6);
    let (bot_r, _bot_g, bot_b) = avg_band_rgb(5 * h / 6, 11 * h / 12);
    assert!(
        top_b > top_r + 60.0,
        "top of vertical panorama should be blue sky (upright): top R={top_r:.1}, B={top_b:.1}"
    );
    assert!(
        bot_r > bot_b + 50.0,
        "bottom of vertical panorama should be warm ground (upright): bot R={bot_r:.1}, B={bot_b:.1}"
    );
}

#[test]
fn multi_row_360_photo_sphere_produces_2_to_1_equirectangular_with_immich_gpano() {
    let frame_w = 240u32;
    let frame_h = 180u32;
    let hfov_deg = 78.0; // Wide angle lens (~78° HFOV, ~62° VFOV)

    let cfg = StitchConfig {
        mode: PanoramaMode::PhotoSphere360,
        blend_mode: BlendMode::MultiBand,
        enable_alignment: true,
        enable_gain_compensation: true,
        enable_360_loop_closure: true,
        pose_heading_deg: 123.4,
        ..StitchConfig::default()
    };
    let mut session = StitchSession::new(cfg);

    // Multi-row sphere capture:
    // - 8 frames around horizon (pitch = 0°)
    // - 6 frames upper row (pitch = +45°)
    // - 6 frames lower row (pitch = -45°)
    // - 1 zenith cap (+86°) + 1 nadir cap (-86°)
    let mut poses = Vec::new();
    for i in 0..8 {
        poses.push(CameraPose::new(
            -180.0 + (i as f64) * 45.0,
            0.0,
            if i % 2 == 0 { 2.0 } else { -2.0 },
        ));
    }
    for i in 0..6 {
        poses.push(CameraPose::new(-180.0 + (i as f64) * 60.0, 45.0, 1.5));
    }
    for i in 0..6 {
        poses.push(CameraPose::new(-180.0 + (i as f64) * 60.0, -45.0, -1.5));
    }
    poses.push(CameraPose::new(0.0, 86.0, 0.0));
    poses.push(CameraPose::new(0.0, -86.0, 0.0));

    for &pose in &poses {
        let rgb = render_synthetic_frame(frame_w, frame_h, hfov_deg, pose, 1.0);
        session
            .add_frame_rgb(frame_w, frame_h, rgb, pose, hfov_deg)
            .unwrap();
    }

    let (jpeg_bytes, stats) = session
        .stitch_to_jpeg_bytes(None)
        .expect("stitch 360 Photo Sphere");

    // 1. Exact 2:1 equirectangular output dimensions!
    assert_eq!(
        stats.output_width,
        stats.output_height * 2,
        "360° Photo Sphere must be exact 2:1, got {}x{}",
        stats.output_width,
        stats.output_height
    );
    assert_eq!(stats.input_frame_count, 22);

    // 2. Verify GPano XMP APP1 embedded in the output JPEG.
    let xmp = extract_xmp_from_jpeg(&jpeg_bytes)
        .expect("scan JPEG markers")
        .expect("360 Photo Sphere must embed GPano XMP APP1");
    assert!(xmp.contains("GPano:UsePanoramaViewer=\"True\""));
    assert!(xmp.contains("GPano:ProjectionType=\"equirectangular\""));
    assert!(xmp.contains(&format!(
        "GPano:FullPanoWidthPixels=\"{}\"",
        stats.output_width
    )));
    assert!(xmp.contains(&format!(
        "GPano:FullPanoHeightPixels=\"{}\"",
        stats.output_height
    )));
    assert!(xmp.contains("GPano:CroppedAreaLeftPixels=\"0\""));
    assert!(xmp.contains("GPano:CroppedAreaTopPixels=\"0\""));
    assert!(xmp.contains("GPano:PoseHeadingDegrees=\"123.4\""));
    assert!(xmp.contains("GPano:SourcePhotosCount=\"22\""));

    // 3. Decode the finished JPEG with independent decoder & compare against exact spherical ground truth!
    let decoded = image::load_from_memory_with_format(&jpeg_bytes, ImageFormat::Jpeg)
        .expect("independent JPEG decode of 360 Photo Sphere")
        .to_rgb8();
    assert_eq!(
        decoded.dimensions(),
        (stats.output_width, stats.output_height)
    );

    let proj = OutputProjection::Equirectangular {
        width: stats.output_width,
        height: stats.output_height,
        full_pano_width: stats.output_width,
        full_pano_height: stats.output_height,
        cropped_left: 0,
        cropped_top: 0,
        yaw_min: -std::f64::consts::PI,
        pitch_max: std::f64::consts::FRAC_PI_2,
        px_per_rad: f64::from(stats.output_width) / std::f64::consts::TAU,
        wrap_horizontal: true,
    };

    let mut abs_err_sum: u64 = 0;
    let mut sample_count: u64 = 0;
    let mut black_pixels: u64 = 0;
    for y in (0..stats.output_height).step_by(6) {
        for x in (0..stats.output_width).step_by(6) {
            let p = decoded.get_pixel(x, y).0;
            if p == [0, 0, 0] {
                black_pixels += 1;
            }
            let gt = synthetic_world_color(proj.output_to_world(x as i32, y as i32));
            for c in 0..3 {
                abs_err_sum += p[c].abs_diff(gt[c]) as u64;
                sample_count += 1;
            }
        }
    }
    let mae = abs_err_sum as f64 / sample_count as f64;
    assert_eq!(
        black_pixels, 0,
        "full multi-row sphere should have zero uncovered black holes"
    );
    assert!(
        mae < 8.0,
        "360° Photo Sphere pixel error vs ground truth too high: MAE={mae:.2}"
    );
}

#[test]
fn disk_streaming_respects_tight_memory_budget_at_full_resolution() {
    let tmp = TempDirGuard::new("disk_stream");
    let frame_w = 640u32;
    let frame_h = 480u32;
    let hfov_deg = 60.0;
    let count = 12usize;
    let frame_bytes = u64::from(frame_w) * u64::from(frame_h) * 3; // 921,600 bytes per frame (~11 MB total!)

    // Budget is strictly smaller than 3 decoded frames (~2.5 MB), proving all 12 frames are NEVER
    // held simultaneously in RAM while still rendering at full native resolution!
    let tight_budget = frame_bytes * 2 + 512 * 1024;
    let cfg = StitchConfig {
        mode: PanoramaMode::Horizontal,
        blend_mode: BlendMode::Feather,
        memory_budget_bytes: tight_budget,
        jpeg_quality: 90,
        output_scale: 1.0,
        enable_alignment: false,
        enable_gain_compensation: false,
        ..StitchConfig::default()
    };

    let mut session = StitchSession::new(cfg);
    for i in 0..count {
        let yaw = -180.0 + (i as f64) * (360.0 / count as f64);
        let pose = CameraPose::new(yaw, 0.0, 0.0);
        let rgb = render_synthetic_frame(frame_w, frame_h, hfov_deg, pose, 1.0);
        let path = tmp.path().join(format!("frame_{i:02}.png"));
        save_rgb_png(&path, frame_w, frame_h, rgb);
        session.add_frame_file(path, pose, hfov_deg);
    }

    let out_jpeg = tmp.path().join("fullres_pano.jpg");
    let stats = session
        .stitch_to_jpeg_file(&out_jpeg, None)
        .expect("disk-streaming stitch to JPEG file");

    assert_eq!(stats.input_frame_count, count);
    assert!(
        stats.strips_rendered > 1,
        "must render across multiple streaming strips, got {}",
        stats.strips_rendered
    );
    assert!(
        stats.peak_cached_frames <= 2,
        "peak cached decoded frames ({}) exceeded tight budget cap of <= 2 out of {count} frames!",
        stats.peak_cached_frames
    );
    assert!(
        stats.cache_evictions > 0,
        "LRU cache must evict frames when budget < total input frames"
    );

    // Native full-res width for 640px @ 60° HFOV: focal = 320 / tan(30°) ≈ 554.25 -> 2*pi*f ≈ 3482 px!
    assert!(
        stats.output_width >= 3300,
        "PM-17 full resolution violated: expected >= 3300px wide, got {}",
        stats.output_width
    );

    // Verify file on disk is a valid JPEG with embedded GPano XMP and exact full-res dimensions.
    let bytes = fs::read(&out_jpeg).expect("read output jpeg");
    assert_eq!(&bytes[0..2], &[0xFF, 0xD8]);
    let xmp = extract_xmp_from_jpeg(&bytes)
        .expect("parse APP1")
        .expect("GPano XMP must exist in output JPEG");
    assert!(xmp.contains("GPano:UsePanoramaViewer=\"True\""));
    assert!(xmp.contains("GPano:ProjectionType=\"equirectangular\""));

    let decoded = image::open(&out_jpeg)
        .expect("independent decoder opens disk-streamed JPEG")
        .to_rgb8();
    assert_eq!(
        decoded.dimensions(),
        (stats.output_width, stats.output_height)
    );
}

#[test]
fn gpano_xmp_injection_roundtrip_on_external_jpeg_remains_decodable() {
    // Encode a JPEG using the independent `image` crate, inject GPano XMP, then verify both XMP
    // extraction and independent re-decoding succeed cleanly.
    let mut img = RgbImage::new(256, 128);
    for (x, y, px) in img.enumerate_pixels_mut() {
        *px = image::Rgb([(x % 256) as u8, (y * 2 % 256) as u8, 128]);
    }
    let mut encoded = std::io::Cursor::new(Vec::new());
    img.write_to(&mut encoded, ImageFormat::Jpeg)
        .expect("encode JPEG via image crate");

    let meta = GpanoMetadata::full_equirectangular(256, 128, 270.5, Some(18));
    let with_xmp = inject_xmp_into_jpeg(encoded.get_ref(), &meta).expect("inject XMP");

    let extracted = extract_xmp_from_jpeg(&with_xmp)
        .expect("extract XMP")
        .expect("XMP must be present");
    assert!(extracted.contains("GPano:UsePanoramaViewer=\"True\""));
    assert!(extracted.contains("GPano:ProjectionType=\"equirectangular\""));
    assert!(extracted.contains("GPano:FullPanoWidthPixels=\"256\""));
    assert!(extracted.contains("GPano:FullPanoHeightPixels=\"128\""));
    assert!(extracted.contains("GPano:PoseHeadingDegrees=\"270.5\""));

    let decoded = image::load_from_memory_with_format(&with_xmp, ImageFormat::Jpeg)
        .expect("JPEG with injected GPano XMP must decode cleanly")
        .to_rgb8();
    assert_eq!(decoded.dimensions(), (256, 128));
}

extern "C" fn test_progress_cb(progress: f32, user_data: *mut c_void) {
    assert!((0.0..=1.0).contains(&progress));
    if !user_data.is_null() {
        // SAFETY: Test passes pointer to live AtomicU32.
        let counter = unsafe { &*(user_data as *const AtomicU32) };
        counter.fetch_add(1, Ordering::Relaxed);
    }
}

#[test]
fn c_abi_ffi_session_lifecycle_and_error_handling() {
    let tmp = TempDirGuard::new("ffi");

    // Version string check.
    let version = unsafe { CStr::from_ptr(panorama_stitcher_version()) }
        .to_str()
        .expect("UTF-8 version");
    assert!(!version.is_empty());

    // Null-safety checks.
    assert_eq!(
        unsafe {
            panorama_session_add_frame_file(
                std::ptr::null_mut(),
                std::ptr::null(),
                0.0,
                0.0,
                0.0,
                60.0,
            )
        },
        PanoramaStatus::InvalidArgument
    );

    let cfg = PanoramaConfigC {
        mode: PanoramaModeC::Horizontal,
        blend_mode: PanoramaBlendModeC::MultiBand,
        memory_budget_bytes: 8 * 1024 * 1024,
        jpeg_quality: 90,
        output_scale: 1.0,
        max_output_width: 0,
        enable_alignment: true,
        enable_gain_compensation: true,
        enable_360_loop_closure: false,
        write_gpano_xmp: 1,
        pose_heading_deg: 15.0,
    };

    let handle = unsafe { panorama_session_create(&cfg) };
    assert!(!handle.is_null());

    // Stitching with 0 frames must report InsufficientFrames and populate last_error.
    let out_path = tmp.path().join("ffi_out.jpg");
    let out_c = CString::new(out_path.to_str().unwrap()).unwrap();
    let empty_status = unsafe {
        panorama_session_stitch_to_jpeg(
            handle,
            out_c.as_ptr(),
            None,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        )
    };
    assert_eq!(empty_status, PanoramaStatus::InsufficientFrames);
    let err_msg = unsafe { CStr::from_ptr(panorama_session_last_error(handle)) }
        .to_str()
        .unwrap();
    assert!(!err_msg.is_empty());

    // Add 3 overlapping synthetic frames on disk and stitch through the C ABI.
    for (idx, &yaw) in [-30.0f32, 0.0, 30.0].iter().enumerate() {
        let rgb = render_synthetic_frame(
            200,
            150,
            60.0,
            CameraPose::new(f64::from(yaw), 0.0, 0.0),
            1.0,
        );
        let fpath = tmp.path().join(format!("ffi_frame_{idx}.png"));
        save_rgb_png(&fpath, 200, 150, rgb);
        let fpath_c = CString::new(fpath.to_str().unwrap()).unwrap();
        let st = unsafe {
            panorama_session_add_frame_file(handle, fpath_c.as_ptr(), yaw, 0.0, 0.0, 60.0)
        };
        assert_eq!(st, PanoramaStatus::Ok);
    }

    let cb_calls = AtomicU32::new(0);
    let mut stats_c = PanoramaStatsC::default();
    let status = unsafe {
        panorama_session_stitch_to_jpeg(
            handle,
            out_c.as_ptr(),
            Some(test_progress_cb),
            (&cb_calls as *const AtomicU32) as *mut c_void,
            &mut stats_c,
        )
    };
    assert_eq!(status, PanoramaStatus::Ok);
    assert!(cb_calls.load(Ordering::Relaxed) >= 2);
    assert!(stats_c.output_width > 250);
    assert!(stats_c.output_height > 100);
    assert_eq!(stats_c.input_frame_count, 3);
    assert!(stats_c.gpano_xmp_written);

    let decoded = image::open(&out_path)
        .expect("FFI output JPEG must be decodable")
        .to_rgb8();
    assert_eq!(
        decoded.dimensions(),
        (stats_c.output_width, stats_c.output_height)
    );

    unsafe {
        panorama_session_destroy(handle);
        panorama_session_destroy(std::ptr::null_mut());
    }
}

fn build_exif_orientation_app1(orientation: u16, big_endian: bool) -> Vec<u8> {
    let mut tiff = Vec::with_capacity(26);
    let push_u16 = |buf: &mut Vec<u8>, v: u16| {
        if big_endian {
            buf.extend_from_slice(&v.to_be_bytes());
        } else {
            buf.extend_from_slice(&v.to_le_bytes());
        }
    };
    let push_u32 = |buf: &mut Vec<u8>, v: u32| {
        if big_endian {
            buf.extend_from_slice(&v.to_be_bytes());
        } else {
            buf.extend_from_slice(&v.to_le_bytes());
        }
    };

    tiff.extend_from_slice(if big_endian { b"MM" } else { b"II" });
    push_u16(&mut tiff, 42);
    push_u32(&mut tiff, 8);
    push_u16(&mut tiff, 1); // 1 IFD0 entry
    push_u16(&mut tiff, 0x0112); // Orientation tag
    push_u16(&mut tiff, 3); // SHORT
    push_u32(&mut tiff, 1); // count = 1
    push_u16(&mut tiff, orientation);
    push_u16(&mut tiff, 0);
    push_u32(&mut tiff, 0); // next IFD offset = 0

    let seg_len = (2 + 6 + tiff.len()) as u16;
    let mut seg = Vec::with_capacity(2 + seg_len as usize);
    seg.extend_from_slice(&[0xFF, 0xE1]);
    seg.extend_from_slice(&seg_len.to_be_bytes());
    seg.extend_from_slice(b"Exif\0\0");
    seg.extend_from_slice(&tiff);
    seg
}

/// Saves an upright RGB24 frame as a JPEG transformed by the inverse of `exif_orientation` and
/// tagged with a real APP1 Exif header (Little-Endian `II` or Big-Endian `MM`).
fn save_jpeg_with_exif_orientation(
    path: &Path,
    upright_w: u32,
    upright_h: u32,
    upright_rgb: Vec<u8>,
    exif_orientation: u8,
    big_endian: bool,
) {
    let upright = DynamicImage::ImageRgb8(
        RgbImage::from_raw(upright_w, upright_h, upright_rgb).expect("valid upright rgb"),
    );
    let stored = match exif_orientation {
        1 => upright,
        3 => upright.rotate180(),
        6 => upright.rotate270(),
        8 => upright.rotate90(),
        other => panic!("unsupported test orientation {other}"),
    };

    let mut raw_jpeg = Vec::new();
    {
        let mut enc = JpegEncoder::new_with_quality(&mut raw_jpeg, 96);
        enc.encode_image(&stored).expect("encode exif test jpeg");
    }
    assert_eq!(&raw_jpeg[0..2], &[0xFF, 0xD8]);

    let exif_app1 = build_exif_orientation_app1(u16::from(exif_orientation), big_endian);
    let mut out = Vec::with_capacity(raw_jpeg.len() + exif_app1.len());
    out.extend_from_slice(&raw_jpeg[0..2]);
    out.extend_from_slice(&exif_app1);
    out.extend_from_slice(&raw_jpeg[2..]);
    fs::write(path, out).expect("write exif jpeg to disk");
}

#[test]
fn exif_orientation_6_portrait_jpegs_stitch_upright_vertical_panorama() {
    let tmp = TempDirGuard::new("exif_vertical");
    let upright_w = 240u32;
    let upright_h = 320u32;
    let hfov_deg = 48.0;
    let pitches = [-56.0, -26.0, 4.0, 34.0, 64.0];

    let cfg = StitchConfig {
        mode: PanoramaMode::Vertical,
        blend_mode: BlendMode::Feather,
        enable_alignment: true,
        enable_gain_compensation: true,
        ..StitchConfig::default()
    };
    let mut exif_session = StitchSession::new(cfg.clone());
    let mut ref_session = StitchSession::new(cfg);
    let mut file_inputs = Vec::new();

    for (idx, &pitch) in pitches.iter().enumerate() {
        let pose = CameraPose::new(15.0, pitch, 0.0);
        let upright_rgb = render_synthetic_frame(upright_w, upright_h, hfov_deg, pose, 1.0);

        // Save Android/Pixel-style landscape sensor pixels (320x240) with EXIF Orientation=6
        // (alternating Little-Endian II and Big-Endian MM).
        let exif_path = tmp.path().join(format!("portrait_orient6_{idx}.jpg"));
        save_jpeg_with_exif_orientation(
            &exif_path,
            upright_w,
            upright_h,
            upright_rgb.clone(),
            6,
            idx % 2 == 1,
        );
        file_inputs.push(FrameInput::from_file(&exif_path, pose, hfov_deg));
        exif_session.add_frame_file(&exif_path, pose, hfov_deg);

        // Reference unrotated JPEG (EXIF Orientation=1).
        let ref_path = tmp.path().join(format!("portrait_ref_{idx}.jpg"));
        save_jpeg_with_exif_orientation(&ref_path, upright_w, upright_h, upright_rgb, 1, false);
        ref_session.add_frame_file(&ref_path, pose, hfov_deg);
    }

    // Verify header-only probing swaps stored 320x240 -> upright 240x320.
    let descriptors = probe_descriptors(&file_inputs).expect("probe orientation-6 files");
    for d in &descriptors {
        assert_eq!((d.width, d.height), (upright_w, upright_h));
    }

    let (stitched, stats) = exif_session
        .stitch_to_rgb(None)
        .expect("stitch EXIF-6 vertical panorama");
    let (reference, ref_stats) = ref_session
        .stitch_to_rgb(None)
        .expect("stitch reference vertical panorama");

    assert_eq!(
        (stats.output_width, stats.output_height),
        (ref_stats.output_width, ref_stats.output_height),
        "EXIF-6 stitch dimensions must match unrotated portrait reference"
    );
    assert!(
        stats.output_height > stats.output_width * 2,
        "EXIF-6 vertical panorama must be tall portrait, got {}x{}",
        stats.output_width,
        stats.output_height
    );

    // Top band must be blue sky, bottom band warm ground (upright, undistorted PM-18).
    let w = stitched.width as usize;
    let h = stitched.height as usize;
    let avg_band = |y0: usize, y1: usize| -> (f64, f64) {
        let (mut r, mut b, mut n) = (0u64, 0u64, 0u64);
        for y in y0..y1 {
            for x in (w / 4)..(3 * w / 4) {
                let idx = (y * w + x) * 3;
                r += u64::from(stitched.rgb[idx]);
                b += u64::from(stitched.rgb[idx + 2]);
                n += 1;
            }
        }
        (r as f64 / n as f64, b as f64 / n as f64)
    };
    let (top_r, top_b) = avg_band(h / 12, h / 6);
    let (bot_r, bot_b) = avg_band(5 * h / 6, 11 * h / 12);
    assert!(
        top_b > top_r + 60.0,
        "top of EXIF-6 vertical panorama must be blue sky: R={top_r:.1}, B={top_b:.1}"
    );
    assert!(
        bot_r > bot_b + 50.0,
        "bottom of EXIF-6 vertical panorama must be warm ground: R={bot_r:.1}, B={bot_b:.1}"
    );

    let mae: f64 = stitched
        .rgb
        .iter()
        .zip(reference.rgb.iter())
        .map(|(&a, &b)| f64::from(a.abs_diff(b)))
        .sum::<f64>()
        / stitched.rgb.len() as f64;
    assert!(
        mae < 5.0,
        "EXIF-6 vertical stitch diverged from upright reference: MAE={mae:.2}"
    );
}

#[test]
fn exif_mixed_orientations_1_3_6_8_stitch_horizontal_panorama_matching_reference() {
    let tmp = TempDirGuard::new("exif_mixed_horiz");
    let upright_w = 200u32;
    let upright_h = 260u32;
    let hfov_deg = 48.0;
    let yaws = [-45.0, -15.0, 15.0, 45.0];
    let orientations = [(1u8, false), (3u8, true), (6u8, false), (8u8, true)];

    let cfg = StitchConfig {
        mode: PanoramaMode::Horizontal,
        blend_mode: BlendMode::MultiBand,
        enable_alignment: true,
        enable_gain_compensation: true,
        enable_360_loop_closure: false,
        ..StitchConfig::default()
    };
    let mut mixed_session = StitchSession::new(cfg.clone());
    let mut ref_session = StitchSession::new(cfg);

    for (idx, (&yaw, &(orient, big_endian))) in yaws.iter().zip(orientations.iter()).enumerate() {
        let pose = CameraPose::new(yaw, 0.0, 0.0);
        let rgb = render_synthetic_frame(upright_w, upright_h, hfov_deg, pose, 1.0);

        let mixed_path = tmp.path().join(format!("mixed_o{orient}_{idx}.jpg"));
        save_jpeg_with_exif_orientation(
            &mixed_path,
            upright_w,
            upright_h,
            rgb.clone(),
            orient,
            big_endian,
        );
        mixed_session.add_frame_file(&mixed_path, pose, hfov_deg);

        let ref_path = tmp.path().join(format!("ref_{idx}.jpg"));
        save_jpeg_with_exif_orientation(&ref_path, upright_w, upright_h, rgb, 1, false);
        ref_session.add_frame_file(&ref_path, pose, hfov_deg);
    }

    let (mixed_img, mixed_stats) = mixed_session
        .stitch_to_rgb(None)
        .expect("stitch mixed EXIF orientations");
    let (ref_img, ref_stats) = ref_session
        .stitch_to_rgb(None)
        .expect("stitch unrotated reference");

    assert_eq!(
        (mixed_stats.output_width, mixed_stats.output_height),
        (ref_stats.output_width, ref_stats.output_height)
    );
    let mae: f64 = mixed_img
        .rgb
        .iter()
        .zip(ref_img.rgb.iter())
        .map(|(&a, &b)| f64::from(a.abs_diff(b)))
        .sum::<f64>()
        / mixed_img.rgb.len() as f64;
    assert!(
        mae < 5.0,
        "mixed EXIF 1/3/6/8 horizontal stitch diverged from reference: MAE={mae:.2}"
    );
}

#[test]
fn cancellation_via_progress_callback_aborts_mid_stitch_and_removes_partial_jpeg() {
    let tmp = TempDirGuard::new("cancel_rust");
    let frame_w = 320u32;
    let frame_h = 240u32;
    let hfov_deg = 60.0;

    let cfg = StitchConfig {
        mode: PanoramaMode::Horizontal,
        blend_mode: BlendMode::Feather,
        // Small RAM budget forces multiple streaming strips so cancellation hits mid-JPEG write.
        memory_budget_bytes: 1024 * 1024,
        enable_alignment: true,
        enable_gain_compensation: false,
        enable_360_loop_closure: false,
        ..StitchConfig::default()
    };
    let mut session = StitchSession::new(cfg);

    for (idx, &yaw) in [-60.0, -30.0, 0.0, 30.0, 60.0].iter().enumerate() {
        let pose = CameraPose::new(yaw, 0.0, 0.0);
        let rgb = render_synthetic_frame(frame_w, frame_h, hfov_deg, pose, 1.0);
        let path = tmp.path().join(format!("frame_{idx}.png"));
        save_rgb_png(&path, frame_w, frame_h, rgb);
        session.add_frame_file(path, pose, hfov_deg);
    }

    let cancel_handle = session.cancel_handle();
    let out_jpeg = tmp.path().join("cancelled_mid_strip.jpg");
    let mut saw_strip_progress = false;

    let mut progress_cb = |p: f32| {
        if p > 0.25 && !saw_strip_progress {
            saw_strip_progress = true;
            cancel_handle.cancel();
        }
    };

    let err = session
        .stitch_to_jpeg_file(&out_jpeg, Some(&mut progress_cb))
        .expect_err("mid-stitch cancellation must return Err(StitchError::Cancelled)");
    assert!(
        matches!(err, StitchError::Cancelled),
        "expected StitchError::Cancelled, got {err:?}"
    );
    assert!(
        saw_strip_progress,
        "test must trigger cancellation after strip rendering has begun"
    );
    assert!(
        !out_jpeg.exists(),
        "partially written output JPEG must be removed on cancellation"
    );

    // Resetting cancellation allows the same session to complete cleanly.
    session.reset_cancel();
    assert!(!session.is_cancelled());
    let stats = session
        .stitch_to_jpeg_file(&out_jpeg, None)
        .expect("re-running stitch after reset_cancel must succeed");
    assert!(out_jpeg.exists());
    assert!(stats.strips_rendered > 1);
}

struct FfiCancelCallbackCtx {
    session: *const PanoramaSessionHandle,
    triggered: AtomicBool,
}

extern "C" fn ffi_cancel_on_strip_cb(progress: f32, user_data: *mut c_void) {
    if progress > 0.25 && !user_data.is_null() {
        // SAFETY: Test passes pointer to live FfiCancelCallbackCtx.
        let ctx = unsafe { &*(user_data as *const FfiCancelCallbackCtx) };
        if !ctx.triggered.swap(true, Ordering::AcqRel) {
            unsafe {
                panorama_session_cancel(ctx.session);
            }
        }
    }
}

struct ThreadSyncCallbackCtx {
    render_started: Arc<AtomicBool>,
    cancel_posted: Arc<AtomicBool>,
}

extern "C" fn ffi_wait_for_bg_cancel_cb(progress: f32, user_data: *mut c_void) {
    if progress > 0.25 && !user_data.is_null() {
        // SAFETY: Test passes pointer to live ThreadSyncCallbackCtx.
        let ctx = unsafe { &*(user_data as *const ThreadSyncCallbackCtx) };
        ctx.render_started.store(true, Ordering::Release);
        let deadline = Instant::now() + Duration::from_secs(2);
        while !ctx.cancel_posted.load(Ordering::Acquire) && Instant::now() < deadline {
            thread::sleep(Duration::from_millis(2));
        }
    }
}

struct SendTokenPtr(*const PanoramaCancelToken);
// SAFETY: `PanoramaCancelToken` wraps a lock-free `Arc<AtomicBool>` designed for cross-thread use.
unsafe impl Send for SendTokenPtr {}

#[test]
fn c_abi_ffi_cancellation_via_session_cancel_and_concurrent_tokens_cleans_up_file() {
    let tmp = TempDirGuard::new("ffi_cancel");

    // Null-safety checks for all new cancellation FFI functions.
    unsafe {
        panorama_session_cancel(std::ptr::null());
        panorama_session_reset_cancel(std::ptr::null());
        panorama_cancel_token_cancel(std::ptr::null());
        panorama_cancel_token_reset(std::ptr::null());
        assert!(!panorama_cancel_token_is_cancelled(std::ptr::null()));
        assert!(panorama_session_create_cancel_token(std::ptr::null()).is_null());
        panorama_cancel_token_destroy(std::ptr::null_mut());
    }

    let cfg = PanoramaConfigC {
        mode: PanoramaModeC::Horizontal,
        blend_mode: PanoramaBlendModeC::Feather,
        memory_budget_bytes: 1024 * 1024,
        jpeg_quality: 88,
        output_scale: 1.0,
        max_output_width: 0,
        enable_alignment: false,
        enable_gain_compensation: false,
        enable_360_loop_closure: false,
        write_gpano_xmp: 1,
        pose_heading_deg: 0.0,
    };
    let handle = unsafe { panorama_session_create(&cfg) };
    assert!(!handle.is_null());

    for (idx, &yaw) in [-60.0f32, -30.0, 0.0, 30.0, 60.0].iter().enumerate() {
        let rgb = render_synthetic_frame(
            320,
            240,
            60.0,
            CameraPose::new(f64::from(yaw), 0.0, 0.0),
            1.0,
        );
        let fpath = tmp.path().join(format!("ffi_cancel_frame_{idx}.png"));
        save_rgb_png(&fpath, 320, 240, rgb);
        let fpath_c = CString::new(fpath.to_str().unwrap()).unwrap();
        let st = unsafe {
            panorama_session_add_frame_file(handle, fpath_c.as_ptr(), yaw, 0.0, 0.0, 60.0)
        };
        assert_eq!(st, PanoramaStatus::Ok);
    }

    // 1. Pre-cancelled session returns Cancelled immediately without creating output file.
    let out_pre = tmp.path().join("pre_cancelled.jpg");
    let out_pre_c = CString::new(out_pre.to_str().unwrap()).unwrap();
    unsafe { panorama_session_cancel(handle) };
    let status_pre = unsafe {
        panorama_session_stitch_to_jpeg(
            handle,
            out_pre_c.as_ptr(),
            None,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        )
    };
    assert_eq!(status_pre, PanoramaStatus::Cancelled);
    assert!(!out_pre.exists());
    let err_str = unsafe { CStr::from_ptr(panorama_session_last_error(handle)) }
        .to_str()
        .unwrap();
    assert!(
        err_str.contains("cancelled"),
        "expected cancellation error message, got: {err_str}"
    );
    unsafe { panorama_session_reset_cancel(handle) };

    // 2. Mid-stitch cancellation directly from inside progress callback (lock-free, no deadlock).
    let out_cb = tmp.path().join("cb_cancelled.jpg");
    let out_cb_c = CString::new(out_cb.to_str().unwrap()).unwrap();
    let cb_ctx = FfiCancelCallbackCtx {
        session: handle,
        triggered: AtomicBool::new(false),
    };
    let status_cb = unsafe {
        panorama_session_stitch_to_jpeg(
            handle,
            out_cb_c.as_ptr(),
            Some(ffi_cancel_on_strip_cb),
            (&cb_ctx as *const FfiCancelCallbackCtx) as *mut c_void,
            std::ptr::null_mut(),
        )
    };
    assert_eq!(status_cb, PanoramaStatus::Cancelled);
    assert!(cb_ctx.triggered.load(Ordering::Acquire));
    assert!(!out_cb.exists());
    unsafe { panorama_session_reset_cancel(handle) };

    // 3. Cross-thread mid-stitch cancellation via `panorama_session_create_cancel_token`.
    let session_token = unsafe { panorama_session_create_cancel_token(handle) };
    assert!(!session_token.is_null());
    assert!(!unsafe { panorama_cancel_token_is_cancelled(session_token) });

    let render_started = Arc::new(AtomicBool::new(false));
    let cancel_posted = Arc::new(AtomicBool::new(false));
    let bg_started = Arc::clone(&render_started);
    let bg_posted = Arc::clone(&cancel_posted);
    let bg_token = SendTokenPtr(session_token);

    let bg_thread = thread::spawn(move || {
        let token_ptr = bg_token;
        let deadline = Instant::now() + Duration::from_secs(5);
        while !bg_started.load(Ordering::Acquire) && Instant::now() < deadline {
            thread::sleep(Duration::from_millis(2));
        }
        unsafe { panorama_cancel_token_cancel(token_ptr.0) };
        bg_posted.store(true, Ordering::Release);
    });

    let out_thread = tmp.path().join("thread_cancelled.jpg");
    let out_thread_c = CString::new(out_thread.to_str().unwrap()).unwrap();
    let sync_ctx = ThreadSyncCallbackCtx {
        render_started,
        cancel_posted,
    };
    let status_thread = unsafe {
        panorama_session_stitch_to_jpeg(
            handle,
            out_thread_c.as_ptr(),
            Some(ffi_wait_for_bg_cancel_cb),
            (&sync_ctx as *const ThreadSyncCallbackCtx) as *mut c_void,
            std::ptr::null_mut(),
        )
    };
    bg_thread.join().expect("join cancel thread");
    assert_eq!(status_thread, PanoramaStatus::Cancelled);
    assert!(unsafe { panorama_cancel_token_is_cancelled(session_token) });
    assert!(!out_thread.exists());
    unsafe { panorama_cancel_token_reset(session_token) };
    assert!(!unsafe { panorama_cancel_token_is_cancelled(session_token) });

    // 4. Standalone external `PanoramaCancelToken` via `panorama_session_stitch_to_jpeg_cancellable`.
    let ext_token = panorama_cancel_token_create();
    assert!(!ext_token.is_null());

    let render_started_2 = Arc::new(AtomicBool::new(false));
    let cancel_posted_2 = Arc::new(AtomicBool::new(false));
    let bg_started_2 = Arc::clone(&render_started_2);
    let bg_posted_2 = Arc::clone(&cancel_posted_2);
    let bg_ext_token = SendTokenPtr(ext_token);

    let bg_thread_2 = thread::spawn(move || {
        let token_ptr = bg_ext_token;
        let deadline = Instant::now() + Duration::from_secs(5);
        while !bg_started_2.load(Ordering::Acquire) && Instant::now() < deadline {
            thread::sleep(Duration::from_millis(2));
        }
        unsafe { panorama_cancel_token_cancel(token_ptr.0) };
        bg_posted_2.store(true, Ordering::Release);
    });

    let out_ext = tmp.path().join("ext_token_cancelled.jpg");
    let out_ext_c = CString::new(out_ext.to_str().unwrap()).unwrap();
    let sync_ctx_2 = ThreadSyncCallbackCtx {
        render_started: render_started_2,
        cancel_posted: cancel_posted_2,
    };
    let status_ext = unsafe {
        panorama_session_stitch_to_jpeg_cancellable(
            handle,
            out_ext_c.as_ptr(),
            ext_token,
            Some(ffi_wait_for_bg_cancel_cb),
            (&sync_ctx_2 as *const ThreadSyncCallbackCtx) as *mut c_void,
            std::ptr::null_mut(),
        )
    };
    bg_thread_2.join().expect("join ext cancel thread");
    assert_eq!(status_ext, PanoramaStatus::Cancelled);
    assert!(!out_ext.exists());

    // Destroying the session BEFORE cancelling/destroying `session_token` must remain memory-safe!
    unsafe {
        panorama_session_destroy(handle);
        panorama_cancel_token_cancel(session_token);
        assert!(panorama_cancel_token_is_cancelled(session_token));
        panorama_cancel_token_destroy(session_token);
        panorama_cancel_token_destroy(ext_token);
    }
}

/// Fraction-free check: the synthetic scene never goes below 8, so pure black is an uncovered pixel.
fn uncovered_pixels(rgb: &[u8]) -> usize {
    rgb.chunks_exact(3).filter(|px| px == &[0, 0, 0]).count()
}

fn stitch_sweep(mode: PanoramaMode, poses: &[CameraPose]) -> panorama_stitcher::StitchStats {
    let (w, h, hfov) = if mode == PanoramaMode::Vertical {
        (240, 180, 62.0)
    } else {
        (180, 240, 48.0)
    };
    let mut session = StitchSession::new(StitchConfig {
        mode,
        blend_mode: BlendMode::MultiBand,
        pose_heading_deg: 100.0,
        ..StitchConfig::default()
    });
    for &pose in poses {
        let rgb = render_synthetic_frame(w, h, hfov, pose, 1.0);
        session.add_frame_rgb(w, h, rgb, pose, hfov).unwrap();
    }
    let (image, stats) = session.stitch_to_rgb(None).expect("stitch sweep");
    assert_eq!(
        uncovered_pixels(&image.rgb),
        0,
        "black border in {mode:?} {}x{}",
        stats.output_width,
        stats.output_height
    );
    stats
}

/// Hand-held wobble within the capture tolerance.
fn wobble(i: usize) -> (f64, f64) {
    let t = i as f64;
    (2.6 * (t * 2.1).sin(), 4.5 * (t * 1.3).cos())
}

#[test]
fn shaky_partial_sweeps_have_no_black_border_and_no_360_tag() {
    for (pitch, direction) in [(0.0, 1.0), (0.0, -1.0), (28.0, 1.0)] {
        let poses: Vec<_> = (0..4)
            .map(|i| {
                let (dp, roll) = wobble(i);
                CameraPose::new(direction * 29.0 * i as f64, pitch + dp, roll)
            })
            .collect();
        let stats = stitch_sweep(PanoramaMode::Horizontal, &poses);
        assert!(
            stats.output_width > stats.output_height,
            "crop lost too much: {}x{}",
            stats.output_width,
            stats.output_height
        );
        assert!(
            stats.gpano_metadata.is_none(),
            "partial sweep stays editable"
        );
    }
}

/// The three ways to swing the phone down a slope from #268, all with the same method.
#[test]
fn free_sweeps_fill_their_picture_whatever_way_the_phone_was_turned() {
    let start = CameraPose::new(-40.0, -45.0, 0.0).camera_to_world();
    let circle = |t: f64| CameraPose::new(-45.0 + 90.0 * t, -45.0, 0.0);
    let rolled =
        |t: f64| CameraPose::from_matrix(start.mul_mat(Mat3::rot_yaw((80.0 * t).to_radians())));
    let shaky = |t: f64| {
        CameraPose::new(
            -45.0 + 90.0 * t,
            -45.0 + 18.0 * t + 6.0 * (9.0 * t).sin(),
            12.0 * (5.0 * t).sin(),
        )
    };
    // Width times height in degrees, from the independent simulation in the issue with this field of view.
    let ways: [(&dyn Fn(f64) -> CameraPose, f64); 3] = [
        (&circle, 91.0 * 49.0),
        (&rolled, 127.0 * 53.0),
        (&shaky, 98.0 * 60.0),
    ];
    let px_per_deg = 90.0 / 24f64.to_radians().tan() * 1f64.to_radians();
    for (i, (way, expected)) in ways.into_iter().enumerate() {
        let poses: Vec<_> = (0..7).map(|k| way(f64::from(k) / 6.0)).collect();
        // stitch_sweep fails on any black pixel
        let stats = stitch_sweep(PanoramaMode::Free, &poses);
        let area = f64::from(stats.output_width) * f64::from(stats.output_height);
        let share = area / px_per_deg / px_per_deg / expected;
        assert!(
            (0.95..1.05).contains(&share),
            "way {i}: {}x{} is {share:.2} of the simulated picture",
            stats.output_width,
            stats.output_height
        );
        assert!(stats.gpano_metadata.is_none());
    }
}

#[test]
fn a_free_sweep_along_the_horizon_is_the_ordinary_panorama() {
    let poses: Vec<_> = (0..4)
        .map(|i| CameraPose::new(29.0 * f64::from(i), 0.0, 0.0))
        .collect();
    let free = stitch_sweep(PanoramaMode::Free, &poses);
    let level = stitch_sweep(PanoramaMode::Horizontal, &poses);
    assert!(free.output_width.abs_diff(level.output_width) < 8);
    assert!(free.output_height.abs_diff(level.output_height) < 8);
}

/// The app's viewer reads the angles there, Immich must not (#345).
#[test]
fn a_partial_sweep_says_its_angles_in_a_comment_only() {
    for (mode, word) in [
        (PanoramaMode::Horizontal, "horizontal"),
        (PanoramaMode::Vertical, "vertical"),
    ] {
        let vertical = mode == PanoramaMode::Vertical;
        let (w, h, hfov) = if vertical {
            (240, 180, 62.0)
        } else {
            (180, 240, 48.0)
        };
        let mut session = StitchSession::new(StitchConfig {
            mode,
            ..StitchConfig::default()
        });
        for i in 0..4 {
            let turn = 25.0 * f64::from(i);
            let pose = if vertical {
                CameraPose::new(0.0, turn - 40.0, 0.0)
            } else {
                CameraPose::new(turn, 0.0, 0.0)
            };
            let rgb = render_synthetic_frame(w, h, hfov, pose, 1.0);
            session.add_frame_rgb(w, h, rgb, pose, hfov).unwrap();
        }
        let (jpeg, stats) = session.stitch_to_jpeg_bytes(None).unwrap();
        assert!(extract_xmp_from_jpeg(&jpeg).unwrap().is_none());
        let head = String::from_utf8_lossy(&jpeg[..1024]).into_owned();
        assert!(head.contains(&format!("Panorama=\"{word}\"")), "{head}");
        let full: f64 = head
            .split("FullPanoWidthPixels=\"")
            .nth(1)
            .and_then(|rest| rest.split('"').next())
            .unwrap()
            .parse()
            .unwrap();
        let along = if vertical {
            stats.output_height
        } else {
            stats.output_width
        };
        let degrees = 360.0 * f64::from(along) / full;
        // 75 degrees between the outer photos plus one photo, less the crop.
        assert!((100.0..125.0).contains(&degrees), "{word}: {degrees}");
        assert!(image::load_from_memory(&jpeg).is_ok());
    }
}

#[test]
fn full_ring_keeps_360_degrees_and_a_missing_frame_leaves_a_clean_partial_sweep() {
    let ring: Vec<_> = (0..12)
        .map(|i| {
            let (dp, roll) = wobble(i);
            CameraPose::new(30.0 * i as f64, dp, roll)
        })
        .collect();
    let full = stitch_sweep(PanoramaMode::Horizontal, &ring)
        .gpano_metadata
        .expect("GPano");
    assert_eq!(
        full.cropped_area_image_width_pixels,
        full.full_pano_width_pixels
    );
    assert!((full.pose_heading_degrees - 100.0).abs() < 0.1);

    // 12 degrees stay open here, still inside the planner's "full ring" tolerance.
    let partial = stitch_sweep(PanoramaMode::Horizontal, &ring[..11]);
    assert!(partial.gpano_metadata.is_none());
    assert!(partial.output_width > full.full_pano_width_pixels * 8 / 10);
    assert!(partial.output_height > 100);
}

#[test]
fn shaky_vertical_sweeps_have_no_black_border_in_either_direction() {
    for pitches in [
        [-70.0, -42.0, -14.0, 14.0, 42.0, 70.0],
        [70.0, 42.0, 14.0, -14.0, -42.0, -70.0],
    ] {
        let poses: Vec<_> = pitches
            .iter()
            .enumerate()
            .map(|(i, &pitch)| {
                let (dyaw, roll) = wobble(i);
                CameraPose::new(dyaw, pitch, roll)
            })
            .collect();
        let stats = stitch_sweep(PanoramaMode::Vertical, &poses);
        assert!(stats.output_height > stats.output_width * 2);
    }
}

/// Hard-edged coloured tiles, something corner matching can hold on to.
fn tiled_world(dir: Vec3) -> [u8; 3] {
    let (yaw, pitch) = dir_to_yaw_pitch(dir.normalized());
    let (u, v) = (
        (yaw.to_degrees() / 5.0).floor() as i64,
        (pitch.to_degrees() / 5.0).floor() as i64,
    );
    let mut hash = (u.rem_euclid(72) * 73 + v * 151 + 9000) as u32;
    hash = hash.wrapping_mul(0x9e37_79b1);
    hash ^= hash >> 15;
    hash = hash.wrapping_mul(0x85eb_ca77);
    [0, 8, 16].map(|shift| 50 + ((hash >> shift) & 0x7f) as u8)
}

fn photo_of(cam: &CameraModel, w: u32, h: u32, world: impl Fn(Vec3) -> [u8; 3]) -> Vec<u8> {
    (0..w * h)
        .flat_map(|k| world(cam.pixel_to_world(f64::from(k % w), f64::from(k / w))))
        .collect()
}

#[test]
fn a_ring_with_wrong_roll_and_focal_length_is_straightened_and_decoded_once() {
    let tmp = TempDirGuard::new("ring");
    let (w, h, hfov) = (480u32, 640u32, 56.0);
    let mut session = StitchSession::new(StitchConfig::default());
    // Starts left of the middle, sweeps right, then adds the photos left of the start.
    let order = [4, 5, 6, 7, 8, 9, 10, 3, 2, 1, 0];
    for (i, slot) in order.into_iter().enumerate() {
        let (dp, roll) = wobble(i);
        let truth = CameraPose::new(-180.0 + 32.7 * f64::from(slot), dp, roll);
        let path = tmp.path().join(format!("{i}.png"));
        let photo = photo_of(&CameraModel::new(w, h, hfov, truth), w, h, tiled_world);
        save_rgb_png(&path, w, h, photo);
        let felt = CameraPose::new(
            truth.yaw_deg + 0.3 * f64::from(slot),
            dp + 0.5 * (i as f64).cos(),
            roll + 0.8 * (i as f64 * 2.3).sin(),
        );
        session.add_frame_file(&path, felt, hfov * 1.03);
    }
    let (image, stats) = session.stitch_to_rgb(None).expect("stitch ring");
    assert!(stats.loop_closure_applied);
    assert_eq!(stats.disk_loads, 11, "each photo is decoded only once");

    // Every canvas pixel shows the world colour. Tile edges may be off by a pixel or two.
    let gpano = stats.gpano_metadata.expect("GPano");
    let full = f64::from(gpano.full_pano_width_pixels);
    let error = |shift_x: f64, shift_y: f64| -> f64 {
        let (mut sum, mut count) = (0.0, 0.0);
        for y in (4..image.height - 4).step_by(29) {
            for x in (0..image.width).step_by(23) {
                let yaw = (f64::from(x) + 0.5 + shift_x) / full * std::f64::consts::TAU
                    - std::f64::consts::PI;
                let row = f64::from(gpano.cropped_area_top_pixels + y) + 0.5 + shift_y;
                let pitch = (0.5 - row / (full * 0.5)) * std::f64::consts::PI;
                let want = tiled_world(
                    CameraPose::new(yaw.to_degrees(), pitch.to_degrees(), 0.0).forward(),
                );
                let at = ((y * image.width + x) * 3) as usize;
                for (c, want) in want.into_iter().enumerate() {
                    sum += f64::from(image.rgb[at + c].abs_diff(want));
                    count += 1.0;
                }
            }
        }
        sum / count
    };
    // The absolute heading keeps what drift is left, so search for it.
    let best = (-60..=60)
        .flat_map(|x| (-6..=6).map(move |y| (x, y)))
        .map(|(x, y)| error(f64::from(x), f64::from(y)))
        .fold(f64::MAX, f64::min);
    assert!(best < 6.0, "mean error {best:.2}, tiles are not aligned");
}

#[test]
fn a_near_object_that_moved_between_photos_is_not_blended_into_a_ghost() {
    let (w, h, hfov) = (480u32, 640u32, 56.0);
    let mut session = StitchSession::new(StitchConfig::default());
    for (yaw, post) in [(-15.0, -0.7), (15.0, 0.7)] {
        let pose = CameraPose::new(yaw, 0.0, 0.0);
        let photo = photo_of(&CameraModel::new(w, h, hfov, pose), w, h, |dir| {
            let (yaw, _) = dir_to_yaw_pitch(dir);
            if (yaw.to_degrees() - post).abs() < 1.0 {
                [255, 255, 255]
            } else {
                tiled_world(dir)
            }
        });
        session.add_frame_rgb(w, h, photo, pose, hfov).unwrap();
    }
    let (image, _) = session.stitch_to_rgb(None).expect("stitch");
    // The post is white, the wall never brighter than 177. Averaging both photos would leave only
    // the 0.6 degrees solid where the post overlaps itself, see-through stripes on both sides.
    // The brightness correction may tint the post a little, that is fine.
    let solid = image
        .rgb
        .chunks_exact(3)
        .filter(|p| p.iter().all(|&c| c >= 195))
        .count();
    let width = solid as f64 / f64::from(image.height);
    let degree = f64::from(w) * 0.5 / (hfov * 0.5f64).to_radians().tan() * 1f64.to_radians();
    assert!(
        (1.5..3.6).contains(&(width / degree)),
        "the post is {:.2} degrees wide",
        width / degree
    );
}

#[test]
fn a_vertical_sweep_at_arms_length_indoors_loses_nothing_between_the_photos() {
    // The arm lifts the phone while it tilts: the picture moves on by 32 degrees where the sensor feels 22.5.
    const STRETCH: f64 = 1.4;
    let (w, h, hfov) = (640u32, 480u32, 70.0);
    let mut session = StitchSession::new(StitchConfig {
        mode: PanoramaMode::Vertical,
        ..StitchConfig::default()
    });
    for i in 0..9 {
        let felt = -90.0 + 22.5 * f64::from(i);
        let truth = CameraPose::new(0.0, felt * STRETCH, 0.0);
        let photo = photo_of(&CameraModel::new(w, h, hfov, truth), w, h, tiled_world);
        session
            .add_frame_rgb(w, h, photo, CameraPose::new(0.0, felt, 0.0), hfov)
            .unwrap();
    }
    let (image, stats) = session.stitch_to_rgb(None).expect("stitch sweep");
    assert_eq!(stats.alignment_pairs_matched, 8);
    let px_per_deg = 320.0 / 35.0f64.to_radians().tan() * 1.0f64.to_radians();
    let degrees = f64::from(image.height) / px_per_deg;
    assert!(
        (degrees - 180.0 * STRETCH).abs() < 6.0,
        "{degrees:.0} degrees high"
    );

    // Down the middle every tile of the world is there, from below the feet to behind the head.
    let error = |shift: i32, scale: f64| -> f64 {
        let (mut sum, mut count) = (0.0, 0.0);
        for y in (20..image.height - 20).step_by(5) {
            let up = f64::from(image.height) * 0.5 - f64::from(y) - 0.5 + f64::from(shift);
            let (sa, ca) = 2.5f64.to_radians().sin_cos();
            let (sb, cb) = (up / px_per_deg * scale).to_radians().sin_cos();
            let want = tiled_world(Vec3::new(sa, ca * sb, ca * cb));
            let x = f64::from(image.width) * 0.5 + 2.5 * px_per_deg;
            let at = ((y * image.width + x as u32) * 3) as usize;
            for (c, want) in want.into_iter().enumerate() {
                sum += f64::from(image.rgb[at + c].abs_diff(want));
                count += 1.0;
            }
        }
        sum / count
    };
    let best = (-24..=24)
        .flat_map(|shift| (-4..=4).map(move |k| error(shift, 1.0 + 0.005 * f64::from(k))))
        .fold(f64::MAX, f64::min);
    assert!(best < 12.0, "mean error {best:.1}, tiles are missing");
}

#[test]
fn horizontal_indoor_arm_parallax_closes_360_without_steps() {
    // Indoors at arm's length, a 56 deg lens behaves like ~45 deg around the room (~1.28x zoom),
    // shifting every adjacent pair by ~8.5 deg relative to the sensor's prediction.
    // Dim luminance (0.25x) mirrors indoor walls when AE locked on a bright window.
    let (w, h) = (480u32, 640u32);
    let (true_hfov, sensor_hfov) = (45.0, 56.0);
    let count = 11usize;
    let step_deg = 360.0 / count as f64;

    let mut session = StitchSession::new(StitchConfig::default());
    for i in 0..count {
        let (dp, roll) = wobble(i);
        let true_yaw = -180.0 + step_deg * i as f64;
        let truth = CameraPose::new(true_yaw, dp * 0.4, roll * 0.4);
        let photo = photo_of(&CameraModel::new(w, h, true_hfov, truth), w, h, |dir| {
            tiled_world(dir).map(|c| (f32::from(c) * 0.25).round() as u8)
        });
        let felt = CameraPose::new(
            true_yaw + 0.35 * (i as f64),
            dp * 0.4 + 0.5 * (i as f64).cos(),
            roll * 0.4 + 0.6 * (i as f64 * 1.7).sin(),
        );
        session
            .add_frame_rgb(w, h, photo, felt, sensor_hfov)
            .unwrap();
    }

    let (image, stats) = session.stitch_to_rgb(None).expect("stitch indoor 360");
    assert_eq!(
        stats.alignment_pairs_matched, count,
        "every indoor pair must match despite ~8.5 deg arm-parallax shift"
    );
    assert!(stats.loop_closure_applied, "360 loop must close cleanly");

    let gpano = stats.gpano_metadata.expect("full 360 GPano");
    let full = f64::from(gpano.full_pano_width_pixels);
    let error = |shift_x: f64, shift_y: f64| -> f64 {
        let (mut sum, mut n) = (0.0, 0.0);
        for y in (8..image.height - 8).step_by(23) {
            for x in (0..image.width).step_by(29) {
                let yaw = (f64::from(x) + 0.5 + shift_x) / full * std::f64::consts::TAU
                    - std::f64::consts::PI;
                let row = f64::from(gpano.cropped_area_top_pixels + y) + 0.5 + shift_y;
                let pitch = (0.5 - row / (full * 0.5)) * std::f64::consts::PI;
                let want = tiled_world(
                    CameraPose::new(yaw.to_degrees(), pitch.to_degrees(), 0.0).forward(),
                )
                .map(|c| (f32::from(c) * 0.25).round() as u8);
                let at = ((y * image.width + x) * 3) as usize;
                for (c, want) in want.into_iter().enumerate() {
                    sum += f64::from(image.rgb[at + c].abs_diff(want));
                    n += 1.0;
                }
            }
        }
        sum / n
    };
    let best = (-80..=80)
        .step_by(2)
        .flat_map(|x| (-8..=8).step_by(2).map(move |y| (x, y)))
        .map(|(x, y)| error(f64::from(x), f64::from(y)))
        .fold(f64::MAX, f64::min);
    assert!(
        best < 4.0,
        "indoor arm-parallax 360 ring misaligned against ground truth: MAE={best:.2}"
    );
}

#[test]
fn photo_sphere_with_indoor_parallax_and_featureless_poles_stays_aligned() {
    // Indoor 360 sphere: arm parallax (~1.24x zoom), blank plaster ceiling, repeating floor rug,
    // and crisp tiled walls along the horizon. Featureless/repeating poles must not poison the
    // bundle adjustment with bogus fallback matches.
    let (w, h) = (240u32, 320u32);
    let (true_hfov, sensor_hfov) = (54.0, 66.0);
    let indoor_world = |dir: Vec3| -> [u8; 3] {
        let (yaw, pitch) = dir_to_yaw_pitch(dir.normalized());
        let deg = pitch.to_degrees();
        if deg > 50.0 {
            let shade = (182.0 - (deg - 50.0) * 0.3 + 2.0 * yaw.cos()).clamp(150.0, 200.0) as u8;
            [shade, shade, shade.saturating_sub(2)]
        } else if deg < -50.0 {
            // Repeating rug weave that easily fools unconstrained coarse correlation.
            let weave = 7.0 * (yaw * 24.0).sin() * (pitch * 36.0).cos();
            let v = (132.0 + weave).clamp(110.0, 155.0) as u8;
            [v, v.saturating_sub(4), v.saturating_sub(10)]
        } else {
            tiled_world(dir)
        }
    };

    let mut session = StitchSession::new(StitchConfig {
        mode: PanoramaMode::PhotoSphere360,
        blend_mode: BlendMode::MultiBand,
        ..StitchConfig::default()
    });
    let rings: &[(f64, usize, f64)] = &[
        (0.0, 10, 0.0),
        (38.0, 8, 3.5),
        (-38.0, 8, -3.5),
        (75.0, 4, 2.0),
        (-75.0, 4, -2.0),
    ];
    let mut idx = 0usize;
    for &(pitch, count, arm_pitch_bias) in rings {
        for k in 0..count {
            let yaw = -180.0 + (360.0 / count as f64) * k as f64;
            let roll = 1.5 * (idx as f64 * 1.3).sin();
            let truth = CameraPose::new(yaw, pitch, roll);
            let photo = photo_of(
                &CameraModel::new(w, h, true_hfov, truth),
                w,
                h,
                indoor_world,
            );
            // Sensor under-reports vertical arm lift/drop and has small jitter.
            let felt = CameraPose::new(
                yaw + 0.8 * (idx as f64 * 0.7).cos(),
                (pitch - arm_pitch_bias).clamp(-89.0, 89.0),
                roll + 0.7 * (idx as f64).sin(),
            );
            session
                .add_frame_rgb(w, h, photo, felt, sensor_hfov)
                .unwrap();
            idx += 1;
        }
    }

    let (image, stats) = session.stitch_to_rgb(None).expect("stitch indoor sphere");
    assert_eq!(stats.output_width, stats.output_height * 2);
    assert!(stats.gpano_metadata.is_some());
    assert_eq!(uncovered_pixels(&image.rgb), 0, "sphere must have no holes");

    // Check horizon band (|pitch| < 30 deg) against ground truth.
    let fw = f64::from(image.width);
    let fh = f64::from(image.height);
    let y_lo = image.height / 3;
    let y_hi = image.height * 2 / 3;
    let error = |shift_x: f64, shift_y: f64| -> f64 {
        let (mut sum, mut n) = (0.0, 0.0);
        for y in (y_lo..y_hi).step_by(11) {
            for x in (0..image.width).step_by(17) {
                let yaw = (f64::from(x) + 0.5 + shift_x) / fw * std::f64::consts::TAU
                    - std::f64::consts::PI;
                let pitch = (0.5 - (f64::from(y) + 0.5 + shift_y) / fh) * std::f64::consts::PI;
                let want = indoor_world(
                    CameraPose::new(yaw.to_degrees(), pitch.to_degrees(), 0.0).forward(),
                );
                let at = ((y * image.width + x) * 3) as usize;
                for (c, want) in want.into_iter().enumerate() {
                    sum += f64::from(image.rgb[at + c].abs_diff(want));
                    n += 1.0;
                }
            }
        }
        sum / n
    };
    let best = (-40..=40)
        .step_by(2)
        .flat_map(|x| (-12..=12).step_by(2).map(move |y| (x, y)))
        .map(|(x, y)| error(f64::from(x), f64::from(y)))
        .fold(f64::MAX, f64::min);
    assert!(
        best < 9.0,
        "indoor sphere horizon distorted by polar fallbacks: MAE={best:.2}"
    );
}

#[test]
fn local_seam_warp_smoothly_closes_small_parallax_step_across_horizon_bar() {
    // Two overlapping frames with identical textured walls above/below (so global poses lock
    // rigidly) plus a bright horizontal bar shifted vertically by ~2.6 px in the second frame
    // to simulate near-object parallax crossing the seam.
    let (w, h, hfov) = (480u32, 640u32, 56.0);
    let mut session = StitchSession::new(StitchConfig::default());
    for (yaw, bar_pitch_deg) in [(-15.0, 0.0), (15.0, 0.30)] {
        let pose = CameraPose::new(yaw, 0.0, 0.0);
        let photo = photo_of(&CameraModel::new(w, h, hfov, pose), w, h, |dir| {
            let (_, pitch) = dir_to_yaw_pitch(dir.normalized());
            let p = pitch.to_degrees();
            if (p - bar_pitch_deg).abs() < 0.75 {
                [245, 245, 245]
            } else if (p - bar_pitch_deg).abs() < 2.2 {
                [24, 24, 28]
            } else {
                tiled_world(dir)
            }
        });
        session.add_frame_rgb(w, h, photo, pose, hfov).unwrap();
    }

    let (image, _) = session.stitch_to_rgb(None).expect("stitch bar parallax");
    let iw = image.width as usize;
    let ih = image.height as usize;
    // Measure vertical centroid of the bright horizontal bar in every column across the overlap.
    let x_lo = iw / 4;
    let x_hi = iw * 3 / 4;
    let y_lo = ih * 3 / 8;
    let y_hi = ih * 5 / 8;
    let mut centroids = Vec::with_capacity(x_hi - x_lo);
    for x in x_lo..x_hi {
        let (mut wy, mut wsum) = (0.0f64, 0.0f64);
        for y in y_lo..y_hi {
            let i = (y * iw + x) * 3;
            let luma = 0.299 * f64::from(image.rgb[i])
                + 0.587 * f64::from(image.rgb[i + 1])
                + 0.114 * f64::from(image.rgb[i + 2]);
            if luma > 180.0 {
                let weight = luma - 180.0;
                wy += y as f64 * weight;
                wsum += weight;
            }
        }
        assert!(wsum > 0.0, "bright bar missing at column {x}");
        centroids.push(wy / wsum);
    }
    let max_step = centroids
        .windows(2)
        .map(|w| (w[1] - w[0]).abs())
        .fold(0.0f64, f64::max);
    assert!(
        max_step < 1.3,
        "hard vertical step ({max_step:.2} px) remained on the horizontal bar across the seam"
    );
}
