//! Frame descriptors, proxy downsampling, and a memory-budgeted cache of the visible cut-outs.
//!
//! Full-resolution images stay on disk and are loaded on demand during strip rendering.
//! Alignment operates exclusively on compact downsampled proxies (PM-17).

use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use image::metadata::Orientation;
use image::{DynamicImage, ImageDecoder, ImageReader, RgbImage};

use crate::math::CameraPose;
use crate::parallel::{map_parallel_on, threads};
use crate::{CancelGuard, CancellationToken, StitchError};

/// Backing storage for an input frame.
#[derive(Debug, Clone)]
pub enum FrameSource {
    /// Image stored on disk (JPEG/PNG). Probed lazily and streamed through the bounded cache.
    File(PathBuf),
    /// Pre-decoded RGB24 pixels in memory (handy for unit tests or in-memory pipelines).
    Memory {
        width: u32,
        height: u32,
        rgb: Arc<Vec<u8>>,
    },
}

/// A single input photograph with its sensor orientation and horizontal field of view.
#[derive(Debug, Clone)]
pub struct FrameInput {
    pub source: FrameSource,
    pub pose: CameraPose,
    /// Horizontal field of view in degrees (e.g. ~65° for 1x main lens, ~105° for 0.5x ultrawide).
    pub hfov_deg: f64,
}

impl FrameInput {
    pub fn from_file(path: impl Into<PathBuf>, pose: CameraPose, hfov_deg: f64) -> Self {
        Self {
            source: FrameSource::File(path.into()),
            pose,
            hfov_deg,
        }
    }

    pub fn from_rgb(
        width: u32,
        height: u32,
        rgb: Vec<u8>,
        pose: CameraPose,
        hfov_deg: f64,
    ) -> Result<Self, StitchError> {
        let expected = (width as usize)
            .checked_mul(height as usize)
            .and_then(|p| p.checked_mul(3))
            .ok_or_else(|| StitchError::InvalidConfig("Frame dimensions overflow".to_string()))?;
        if width == 0 || height == 0 || rgb.len() != expected {
            return Err(StitchError::InvalidConfig(format!(
                "RGB buffer length {} does not match {}x{}x3",
                rgb.len(),
                width,
                height
            )));
        }
        Ok(Self {
            source: FrameSource::Memory {
                width,
                height,
                rgb: Arc::new(rgb),
            },
            pose,
            hfov_deg,
        })
    }
}

/// Lightweight metadata for a frame probed from disk header without decoding pixels.
#[derive(Debug, Clone)]
pub struct FrameDescriptor {
    pub index: usize,
    pub width: u32,
    pub height: u32,
    pub pose: CameraPose,
    pub hfov_deg: f64,
}

impl FrameDescriptor {
    /// Estimated uncompressed RGB24 memory size of this frame in bytes.
    #[inline]
    pub fn decoded_bytes(&self) -> u64 {
        u64::from(self.width) * u64::from(self.height) * 3
    }
}

/// Compact downsampled copy used for fast, low-RAM alignment and gain estimation.
#[derive(Debug, Clone)]
pub struct ProxyFrame {
    pub width: u32,
    pub height: u32,
    /// Grayscale luma values in `[0.0, 255.0]`.
    pub luma: Vec<f32>,
    /// RGB24 of the same size, for seams and color blending. Empty in luma-only copies.
    pub rgb: Vec<u8>,
}

impl ProxyFrame {
    pub fn memory_bytes(&self) -> u64 {
        (self.luma.len() * std::mem::size_of::<f32>() + self.rgb.len()) as u64
    }
}

/// Decoded full-resolution RGB24 frame.
#[derive(Debug, Clone)]
pub struct DecodedFrame {
    pub width: u32,
    pub height: u32,
    pub rgb: Arc<Vec<u8>>,
}

impl DecodedFrame {
    #[inline]
    pub fn bytes(&self) -> u64 {
        self.rgb.len() as u64
    }
}

