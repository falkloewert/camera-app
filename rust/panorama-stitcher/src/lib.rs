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
mod parallel;
mod seam;
pub mod streaming_jpeg;

use std::fmt;
use std::fs::File;
use std::io::Write;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use alignment::{align_and_compensate, AlignmentConfig};
use blend::{middle_view, plan_output_projection, render_strips, RenderReport};
use frame::{build_proxies, probe_descriptors_with_cancel};
use math::{CameraModel, OutputProjection};
use seam::{plan_seams, SeamPlan};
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
    /// One sweep in any direction and at any tilt (#268). The canvas follows the sweep, not the horizon.
    Free,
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
    /// Longest side in pixels for alignment and seam proxies (default `800`).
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
            proxy_max_dim: 800,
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
    Cancelled,
}

impl fmt::Display for StitchError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidConfig(msg) => write!(f, "invalid configuration: {msg}"),
            Self::InsufficientFrames(msg) => write!(f, "insufficient frames: {msg}"),
            Self::Io(err) => write!(f, "I/O error: {err}"),
            Self::Decode(msg) => write!(f, "image decode error: {msg}"),
            Self::Encode(msg) => write!(f, "image encode error: {msg}"),
            Self::Cancelled => write!(f, "stitching cancelled"),
        }
    }
}

impl std::error::Error for StitchError {}

impl From<std::io::Error> for StitchError {
    fn from(value: std::io::Error) -> Self {
        Self::Io(value)
    }
}

/// Thread-safe, clonable cancellation token for aborting long-running full-resolution stitches.
///
/// Obtain a handle via [`StitchSession::cancel_handle`] before starting a stitch on a worker
/// thread, or create a standalone token with [`CancellationToken::new`]. Calling
/// [`CancellationToken::cancel`] from any thread (or from inside a progress callback) causes the
/// active stitch to abort cleanly at the next checkpoint with [`StitchError::Cancelled`] and
/// remove any partially written output JPEG file.
#[derive(Debug, Clone, Default)]
pub struct CancellationToken {
    cancelled: Arc<AtomicBool>,
}

impl CancellationToken {
    pub fn new() -> Self {
        Self {
            cancelled: Arc::new(AtomicBool::new(false)),
        }
    }

    /// Signals cancellation to any stitch observing this token.
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
    }

    /// Resets the cancellation flag so the token (or session) can be reused for a new stitch.
    pub fn reset(&self) {
        self.cancelled.store(false, Ordering::Release);
    }

    /// Returns `true` if cancellation has been requested.
    #[inline]
    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    /// Returns `Err(StitchError::Cancelled)` when cancellation has been requested.
    #[inline]
    pub fn check(&self) -> Result<(), StitchError> {
        if self.is_cancelled() {
            Err(StitchError::Cancelled)
        } else {
            Ok(())
        }
    }
}

/// Lightweight internal view checking up to two cancellation tokens (session-bound + optional
/// caller-supplied external token).
#[derive(Debug, Clone, Copy, Default)]
pub(crate) struct CancelGuard<'a> {
    primary: Option<&'a CancellationToken>,
    secondary: Option<&'a CancellationToken>,
}

impl<'a> CancelGuard<'a> {
    #[inline]
    pub(crate) fn none() -> Self {
        Self {
            primary: None,
            secondary: None,
        }
    }

    #[inline]
    pub(crate) fn single(token: Option<&'a CancellationToken>) -> Self {
        Self {
            primary: token,
            secondary: None,
        }
    }

    #[inline]
    pub(crate) fn pair(
        primary: &'a CancellationToken,
        secondary: Option<&'a CancellationToken>,
    ) -> Self {
        Self {
            primary: Some(primary),
            secondary,
        }
    }

    #[inline]
    pub(crate) fn is_cancelled(self) -> bool {
        self.primary.is_some_and(CancellationToken::is_cancelled)
            || self.secondary.is_some_and(CancellationToken::is_cancelled)
    }

    #[inline]
    pub(crate) fn check(self) -> Result<(), StitchError> {
        if self.is_cancelled() {
            Err(StitchError::Cancelled)
        } else {
            Ok(())
        }
    }
}

/// Stateful stitching session collecting disk or memory frames and streaming out a finished
/// panorama or 360° Photo Sphere.
#[derive(Debug, Clone)]
pub struct StitchSession {
    config: StitchConfig,
    frames: Vec<FrameInput>,
    cancel_token: CancellationToken,
}

impl StitchSession {
    pub fn new(config: StitchConfig) -> Self {
        Self::with_cancel_token(config, CancellationToken::new())
    }

