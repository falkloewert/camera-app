//! Frame descriptors, proxy downsampling, and strictly memory-budgeted LRU full-res cache.
//!
//! Full-resolution images stay on disk and are loaded on demand during strip rendering.
//! Alignment operates exclusively on compact downsampled proxies (PM-17).

use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::Arc;

use image::RgbImage;

use crate::math::CameraPose;
use crate::StitchError;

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

/// Compact downsampled grayscale proxy used for fast, low-RAM alignment and gain estimation.
#[derive(Debug, Clone)]
pub struct ProxyFrame {
    pub width: u32,
    pub height: u32,
    /// Grayscale luma values in `[0.0, 255.0]`.
    pub luma: Vec<f32>,
}

impl ProxyFrame {
    pub fn memory_bytes(&self) -> u64 {
        (self.luma.len() * std::mem::size_of::<f32>()) as u64
    }
}

/// Decoded full-resolution RGB24 frame stored temporarily in the bounded LRU cache.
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

/// Probes frame dimensions from headers without decoding full pixel buffers.
pub fn probe_descriptors(inputs: &[FrameInput]) -> Result<Vec<FrameDescriptor>, StitchError> {
    let mut out = Vec::with_capacity(inputs.len());
    for (index, input) in inputs.iter().enumerate() {
        if !(5.0..=165.0).contains(&input.hfov_deg) || !input.hfov_deg.is_finite() {
            return Err(StitchError::InvalidConfig(format!(
                "Frame {index} has invalid hfov_deg: {}",
                input.hfov_deg
            )));
        }
        let (width, height) = match &input.source {
            FrameSource::File(path) => image::image_dimensions(path).map_err(|e| {
                StitchError::Decode(format!(
                    "Failed to probe dimensions of {}: {e}",
                    path.display()
                ))
            })?,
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

/// Loads each frame sequentially, builds its compact proxy, and drops the full-resolution buffer
/// immediately so at most 1 full-res frame is in memory during the proxy extraction phase.
pub fn build_proxies_streaming(
    inputs: &[FrameInput],
    max_dim: u32,
) -> Result<(Vec<ProxyFrame>, u64), StitchError> {
    let max_dim = max_dim.max(32);
    let mut proxies = Vec::with_capacity(inputs.len());
    let mut peak_temp_bytes: u64 = 0;
    let mut total_proxy_bytes: u64 = 0;

    for input in inputs {
        let decoded = decode_frame(input)?;
        let decoded_bytes = decoded.bytes();
        let proxy = downsample_to_proxy(&decoded, max_dim);
        total_proxy_bytes += proxy.memory_bytes();
        peak_temp_bytes = peak_temp_bytes.max(total_proxy_bytes + decoded_bytes);
        proxies.push(proxy);
        // `decoded` is dropped here before the next frame is opened!
    }

    Ok((proxies, peak_temp_bytes))
}

/// Decodes a single full-resolution frame from disk (or shares the Arc for memory frames).
pub fn decode_frame(input: &FrameInput) -> Result<DecodedFrame, StitchError> {
    match &input.source {
        FrameSource::File(path) => {
            let img = image::open(path).map_err(|e| {
                StitchError::Decode(format!("Failed to decode {}: {e}", path.display()))
            })?;
            let rgb: RgbImage = img.to_rgb8();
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

/// Area-averaging downsample to grayscale luma proxy (fast, alias-free for correlation).
fn downsample_to_proxy(frame: &DecodedFrame, max_dim: u32) -> ProxyFrame {
    let src_w = frame.width;
    let src_h = frame.height;
    let longest = src_w.max(src_h);
    let (dst_w, dst_h) = if longest <= max_dim {
        (src_w, src_h)
    } else {
        let scale = f64::from(max_dim) / f64::from(longest);
        (
            ((f64::from(src_w) * scale).round() as u32).max(16),
            ((f64::from(src_h) * scale).round() as u32).max(16),
        )
    };

    let mut luma = vec![0.0f32; (dst_w * dst_h) as usize];
    let sw = src_w as usize;
    let sh = src_h as usize;
    let dw = dst_w as usize;
    let dh = dst_h as usize;
    let raw = &frame.rgb;

    for dy in 0..dh {
        let y0 = (dy * sh) / dh;
        let y1 = (((dy + 1) * sh) / dh).max(y0 + 1).min(sh);
        for dx in 0..dw {
            let x0 = (dx * sw) / dw;
            let x1 = (((dx + 1) * sw) / dw).max(x0 + 1).min(sw);
            let mut sum = 0.0f32;
            let mut count = 0u32;
            for sy in y0..y1 {
                let row_off = sy * sw;
                for sx in x0..x1 {
                    let p = (row_off + sx) * 3;
                    sum += 0.299 * f32::from(raw[p])
                        + 0.587 * f32::from(raw[p + 1])
                        + 0.114 * f32::from(raw[p + 2]);
                    count += 1;
                }
            }
            luma[dy * dw + dx] = sum / (count.max(1) as f32);
        }
    }

    ProxyFrame {
        width: dst_w,
        height: dst_h,
        luma,
    }
}

/// Cache telemetry for verifying bounded-RAM disk streaming in tests and diagnostics.
#[derive(Debug, Clone, Copy, Default)]
pub struct FrameCacheStats {
    pub peak_cached_frames: usize,
    pub peak_cached_bytes: u64,
    pub disk_loads: usize,
    pub cache_hits: usize,
    pub evictions: usize,
}

struct CacheEntry {
    index: usize,
    frame: DecodedFrame,
}

/// Strictly memory-budgeted LRU cache of decoded full-resolution frames.
///
/// Guarantees that cached decoded bytes never exceed `budget_bytes` (except when a single
/// source frame alone exceeds `budget_bytes`, in which case at most 1 frame is kept at a time).
pub struct FrameCache<'a> {
    inputs: &'a [FrameInput],
    descriptors: &'a [FrameDescriptor],
    budget_bytes: u64,
    current_bytes: u64,
    entries: VecDeque<CacheEntry>,
    stats: FrameCacheStats,
}

impl<'a> FrameCache<'a> {
    pub fn new(
        inputs: &'a [FrameInput],
        descriptors: &'a [FrameDescriptor],
        budget_bytes: u64,
    ) -> Self {
        Self {
            inputs,
            descriptors,
            budget_bytes,
            current_bytes: 0,
            entries: VecDeque::new(),
            stats: FrameCacheStats::default(),
        }
    }

    /// Returns the decoded full-resolution frame `index`, loading from disk and evicting LRU
    /// entries first if needed to stay within `budget_bytes`.
    pub fn get(&mut self, index: usize) -> Result<DecodedFrame, StitchError> {
        if let Some(pos) = self.entries.iter().position(|e| e.index == index) {
            self.stats.cache_hits += 1;
            let entry = self.entries.remove(pos).expect("position validated");
            let frame = entry.frame.clone();
            self.entries.push_back(entry);
            return Ok(frame);
        }

        let incoming_bytes = self.descriptors[index].decoded_bytes();
        // Evict oldest entries BEFORE decoding the new frame so peak RAM stays bounded!
        while !self.entries.is_empty()
            && self.current_bytes.saturating_add(incoming_bytes) > self.budget_bytes
        {
            if let Some(evicted) = self.entries.pop_front() {
                self.current_bytes = self.current_bytes.saturating_sub(evicted.frame.bytes());
                self.stats.evictions += 1;
            }
        }

        let decoded = decode_frame(&self.inputs[index])?;
        let bytes = decoded.bytes();
        self.stats.disk_loads += 1;

        self.current_bytes = self.current_bytes.saturating_add(bytes);
        self.entries.push_back(CacheEntry {
            index,
            frame: decoded.clone(),
        });

        self.stats.peak_cached_frames = self.stats.peak_cached_frames.max(self.entries.len());
        self.stats.peak_cached_bytes = self.stats.peak_cached_bytes.max(self.current_bytes);

        Ok(decoded)
    }

    /// Drops all cached frames immediately.
    pub fn clear(&mut self) {
        self.entries.clear();
        self.current_bytes = 0;
    }

    pub fn stats(&self) -> FrameCacheStats {
        self.stats
    }
}
