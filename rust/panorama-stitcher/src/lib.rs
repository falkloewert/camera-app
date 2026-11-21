//! `panorama-stitcher` — Memory-bounded, disk-streaming full-resolution panorama & 360° Photo
//! Sphere stitching engine written in pure safe Rust (Apache-2.0).
//!
//! Designed as the shared native core for Android `:feature-panorama360`:
//! - **Full-resolution panoramas (PM-17):** Proxy-based alignment + strip-by-strip full-res
//!   rendering through a bounded LRU disk cache + streaming 16-row MCU JPEG encoder.
//! - **Vertical panoramas (PM-18):** Transverse spherical projection guaranteeing portrait aspect
//!   and zero polar stretching up to 180°.
//! - **360° Photo Spheres (Feature 1):** Multi-row 2:1 equirectangular stitching with 360° loop
//!   closure, exposure compensation, and Immich-compatible GPano XMP APP1 output.

pub mod alignment;
pub mod blend;
pub mod ffi;
pub mod frame;
pub mod gpano;
pub mod math;
pub mod streaming_jpeg;

use std::fmt;
use std::fs::File;
use std::io::Write;
use std::path::Path;

use alignment::{align_and_compensate, AlignmentConfig};
use blend::{plan_output_projection, render_streaming_strips};
use frame::{build_proxies_streaming, probe_descriptors};
use math::OutputProjection;
use streaming_jpeg::StreamingJpegEncoder;

pub use frame::{FrameInput, FrameSource};
pub use gpano::GpanoMetadata;
pub use math::CameraPose;

/// Supported stitching modes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PanoramaMode {
    /// Horizontal panorama (partial wide sweep or full 360° loop with wrap-around closure).
    Horizontal,
    /// Vertical panorama up to 180° using transverse spherical projection (portrait, undistorted).
    Vertical,
    /// Multi-row 360° × 180° Photo Sphere rendered to a 2:1 equirectangular canvas.
    PhotoSphere360,
}

/// Seam blending algorithm used during full-resolution strip rendering.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BlendMode {
    /// Smooth distance-from-border feather blending (fastest, lowest strip working memory).
    Feather,
    /// Two-band multi-band blending (wide low-frequency transition + sharp high-frequency seam).
    MultiBand,
}

/// Configuration for a [`StitchSession`].
#[derive(Debug, Clone)]
pub struct StitchConfig {
    pub mode: PanoramaMode,
    pub blend_mode: BlendMode,
    /// Soft RAM budget in bytes for strip accumulators and decoded full-res source frame cache.
    /// Defaults to 64 MiB.
    pub memory_budget_bytes: u64,
    /// JPEG encoding quality (`1..=100`, default `92`).
    pub jpeg_quality: u8,
    /// Resolution scale relative to native camera focal length (`1.0` = full native resolution).
    pub output_scale: f32,
    /// Optional upper bound on output width (or height for vertical) in pixels (`None` = uncapped).
    pub max_output_width: Option<u32>,
    /// Longest side in pixels for alignment proxies (default `256`).
    pub proxy_max_dim: u32,
    /// Enable proxy-based pairwise angular refinement + global pose-graph optimization.
    pub enable_alignment: bool,
    /// Enable global exposure / gain compensation across overlapping frames.
    pub enable_gain_compensation: bool,
    /// Enable 360° wrap-around loop-closure matching & drift distribution.
    pub enable_360_loop_closure: bool,
    /// Override whether to emit a GPano XMP APP1 header.
    /// `None` (default): writes GPano XMP for `PhotoSphere360` and `Horizontal`, omits for
    /// `Vertical` so galleries display transverse vertical panoramas upright and undistorted.
    pub write_gpano_xmp: Option<bool>,
    /// Compass heading (`GPano:PoseHeadingDegrees`) of the panorama center.
    pub pose_heading_deg: f32,
}