#[inline]
fn oriented_dimensions((width, height): (u32, u32), orientation: Orientation) -> (u32, u32) {
    match orientation {
        Orientation::Rotate90
        | Orientation::Rotate270
        | Orientation::Rotate90FlipH
        | Orientation::Rotate270FlipH => (height, width),
        Orientation::NoTransforms
        | Orientation::Rotate180
        | Orientation::FlipHorizontal
        | Orientation::FlipVertical => (width, height),
    }
}

/// Probes post-EXIF-orientation `(width, height)` from image headers without decoding full pixels.
fn probe_file_dimensions_oriented(path: &Path) -> Result<(u32, u32), StitchError> {
    let mut decoder = ImageReader::open(path)
        .map_err(|e| StitchError::Decode(format!("Failed to open {}: {e}", path.display())))?
        .with_guessed_format()
        .map_err(|e| {
            StitchError::Decode(format!(
                "Failed to detect format of {}: {e}",
                path.display()
            ))
        })?
        .into_decoder()
        .map_err(|e| {
            StitchError::Decode(format!(
                "Failed to probe dimensions of {}: {e}",
                path.display()
            ))
        })?;
    let raw_dims = decoder.dimensions();
    let orientation = decoder.orientation().unwrap_or(Orientation::NoTransforms);
    Ok(oriented_dimensions(raw_dims, orientation))
}

/// Probes frame dimensions from headers (applying EXIF orientation to reported dimensions)
/// without decoding full pixel buffers.
pub fn probe_descriptors(inputs: &[FrameInput]) -> Result<Vec<FrameDescriptor>, StitchError> {
    probe_descriptors_with_cancel(inputs, CancelGuard::none())
}

/// Cancellable variant of [`probe_descriptors`].
pub fn probe_descriptors_cancellable(
    inputs: &[FrameInput],
    cancel: Option<&CancellationToken>,
) -> Result<Vec<FrameDescriptor>, StitchError> {
    probe_descriptors_with_cancel(inputs, CancelGuard::single(cancel))
}

pub(crate) fn probe_descriptors_with_cancel(
    inputs: &[FrameInput],
    cancel: CancelGuard<'_>,
) -> Result<Vec<FrameDescriptor>, StitchError> {
    let mut out = Vec::with_capacity(inputs.len());
    for (index, input) in inputs.iter().enumerate() {
        cancel.check()?;
        if !(5.0..=165.0).contains(&input.hfov_deg) || !input.hfov_deg.is_finite() {
            return Err(StitchError::InvalidConfig(format!(
                "Frame {index} has invalid hfov_deg: {}",
                input.hfov_deg
            )));
        }
        let (width, height) = match &input.source {
            FrameSource::File(path) => probe_file_dimensions_oriented(path)?,
            FrameSource::Memory { width, height, .. } => (*width, *height),
        };
        if width == 0 || height == 0 {
            return Err(StitchError::Decode(format!(
                "Frame {index} has zero dimension {width}x{height}"
            )));
        }
        out.push(FrameDescriptor {
            index,
            width,
            height,
            pose: input.pose,
            hfov_deg: input.hfov_deg,
        });
    }
    Ok(out)
}

/// Decodes every frame once for its proxy. As many at a time as the budget has room for, only the
/// proxies stay in memory.
pub(crate) fn build_proxies(
    inputs: &[FrameInput],
    descriptors: &[FrameDescriptor],
    max_dim: u32,
    budget_bytes: u64,
    cancel: CancelGuard<'_>,
) -> Result<(Vec<ProxyFrame>, u64), StitchError> {
    let max_dim = max_dim.max(32);
    let largest = largest_frame_bytes(descriptors);
    let workers = decoders(budget_bytes, largest);
    let proxies = map_parallel_on(workers, inputs.len(), |i| {
        cancel.check()?;
        Ok(downsample_to_proxy(&decode_frame(&inputs[i])?, max_dim))
    })?;
    let proxy_bytes: u64 = proxies.iter().map(ProxyFrame::memory_bytes).sum();
    Ok((proxies, proxy_bytes + largest * workers as u64))
}