    /// Creates a new stitching session bound to an existing [`CancellationToken`].
    pub fn with_cancel_token(config: StitchConfig, cancel_token: CancellationToken) -> Self {
        Self {
            config,
            frames: Vec::new(),
            cancel_token,
        }
    }

    pub fn config(&self) -> &StitchConfig {
        &self.config
    }

    pub fn frame_count(&self) -> usize {
        self.frames.len()
    }

    /// Returns a thread-safe clone of this session's [`CancellationToken`].
    pub fn cancel_handle(&self) -> CancellationToken {
        self.cancel_token.clone()
    }

    /// Requests cancellation of any in-flight or upcoming stitch on this session.
    pub fn cancel(&self) {
        self.cancel_token.cancel();
    }

    /// Clears a previous cancellation request so this session can run another stitch.
    pub fn reset_cancel(&self) {
        self.cancel_token.reset();
    }

    /// Returns `true` if cancellation has been requested for this session.
    pub fn is_cancelled(&self) -> bool {
        self.cancel_token.is_cancelled()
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
    ///
    /// If cancelled via [`Self::cancel`] or [`Self::cancel_handle`], any partially written output
    /// file is removed before returning [`StitchError::Cancelled`].
    pub fn stitch_to_jpeg_file(
        &self,
        output_path: impl AsRef<Path>,
        progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<StitchStats, StitchError> {
        self.stitch_to_jpeg_file_cancellable(output_path, None, progress)
    }

    /// Like [`Self::stitch_to_jpeg_file`], additionally observing an external
    /// [`CancellationToken`] alongside the session's built-in token.
    pub fn stitch_to_jpeg_file_cancellable(
        &self,
        output_path: impl AsRef<Path>,
        external_cancel: Option<&CancellationToken>,
        mut progress: Option<&mut dyn FnMut(f32)>,
    ) -> Result<StitchStats, StitchError> {
        let output_path = output_path.as_ref();
        let cancel = CancelGuard::pair(&self.cancel_token, external_cancel);
        cancel.check()?;

        let prepared = self.prepare_pipeline(&mut progress, cancel)?;
        cancel.check()?;

        let write_result = {
            let file = File::create(output_path)?;
            self.stitch_prepared_to_jpeg_writer(prepared, file, progress, cancel)
        };
        match write_result {
            Ok((_file, stats)) => Ok(stats),
            Err(err) => {
                if matches!(err, StitchError::Cancelled) {
                    let _ = std::fs::remove_file(output_path);
                }
                Err(err)
            }
        }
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
        let cancel = CancelGuard::pair(&self.cancel_token, None);
        let prepared = self.prepare_pipeline(&mut progress, cancel)?;
        self.stitch_prepared_to_jpeg_writer(prepared, writer, progress, cancel)
    }

    fn stitch_prepared_to_jpeg_writer<W: Write>(
        &self,
        prepared: PreparedPipeline,
        writer: W,
        progress: Option<&mut dyn FnMut(f32)>,
        cancel: CancelGuard<'_>,
    ) -> Result<(W, StitchStats), StitchError> {
        cancel.check()?;
        let mut encoder = StreamingJpegEncoder::new(
            writer,
            prepared.projection.width(),
            prepared.projection.height(),
            self.config.jpeg_quality,
            prepared.gpano.as_ref(),
            &prepared.projection.view_comment(),
        )?;

        let render_report = self.render(&prepared, progress, cancel, |strip_rgb, strip_rows| {
            encoder.write_rows(strip_rgb, strip_rows)
        })?;

        cancel.check()?;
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
        let cancel = CancelGuard::pair(&self.cancel_token, None);
        let prepared = self.prepare_pipeline(&mut progress, cancel)?;
        let width = prepared.projection.width();
        let height = prepared.projection.height();
        let mut rgb = Vec::with_capacity((width as usize) * (height as usize) * 3);

        let render_report = self.render(&prepared, progress, cancel, |strip_rgb, _| {
            rgb.extend_from_slice(strip_rgb);
            Ok(())
        })?;

        cancel.check()?;
        let stats = prepared.into_stats(render_report);
        Ok((StitchedRgbImage { width, height, rgb }, stats))
    }

    fn prepare_pipeline(
        &self,
        progress: &mut Option<&mut dyn FnMut(f32)>,
        cancel: CancelGuard<'_>,
    ) -> Result<PreparedPipeline, StitchError> {
        cancel.check()?;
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

        let descriptors = probe_descriptors_with_cancel(&self.frames, cancel)?;
        if let Some(cb) = progress.as_mut() {
            cb(0.05);
        }
        cancel.check()?;

        let budget = self.config.memory_budget_bytes;
        let (proxies, proxy_peak_bytes) = build_proxies(
            &self.frames,
            &descriptors,
            self.config.proxy_max_dim,
            budget,
            cancel,
        )?;
        if let Some(cb) = progress.as_mut() {
            cb(0.25);
        }
        let aligned = align_and_compensate(
            &descriptors,
            &proxies,
            self.config.mode,
            &AlignmentConfig {
                enable_alignment: self.config.enable_alignment,
                enable_gain_compensation: self.config.enable_gain_compensation,
                enable_360_loop_closure: self.config.enable_360_loop_closure,
                ..AlignmentConfig::default()
            },
            cancel,
        )?;
        let mut descriptors = descriptors;
        for (d, &hfov) in descriptors.iter_mut().zip(&aligned.hfovs_deg) {
            d.hfov_deg = hfov;
        }
        if let Some(cb) = progress.as_mut() {
            cb(0.35);
        }
        cancel.check()?;

        let mut poses = aligned.poses;
        if self.config.mode == PanoramaMode::Free {
            let back = middle_view(&descriptors, &poses)?.transpose();
            for pose in &mut poses {
                *pose = CameraPose::from_matrix(back.mul_mat(pose.camera_to_world()));
            }
        }
        let projection = plan_output_projection(&descriptors, &poses, &self.config)?;
        // Only now, the canvas still needs the sensor's view of up and down.
        for (d, &pose) in descriptors.iter_mut().zip(&poses) {
            d.pose = pose;
        }
        let cams: Vec<CameraModel> = descriptors
            .iter()
            .map(|d| CameraModel::new(d.width, d.height, d.hfov_deg, d.pose))
            .collect();
        let seams = plan_seams(
            &projection,
            &descriptors,
            &cams,
            &aligned.gains,
            &proxies,
            self.config.blend_mode,
            cancel,
        )?;
        if let Some(cb) = progress.as_mut() {
            cb(0.45);
        }
        let gpano = build_gpano_for_projection(&projection, &self.config, self.frames.len() as u32);

        Ok(PreparedPipeline {
            descriptors,
            cams,
            gains: aligned.gains,
            projection,
            seams,
            gpano,
            pairs_matched: aligned.pairs_matched,
            loop_closure_applied: aligned.loop_closure_applied,
            max_pose_correction_deg: aligned.max_correction_deg,
            proxy_peak_bytes,
        })
    }

    fn render(
        &self,
        prepared: &PreparedPipeline,
        mut progress: Option<&mut dyn FnMut(f32)>,
        cancel: CancelGuard<'_>,
        on_strip: impl FnMut(&[u8], u32) -> Result<(), StitchError>,
    ) -> Result<RenderReport, StitchError> {
        render_strips(
            &self.frames,
            &prepared.descriptors,
            &prepared.cams,
            &prepared.gains,
            &prepared.projection,
            &prepared.seams,
            self.config.memory_budget_bytes,
            |done| {
                if let Some(cb) = progress.as_mut() {
                    cb(0.45 + 0.55 * done);
                }
            },
            cancel,
            on_strip,
        )
    }
}

struct PreparedPipeline {
    descriptors: Vec<frame::FrameDescriptor>,
    cams: Vec<CameraModel>,
    gains: Vec<f32>,
    projection: OutputProjection,
    seams: SeamPlan,
    gpano: Option<GpanoMetadata>,
    pairs_matched: usize,
    loop_closure_applied: bool,
    max_pose_correction_deg: f64,
    proxy_peak_bytes: u64,
}

impl PreparedPipeline {
    fn into_stats(self, render_report: RenderReport) -> StitchStats {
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
        PanoramaMode::PhotoSphere360 => true,
        // Immich refuses to edit tagged images, so only a full turn gets the tag (#345).
        PanoramaMode::Horizontal => matches!(
            *projection,
            OutputProjection::Equirectangular { width, full_pano_width, .. }
                if width == full_pano_width
        ),
        // Its canvas is turned away from the horizon, GPano has no words for that.
        PanoramaMode::Free => false,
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
            yaw_min,
            px_per_rad,
            ..
        } => {
            // GPano wants the heading of the full panorama's center column. The caller gives the
            // heading of yaw 0, which a partial sweep usually does not have in its middle.
            let center_yaw =
                yaw_min + (f64::from(full_pano_width) / 2.0 - f64::from(cropped_left)) / px_per_rad;
            let heading = config.pose_heading_deg + center_yaw.to_degrees() as f32;
            if width == full_pano_width
                && height == full_pano_height
                && cropped_left == 0
                && cropped_top == 0
            {
                Some(GpanoMetadata::full_equirectangular(
                    full_pano_width,
                    full_pano_height,
                    heading,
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
                    heading,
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