impl Default for StitchConfig {
    fn default() -> Self {
        Self {
            mode: PanoramaMode::Horizontal,
            blend_mode: BlendMode::MultiBand,
            memory_budget_bytes: 64 * 1024 * 1024,
            jpeg_quality: 92,
            output_scale: 1.0,
            max_output_width: None,
            proxy_max_dim: 256,
            enable_alignment: true,
            enable_gain_compensation: true,
            enable_360_loop_closure: true,
            write_gpano_xmp: None,
            pose_heading_deg: 0.0,
        }
    }
}

/// Diagnostic and quality telemetry returned after a completed stitch.
#[derive(Debug, Clone)]
pub struct StitchStats {
    pub output_width: u32,
    pub output_height: u32,
    pub input_frame_count: usize,
    pub strips_rendered: u32,
    pub peak_cached_frames: usize,
    pub peak_estimated_ram_bytes: u64,
    pub disk_loads: usize,
    pub cache_hits: usize,
    pub cache_evictions: usize,
    pub alignment_pairs_matched: usize,
    pub loop_closure_applied: bool,
    pub max_pose_correction_deg: f64,
    pub gpano_metadata: Option<GpanoMetadata>,
}

/// In-memory RGB24 result returned by [`StitchSession::stitch_to_rgb`].
#[derive(Debug, Clone)]
pub struct StitchedRgbImage {
    pub width: u32,
    pub height: u32,
    pub rgb: Vec<u8>,
}

/// Error variants produced by the stitching engine.
#[derive(Debug)]
pub enum StitchError {
    InvalidConfig(String),
    InsufficientFrames(String),
    Io(std::io::Error),
    Decode(String),
    Encode(String),
}

impl fmt::Display for StitchError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidConfig(msg) => write!(f, "invalid configuration: {msg}"),
            Self::InsufficientFrames(msg) => write!(f, "insufficient frames: {msg}"),
            Self::Io(err) => write!(f, "I/O error: {err}"),
            Self::Decode(msg) => write!(f, "image decode error: {msg}"),
            Self::Encode(msg) => write!(f, "image encode error: {msg}"),
        }
    }
}

impl std::error::Error for StitchError {}

impl From<std::io::Error> for StitchError {
    fn from(value: std::io::Error) -> Self {
        Self::Io(value)
    }
}

/// Stateful stitching session collecting disk or memory frames and streaming out a finished
/// panorama or 360° Photo Sphere.
#[derive(Debug, Clone)]
pub struct StitchSession {
    config: StitchConfig,
    frames: Vec<FrameInput>,
}

impl StitchSession {
    pub fn new(config: StitchConfig) -> Self {
        Self {
            config,
            frames: Vec::new(),
        }
    }

    pub fn config(&self) -> &StitchConfig {
        &self.config
    }

    pub fn frame_count(&self) -> usize {
        self.frames.len()
    }

    /// Registers a full-resolution image file on disk for streaming stitching.
    pub fn add_frame_file(
        &mut self,
        path: impl Into<std::path::PathBuf>,
        pose: CameraPose,
        hfov_deg: f64,
    ) -> &mut Self {
        self.frames
            .push(FrameInput::from_file(path, pose, hfov_deg));
        self
    }

    /// Registers an in-memory RGB24 frame.
    pub fn add_frame_rgb(
        &mut self,
        width: u32,
        height: u32,
        rgb: Vec<u8>,
        pose: CameraPose,
        hfov_deg: f64,
    ) -> Result<&mut Self, StitchError> {
        self.frames
            .push(FrameInput::from_rgb(width, height, rgb, pose, hfov_deg)?);
        Ok(self)
    }