fn largest_frame_bytes(descriptors: &[FrameDescriptor]) -> u64 {
    descriptors
        .iter()
        .map(FrameDescriptor::decoded_bytes)
        .max()
        .unwrap_or(1)
}

/// Decoding needs about twice the finished pixels for a moment.
fn decoders(budget_bytes: u64, frame_bytes: u64) -> usize {
    ((budget_bytes / (2 * frame_bytes.max(1))) as usize).clamp(1, threads())
}

/// Decodes a single full-resolution frame from disk (applying EXIF orientation 1..=8 so output
/// dimensions and pixels are upright) or shares the Arc for memory frames.
pub fn decode_frame(input: &FrameInput) -> Result<DecodedFrame, StitchError> {
    match &input.source {
        FrameSource::File(path) => {
            let mut decoder = ImageReader::open(path)
                .map_err(|e| {
                    StitchError::Decode(format!("Failed to open {}: {e}", path.display()))
                })?
                .with_guessed_format()
                .map_err(|e| {
                    StitchError::Decode(format!(
                        "Failed to detect format of {}: {e}",
                        path.display()
                    ))
                })?
                .into_decoder()
                .map_err(|e| {
                    StitchError::Decode(format!("Failed to decode {}: {e}", path.display()))
                })?;
            let orientation = decoder.orientation().unwrap_or(Orientation::NoTransforms);
            let mut img = DynamicImage::from_decoder(decoder).map_err(|e| {
                StitchError::Decode(format!("Failed to decode {}: {e}", path.display()))
            })?;
            img.apply_orientation(orientation);
            let rgb: RgbImage = img.into_rgb8();
            let (width, height) = rgb.dimensions();
            Ok(DecodedFrame {
                width,
                height,
                rgb: Arc::new(rgb.into_raw()),
            })
        }
        FrameSource::Memory { width, height, rgb } => Ok(DecodedFrame {
            width: *width,
            height: *height,
            rgb: Arc::clone(rgb),
        }),
    }
}

/// Area-averaging downsample, alias-free for correlation.
fn downsample_to_proxy(frame: &DecodedFrame, max_dim: u32) -> ProxyFrame {
    let (dst_w, dst_h) = fit(frame.width, frame.height, max_dim);
    let rgb = area_average::<3, _>(
        &frame.rgb,
        (frame.width as usize, frame.height as usize),
        (dst_w as usize, dst_h as usize),
        |v| f32::from(*v),
    );
    let luma = rgb
        .chunks_exact(3)
        .map(|p| 0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2])
        .collect();
    ProxyFrame {
        width: dst_w,
        height: dst_h,
        luma,
        rgb: rgb.into_iter().map(|v| v.round() as u8).collect(),
    }
}

/// Smaller copy without color.
pub(crate) fn downsample_luma(proxy: &ProxyFrame, max_dim: u32) -> ProxyFrame {
    let (width, height) = fit(proxy.width, proxy.height, max_dim);
    ProxyFrame {
        width,
        height,
        luma: area_average::<1, _>(
            &proxy.luma,
            (proxy.width as usize, proxy.height as usize),
            (width as usize, height as usize),
            |v| *v,
        ),
        rgb: Vec::new(),
    }
}

/// Color of the proxy with about `width` columns.
pub(crate) fn downsample_rgb(proxy: &ProxyFrame, width: u32) -> (u32, u32, Vec<u8>) {
    let w = width.clamp(1, proxy.width);
    let h = (proxy.height * w / proxy.width).max(1);
    let rgb = area_average::<3, _>(
        &proxy.rgb,
        (proxy.width as usize, proxy.height as usize),
        (w as usize, h as usize),
        |v| f32::from(*v),
    );
    (w, h, rgb.into_iter().map(|v| v.round() as u8).collect())
}

