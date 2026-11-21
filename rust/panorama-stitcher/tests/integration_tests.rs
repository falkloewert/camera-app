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
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};

use image::{ImageFormat, RgbImage};
use panorama_stitcher::ffi::{
    panorama_session_add_frame_file, panorama_session_create, panorama_session_destroy,
    panorama_session_last_error, panorama_session_stitch_to_jpeg, panorama_stitcher_version,
    PanoramaBlendModeC, PanoramaConfigC, PanoramaModeC, PanoramaStatsC, PanoramaStatus,
};
use panorama_stitcher::gpano::{extract_xmp_from_jpeg, inject_xmp_into_jpeg, GpanoMetadata};
use panorama_stitcher::math::{dir_to_yaw_pitch, CameraModel, CameraPose, OutputProjection, Vec3};
use panorama_stitcher::{BlendMode, PanoramaMode, StitchConfig, StitchSession};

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