    /// Stitches all registered frames and streams the full-resolution JPEG (including GPano XMP
    /// APP1 when enabled) directly to `output_path` without buffering the full uncompressed output.
    pub fn stitch_to_jpeg_file(
        &self,
        output_path: impl AsRef<Path>,
        progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<StitchStats, StitchError> {
        let file = File::create(output_path)?;
        let (_file, stats) = self.stitch_to_jpeg_writer(file, progress)?;
        Ok(stats)
    }

    /// Stitches all registered frames into an in-memory JPEG byte vector with GPano XMP APP1.
    pub fn stitch_to_jpeg_bytes(
        &self,
        progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<(Vec<u8>, StitchStats), StitchError> {
        self.stitch_to_jpeg_writer(Vec::new(), progress)
    }

    /// Stitches all registered frames into a streaming JPEG writer.
    pub fn stitch_to_jpeg_writer<W: Write>(
        &self,
        writer: W,
        mut progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<(W, StitchStats), StitchError> {
        let prepared = self.prepare_pipeline(&mut progress)?;
        let mut encoder = StreamingJpegEncoder::new(
            writer,
            prepared.projection.width(),
            prepared.projection.height(),
            self.config.jpeg_quality,
            prepared.gpano.as_ref(),
        )?;

        let render_report = render_streaming_strips(
            &self.frames,
            &prepared.descriptors,
            &prepared.poses,
            &prepared.gains,
            &prepared.projection,
            &self.config,
            progress,
            |strip_rgb, strip_rows| encoder.write_rows(strip_rgb, strip_rows),
        )?;

        let inner_writer = encoder.finish()?;
        let stats = prepared.into_stats(render_report);
        Ok((inner_writer, stats))
    }

    /// Stitches all registered frames into a raw RGB24 image buffer (intended for previews or
    /// quantitative pixel-accuracy unit tests).
    pub fn stitch_to_rgb(
        &self,
        mut progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<(StitchedRgbImage, StitchStats), StitchError> {
        let prepared = self.prepare_pipeline(&mut progress)?;
        let width = prepared.projection.width();
        let height = prepared.projection.height();
        let mut rgb = Vec::with_capacity((width as usize) * (height as usize) * 3);

        let render_report = render_streaming_strips(
            &self.frames,
            &prepared.descriptors,
            &prepared.poses,
            &prepared.gains,
            &prepared.projection,
            &self.config,
            progress,
            |strip_rgb, _strip_rows| {
                rgb.extend_from_slice(strip_rgb);
                Ok(())
            },
        )?;

        let stats = prepared.into_stats(render_report);
        Ok((StitchedRgbImage { width, height, rgb }, stats))
    }

    fn prepare_pipeline(
        &self,
        progress: &mut Option<&mut dyn FnMut(f32)>,
    ) -> Result<PreparedPipeline, StitchError> {
        if self.frames.is_empty() {
            return Err(StitchError::InsufficientFrames(
                "No input frames were added to the stitch session".to_string(),
            ));
        }
        if self.config.memory_budget_bytes < 512 * 1024 {
            return Err(StitchError::InvalidConfig(
                "memory_budget_bytes must be at least 512 KiB".to_string(),
            ));
        }

        let descriptors = probe_descriptors(&self.frames)?;
        if let Some(cb) = progress.as_mut() {
            cb(0.05);
        }

        let (
            poses,
            gains,
            pairs_matched,
            loop_closure_applied,
            max_pose_correction_deg,
            proxy_peak_bytes,
        ) = if self.frames.len() >= 2
            && (self.config.enable_alignment || self.config.enable_gain_compensation)
        {
            let (proxies, peak_bytes) =
                build_proxies_streaming(&self.frames, self.config.proxy_max_dim)?;
            let align_cfg = AlignmentConfig {
                enable_alignment: self.config.enable_alignment,
                enable_gain_compensation: self.config.enable_gain_compensation,
                enable_360_loop_closure: self.config.enable_360_loop_closure,
                ..AlignmentConfig::default()
            };
            let res = align_and_compensate(&descriptors, &proxies, self.config.mode, &align_cfg);
            (
                res.poses,
                res.gains,
                res.pairs_matched,
                res.loop_closure_applied,
                res.max_correction_deg,
                peak_bytes,
            )
        } else {
            let poses = descriptors.iter().map(|d| d.pose).collect();
            let gains = vec![1.0f32; descriptors.len()];
            (poses, gains, 0, false, 0.0, 0)
        };

        if let Some(cb) = progress.as_mut() {
            cb(0.20);
        }

        let projection = plan_output_projection(&descriptors, &poses, &self.config)?;
        let gpano = build_gpano_for_projection(&projection, &self.config, self.frames.len() as u32);

        Ok(PreparedPipeline {
            descriptors,
            poses,
            gains,
            projection,
            gpano,
            pairs_matched,
            loop_closure_applied,
            max_pose_correction_deg,
            proxy_peak_bytes,
        })
    }
}

struct PreparedPipeline {
    descriptors: Vec<frame::FrameDescriptor>,
    poses: Vec<CameraPose>,
    gains: Vec<f32>,
    projection: OutputProjection,
    gpano: Option<GpanoMetadata>,
    pairs_matched: usize,
    loop_closure_applied: bool,
    max_pose_correction_deg: f64,
    proxy_peak_bytes: u64,
}

impl PreparedPipeline {
    fn into_stats(self, render_report: blend::RenderReport) -> StitchStats {
        let render_peak = render_report
            .strip_working_bytes
            .saturating_add(render_report.cache_stats.peak_cached_bytes);
        StitchStats {
            output_width: self.projection.width(),
            output_height: self.projection.height(),
            input_frame_count: self.descriptors.len(),
            strips_rendered: render_report.strips_rendered,
            peak_cached_frames: render_report.cache_stats.peak_cached_frames,
            peak_estimated_ram_bytes: render_peak.max(self.proxy_peak_bytes),
            disk_loads: render_report.cache_stats.disk_loads,
            cache_hits: render_report.cache_stats.cache_hits,
            cache_evictions: render_report.cache_stats.evictions,
            alignment_pairs_matched: self.pairs_matched,
            loop_closure_applied: self.loop_closure_applied,
            max_pose_correction_deg: self.max_pose_correction_deg,
            gpano_metadata: self.gpano,
        }
    }
}

fn build_gpano_for_projection(
    projection: &OutputProjection,
    config: &StitchConfig,
    frame_count: u32,
) -> Option<GpanoMetadata> {
    let should_write = config.write_gpano_xmp.unwrap_or(match config.mode {
        PanoramaMode::PhotoSphere360 | PanoramaMode::Horizontal => true,
        // Vertical panoramas use transverse spherical projection and must display as upright
        // portrait images without being stretched onto a horizontal equirectangular sphere (PM-18).
        PanoramaMode::Vertical => false,
    });
    if !should_write {
        return None;
    }

    match *projection {
        OutputProjection::Equirectangular {
            width,
            height,
            full_pano_width,
            full_pano_height,
            cropped_left,
            cropped_top,
            ..
        } => {
            if width == full_pano_width
                && height == full_pano_height
                && cropped_left == 0
                && cropped_top == 0
            {
                Some(GpanoMetadata::full_equirectangular(
                    full_pano_width,
                    full_pano_height,
                    config.pose_heading_deg,
                    Some(frame_count),
                ))
            } else {
                Some(GpanoMetadata::cropped_equirectangular(
                    full_pano_width,
                    full_pano_height,
                    width,
                    height,
                    cropped_left,
                    cropped_top,
                    config.pose_heading_deg,
                    Some(frame_count),
                ))
            }
        }
        OutputProjection::TransverseVertical { width, height, .. } => {
            // Only reached when caller explicitly forces `write_gpano_xmp: Some(true)`.
            Some(GpanoMetadata::cropped_equirectangular(
                width.max(height * 2),
                height,
                width,
                height,
                0,
                0,
                config.pose_heading_deg,
                Some(frame_count),
            ))
        }
    }
}