fn fit(w: u32, h: u32, max_dim: u32) -> (u32, u32) {
    let longest = w.max(h);
    if longest <= max_dim {
        return (w, h);
    }
    let scale = f64::from(max_dim) / f64::from(longest);
    let side = |v: u32| ((f64::from(v) * scale).round() as u32).max(16);
    (side(w), side(h))
}

fn area_average<const N: usize, T>(
    src: &[T],
    (sw, sh): (usize, usize),
    (dw, dh): (usize, usize),
    value: impl Fn(&T) -> f32,
) -> Vec<f32> {
    let mut out = Vec::with_capacity(dw * dh * N);
    for dy in 0..dh {
        let y0 = dy * sh / dh;
        let y1 = ((dy + 1) * sh / dh).max(y0 + 1).min(sh);
        for dx in 0..dw {
            let x0 = dx * sw / dw;
            let x1 = ((dx + 1) * sw / dw).max(x0 + 1).min(sw);
            let mut sum = [0.0f32; N];
            for sy in y0..y1 {
                for px in src[(sy * sw + x0) * N..(sy * sw + x1) * N].chunks_exact(N) {
                    for (s, v) in sum.iter_mut().zip(px) {
                        *s += value(v);
                    }
                }
            }
            let count = ((y1 - y0) * (x1 - x0)) as f32;
            out.extend(sum.map(|s| s / count));
        }
    }
    out
}

/// Cache telemetry for tests and diagnostics.
#[derive(Debug, Clone, Copy, Default)]
pub struct FrameCacheStats {
    pub peak_cached_frames: usize,
    pub peak_cached_bytes: u64,
    pub disk_loads: usize,
    pub cache_hits: usize,
    pub evictions: usize,
}

/// The part of a frame that the seams leave visible.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct SourceRect {
    pub x0: u32,
    pub y0: u32,
    pub width: u32,
    pub height: u32,
}

/// Decoded cut-out, position in the full frame included.
pub(crate) struct Cutout {
    pub rect: SourceRect,
    pub rgb: Vec<u8>,
}

/// Decoded cut-outs for one strip after the other, kept within the memory budget. A frame leaves for
/// good after its last strip.
pub(crate) struct CutoutCache<'a> {
    inputs: &'a [FrameInput],
    rects: &'a [SourceRect],
    decoders: usize,
    budget_bytes: u64,
    entries: VecDeque<(usize, Arc<Cutout>)>,
    pub stats: FrameCacheStats,
}

impl<'a> CutoutCache<'a> {
    pub fn new(
        inputs: &'a [FrameInput],
        descriptors: &[FrameDescriptor],
        rects: &'a [SourceRect],
        budget_bytes: u64,
    ) -> Self {
        Self {
            inputs,
            rects,
            decoders: decoders(budget_bytes, largest_frame_bytes(descriptors)),
            budget_bytes,
            entries: VecDeque::new(),
            stats: FrameCacheStats::default(),
        }
    }

    fn cached_bytes(&self) -> u64 {
        self.entries.iter().map(|(_, c)| c.rgb.len() as u64).sum()
    }

    /// How many of `wanted` fit at once, at least one.
    pub fn batch(&self, wanted: &[usize]) -> usize {
        let mut bytes = 0;
        wanted
            .iter()
            .take_while(|&&i| {
                bytes += u64::from(self.rects[i].width) * u64::from(self.rects[i].height) * 3;
                bytes <= self.budget_bytes
            })
            .count()
            .max(1)
    }

    pub fn drop_finished(&mut self, finished: impl Fn(usize) -> bool) {
        self.entries.retain(|(i, _)| !finished(*i));
    }

    /// All of `wanted` in order, decoded in parallel where missing.
    pub fn load(
        &mut self,
        wanted: &[usize],
        cancel: CancelGuard<'_>,
    ) -> Result<Vec<Arc<Cutout>>, StitchError> {
        let missing: Vec<usize> = wanted
            .iter()
            .copied()
            .filter(|i| self.entries.iter().all(|(k, _)| k != i))
            .collect();
        self.stats.cache_hits += wanted.len() - missing.len();
        self.stats.disk_loads += missing.len();
        let incoming: u64 = missing
            .iter()
            .map(|&i| u64::from(self.rects[i].width) * u64::from(self.rects[i].height) * 3)
            .sum();
        // Make room first, so the peak stays within the budget.
        while self.cached_bytes() + incoming > self.budget_bytes {
            let Some(old) = self.entries.iter().position(|(k, _)| !wanted.contains(k)) else {
                break;
            };
            self.entries.remove(old);
            self.stats.evictions += 1;
        }
        let loaded = map_parallel_on(self.decoders, missing.len(), |k| {
            cancel.check()?;
            let i = missing[k];
            Ok((
                i,
                Arc::new(cut(&decode_frame(&self.inputs[i])?, self.rects[i])),
            ))
        })?;
        self.entries.extend(loaded);
        self.stats.peak_cached_frames = self.stats.peak_cached_frames.max(self.entries.len());
        self.stats.peak_cached_bytes = self.stats.peak_cached_bytes.max(self.cached_bytes());
        Ok(wanted
            .iter()
            .filter_map(|i| self.entries.iter().find(|(k, _)| k == i))
            .map(|(_, c)| Arc::clone(c))
            .collect())
    }
}

fn cut(frame: &DecodedFrame, rect: SourceRect) -> Cutout {
    let row = rect.width as usize * 3;
    let mut rgb = Vec::with_capacity(row * rect.height as usize);
    for y in rect.y0..rect.y0 + rect.height {
        let start = (y as usize * frame.width as usize + rect.x0 as usize) * 3;
        rgb.extend_from_slice(&frame.rgb[start..start + row]);
    }
    Cutout { rect, rgb }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::codecs::jpeg::JpegEncoder;
    use std::fs;
    use std::io::Cursor;
    use std::sync::atomic::{AtomicU64, Ordering};

    static FRAME_TEST_COUNTER: AtomicU64 = AtomicU64::new(0);

    fn temp_file(name: &str) -> PathBuf {
        let id = FRAME_TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!(
            "camera_app_frame_test_{}_{}",
            std::process::id(),
            id
        ));
        fs::create_dir_all(&dir).expect("create temp dir");
        dir.join(name)
    }

    fn build_exif_app1(orientation: u16, big_endian: bool, include_extra_tag: bool) -> Vec<u8> {
        let mut tiff = Vec::new();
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

        // TIFF header: byte order ("MM" or "II"), magic 42, IFD0 offset = 8.
        tiff.extend_from_slice(if big_endian { b"MM" } else { b"II" });
        push_u16(&mut tiff, 42);
        push_u32(&mut tiff, 8);

        let entry_count = if include_extra_tag { 2u16 } else { 1u16 };
        push_u16(&mut tiff, entry_count);

        if include_extra_tag {
            // Dummy ImageWidth tag (0x0100, SHORT, count=1, value=96) before Orientation.
            push_u16(&mut tiff, 0x0100);
            push_u16(&mut tiff, 3);
            push_u32(&mut tiff, 1);
            push_u16(&mut tiff, 96);
            push_u16(&mut tiff, 0);
        }

        // Tag 0x0112 (Orientation), type SHORT (3), count 1, left-justified value + 2-byte pad.
        push_u16(&mut tiff, 0x0112);
        push_u16(&mut tiff, 3);
        push_u32(&mut tiff, 1);
        push_u16(&mut tiff, orientation);
        push_u16(&mut tiff, 0);

        // Next IFD offset = 0.
        push_u32(&mut tiff, 0);

        let payload_len = 6 + tiff.len();
        let seg_len = (payload_len + 2) as u16;
        let mut seg = Vec::with_capacity(2 + seg_len as usize);
        seg.extend_from_slice(&[0xFF, 0xE1]);
        seg.extend_from_slice(&seg_len.to_be_bytes());
        seg.extend_from_slice(b"Exif\0\0");
        seg.extend_from_slice(&tiff);
        seg
    }

    fn encode_jpeg_with_exif(
        img: &DynamicImage,
        orientation: u16,
        big_endian: bool,
        include_xmp: bool,
    ) -> Vec<u8> {
        let mut raw = Vec::new();
        {
            let mut enc = JpegEncoder::new_with_quality(&mut raw, 98);
            enc.encode_image(img).expect("encode jpeg");
        }
        assert_eq!(&raw[0..2], &[0xFF, 0xD8]);

        let exif_app1 = build_exif_app1(orientation, big_endian, true);
        let mut out = Vec::with_capacity(raw.len() + exif_app1.len() + 128);
        out.extend_from_slice(&raw[0..2]);
        if include_xmp {
            // Place a dummy XMP APP1 before Exif APP1 to verify multi-APP1 JPEG parsing.
            let xmp_seg = crate::gpano::build_app1_xmp_segment("<x:xmpmeta/>").unwrap();
            out.extend_from_slice(&xmp_seg);
        }
        out.extend_from_slice(&exif_app1);
        out.extend_from_slice(&raw[2..]);
        out
    }

    /// Creates an asymmetric portrait reference image (64x96) whose 4 quadrants + corner marker
    /// distinguish all 8 dihedral EXIF orientations unambiguously.
    fn asymmetric_reference_image() -> DynamicImage {
        let w = 64u32;
        let h = 96u32;
        let mut img = RgbImage::new(w, h);
        for (x, y, px) in img.enumerate_pixels_mut() {
            let color = match (x < w / 2, y < h / 2) {
                (true, true) => [230, 35, 35],    // Top-left: red
                (false, true) => [35, 220, 45],   // Top-right: green
                (true, false) => [40, 65, 235],   // Bottom-left: blue
                (false, false) => [235, 215, 35], // Bottom-right: yellow
            };
            *px = image::Rgb(color);
        }
        // Bright white marker near top-left inner corner for extra asymmetry.
        for y in 8..20 {
            for x in 8..16 {
                img.put_pixel(x, y, image::Rgb([245, 245, 245]));
            }
        }
        DynamicImage::ImageRgb8(img)
    }

    fn apply_inverse_exif(reference: &DynamicImage, orientation: u8) -> DynamicImage {
        match orientation {
            1 => reference.clone(),
            2 => reference.fliph(),
            3 => reference.rotate180(),
            4 => reference.flipv(),
            5 => reference.fliph().rotate270(),
            6 => reference.rotate270(),
            7 => reference.fliph().rotate90(),
            8 => reference.rotate90(),
            _ => unreachable!(),
        }
    }

    #[test]
    fn exif_orientation_all_8_values_little_and_big_endian_probe_and_decode() {
        let reference = asymmetric_reference_image();
        let ref_rgb = reference.to_rgb8();
        let (ref_w, ref_h) = ref_rgb.dimensions();

        for orientation in 1u8..=8 {
            for big_endian in [false, true] {
                let stored = apply_inverse_exif(&reference, orientation);
                let expected_raw_dims = if orientation >= 5 {
                    (ref_h, ref_w)
                } else {
                    (ref_w, ref_h)
                };
                assert_eq!(
                    (stored.width(), stored.height()),
                    expected_raw_dims,
                    "raw pre-orientation dims mismatch for orientation {orientation}"
                );

                // Also test extensionless/tmp filename + multi-APP1 (XMP + Exif) on odd orientations.
                let jpeg_bytes = encode_jpeg_with_exif(
                    &stored,
                    u16::from(orientation),
                    big_endian,
                    orientation % 2 == 1,
                );
                let fname = if orientation == 6 && !big_endian {
                    "android_portrait_frame.tmp"
                } else {
                    "exif_frame.jpg"
                };
                let path = temp_file(fname);
                fs::write(&path, &jpeg_bytes).expect("write exif jpeg");

                let input = FrameInput::from_file(&path, CameraPose::new(0.0, 0.0, 0.0), 50.0);
                let descs = probe_descriptors(std::slice::from_ref(&input)).expect("probe");
                assert_eq!(
                    (descs[0].width, descs[0].height),
                    (ref_w, ref_h),
                    "probe_descriptors must return post-orientation dims for orient={orientation} be={big_endian}"
                );

                let decoded = decode_frame(&input).expect("decode");
                assert_eq!(
                    (decoded.width, decoded.height),
                    (ref_w, ref_h),
                    "decode_frame must return upright dims for orient={orientation} be={big_endian}"
                );

                let ref_raw = ref_rgb.as_raw();
                let mae: f64 = decoded
                    .rgb
                    .iter()
                    .zip(ref_raw.iter())
                    .map(|(&a, &b)| f64::from(a.abs_diff(b)))
                    .sum::<f64>()
                    / ref_raw.len() as f64;
                assert!(
                    mae < 5.0,
                    "decoded upright image mismatch for orient={orientation} be={big_endian}: MAE={mae:.2}"
                );

                let _ = fs::remove_dir_all(path.parent().unwrap());
            }
        }
    }

    #[test]
    fn probe_descriptors_reads_exif_header_only_without_decoding_pixels() {
        // Minimal header-only JPEG: SOI + APP1 Exif(6) + SOF0(96x64) + SOS + EOI,
        // intentionally omitting DQT/DHT tables and scan entropy data so full pixel decoding
        // MUST fail while header-only probing succeeds with post-orientation dimensions (64x96).
        let mut header_only = Vec::new();
        header_only.extend_from_slice(&[0xFF, 0xD8]); // SOI
        header_only.extend_from_slice(&build_exif_app1(6, false, false)); // Orientation 6 (90° CW)
        header_only.extend_from_slice(&[
            0xFF, 0xC0, 0x00, 0x11, // SOF0, length=17
            8,    // precision
            0x00, 64, // raw height = 64
            0x00, 96, // raw width = 96
            3,  // 3 components (Y, Cb, Cr)
            1, 0x11, 0, // Y
            2, 0x11, 1, // Cb
            3, 0x11, 1, // Cr
        ]);
        header_only.extend_from_slice(&[
            0xFF, 0xDA, 0x00, 0x0C, // SOS, length=12
            3, 1, 0x00, 2, 0x11, 3, 0x11, 0x00, 0x3F, 0x00,
        ]);
        header_only.extend_from_slice(&[0xFF, 0xD9]); // EOI

        let path = temp_file("header_only_orient6.jpg");
        fs::write(&path, &header_only).expect("write header-only jpeg");

        let input = FrameInput::from_file(&path, CameraPose::new(0.0, 0.0, 0.0), 50.0);
        let descs = probe_descriptors(std::slice::from_ref(&input))
            .expect("header-only probe must succeed on valid headers + EXIF");
        assert_eq!((descs[0].width, descs[0].height), (64, 96));

        // Full pixel decode on the same header-only JPEG must fail (no DQT/DHT/scan pixels).
        let mut reader = Cursor::new(&header_only);
        assert!(
            image::codecs::jpeg::JpegDecoder::new(&mut reader).is_ok(),
            "header construction succeeds"
        );
        assert!(
            decode_frame(&input).is_err(),
            "full pixel decode must fail on header-only JPEG without tables/scan data"
        );

        let _ = fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn probe_and_proxy_extraction_respect_cancellation_token() {
        let input = FrameInput::from_rgb(
            32,
            24,
            vec![128u8; 32 * 24 * 3],
            CameraPose::new(0.0, 0.0, 0.0),
            60.0,
        )
        .unwrap();
        let token = CancellationToken::new();
        token.cancel();

        assert!(matches!(
            probe_descriptors_cancellable(std::slice::from_ref(&input), Some(&token)),
            Err(StitchError::Cancelled)
        ));
        assert!(matches!(
            build_proxies(
                std::slice::from_ref(&input),
                &[],
                64,
                1 << 20,
                CancelGuard::single(Some(&token))
            ),
            Err(StitchError::Cancelled)
        ));
    }
}
