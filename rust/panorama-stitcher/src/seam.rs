//! Which photo is visible where, decided on a small copy of the canvas.
//!
//! Averaging overlapping photos doubles everything that does not line up perfectly, and near objects
//! never do when the phone is not turned around its lens. So every pixel gets one photo. A minimum cut
//! leads each border through places where both photos look alike.
//!
//! Brightness still has to change gently. The small canvas therefore also carries a correction map:
//! the difference between a wide and a narrow transition of the blurred photos. The renderer adds it
//! to the full-size pixels. Together that is a two-band blend without any blur at full size.

use std::collections::VecDeque;

use crate::frame::{downsample_rgb, FrameDescriptor, ProxyFrame, SourceRect};
use crate::math::{sample_rgb_bilinear, CameraModel, OutputProjection};
use crate::parallel::map_parallel;
use crate::{BlendMode, CancelGuard, StitchError};

/// Longest side of the small canvas.
const COARSE: u32 = 1600;
/// Seams keep this distance from the border of a photo, if another one covers the place.
const BORDER: i32 = 3;

pub(crate) struct SeamPlan {
    pub width: usize,
    pub height: usize,
    /// Small canvas pixels per full-size pixel.
    pub scale: f64,
    pub wraps: bool,
    pub layers: Vec<Weights>,
    /// Added to the weighted photos.
    pub correction: Vec<[f32; 3]>,
    /// Part of each photo that is needed at all.
    pub rects: Vec<SourceRect>,
}

/// Share of one photo on its part of the small canvas. `x0` may be negative on a closed ring.
pub(crate) struct Weights {
    pub x0: i32,
    pub y0: i32,
    pub width: usize,
    pub height: usize,
    pub values: Vec<f32>,
}

impl Weights {
    /// Full-size rows this photo shows up in, end exclusive.
    pub fn rows(&self, scale: f64) -> (u32, u32) {
        let used = |y: usize| {
            self.values[y * self.width..][..self.width]
                .iter()
                .any(|&v| v > 0.0)
        };
        let first = (0..self.height).find(|&y| used(y));
        let last = (0..self.height).rfind(|&y| used(y));
        let Some((first, last)) = first.zip(last) else {
            return (0, 0);
        };
        let row = |y: f64| ((f64::from(self.y0) + y) / scale).max(0.0);
        (
            row(first as f64 - 1.0).floor() as u32,
            row(last as f64 + 2.0).ceil() as u32,
        )
    }
}

struct Layer {
    x0: i32,
    y0: i32,
    width: usize,
    height: usize,
    /// Columns without the repeated margin of a layer that spans the whole ring.
    core: std::ops::Range<usize>,
    rgb: Vec<[f32; 3]>,
    /// Distance to the photo's border, 0 outside.
    edge: Vec<f32>,
    /// Far enough inside for a seam.
    inner: Vec<bool>,
}

struct Canvas {
    projection: OutputProjection,
    width: i32,
    height: i32,
    wrap: bool,
}

impl Canvas {
    fn index(&self, x: i32, y: i32) -> Option<usize> {
        let x = if self.wrap {
            x.rem_euclid(self.width)
        } else {
            x
        };
        (x >= 0 && x < self.width && y >= 0 && y < self.height)
            .then(|| (y * self.width + x) as usize)
    }
}

pub(crate) fn plan_seams(
    projection: &OutputProjection,
    descriptors: &[FrameDescriptor],
    cams: &[CameraModel],
    gains: &[f32],
    proxies: &[ProxyFrame],
    mode: BlendMode,
    cancel: CancelGuard<'_>,
) -> Result<SeamPlan, StitchError> {
    let scale =
        (f64::from(COARSE) / f64::from(projection.width().max(projection.height()))).min(1.0);
    let small = projection.scaled(scale);
    let canvas = Canvas {
        projection: small,
        width: small.width() as i32,
        height: small.height() as i32,
        wrap: small.wraps_horizontally(),
    };
    let scale = f64::from(small.width()) / f64::from(projection.width());
    let wide = ((canvas.width.max(canvas.height) as f32 * 0.03) as i32).max(3);

    let layers = map_parallel(cams.len(), |i| {
        cancel.check()?;
        Ok(warp_layer(&canvas, &cams[i], gains[i], &proxies[i], wide))
    })?;
    let labels = assign_photos(&canvas, &layers, cancel)?;

    let blended = map_parallel(cams.len(), |i| {
        cancel.check()?;
        Ok(blend_layer(&canvas, &layers[i], &labels, i, wide, mode))
    })?;
    let count = (canvas.width * canvas.height) as usize;
    let (mut narrow_sum, mut wide_sum) = (vec![0.0f32; count], vec![0.0f32; count]);
    for (layer, b) in layers.iter().zip(&blended) {
        layer.for_core(&canvas, |k, c| {
            narrow_sum[c] += b.narrow[k];
            wide_sum[c] += b.wide[k];
        });
    }
    let mut correction = vec![[0.0f32; 3]; count];
    let mut weights = Vec::with_capacity(layers.len());
    for (layer, b) in layers.iter().zip(blended) {
        let mut values = b.narrow;
        for (k, value) in values.iter_mut().enumerate() {
            if let Some(c) = layer.canvas_index(&canvas, k) {
                *value /= narrow_sum[c].max(1e-6);
            }
        }
        layer.for_core(&canvas, |k, c| {
            let share = b.wide[k] / wide_sum[c].max(1e-6) - values[k];
            for (sum, v) in correction[c].iter_mut().zip(b.smooth[k]) {
                *sum += share * v;
            }
        });
        weights.push(Weights {
            x0: layer.x0,
            y0: layer.y0,
            width: layer.width,
            height: layer.height,
            values,
        });
    }
    let rects = cams
        .iter()
        .zip(descriptors)
        .zip(&weights)
        .map(|((cam, d), w)| visible_rect(&canvas, cam, d, w))
        .collect();
    Ok(SeamPlan {
        width: canvas.width as usize,
        height: canvas.height as usize,
        scale,
        wraps: canvas.wrap,
        layers: weights,
        correction,
        rects,
    })
}

impl Layer {
    fn canvas_index(&self, canvas: &Canvas, k: usize) -> Option<usize> {
        canvas.index(
            self.x0 + (k % self.width) as i32,
            self.y0 + (k / self.width) as i32,
        )
    }

    /// Calls `f(layer index, canvas index)` once per canvas pixel.
    fn for_core(&self, canvas: &Canvas, mut f: impl FnMut(usize, usize)) {
        for y in 0..self.height {
            for x in self.core.clone() {
                let k = y * self.width + x;
                if let Some(c) = self.canvas_index(canvas, k) {
                    f(k, c);
                }
            }
        }
    }
}

fn warp_layer(
    canvas: &Canvas,
    cam: &CameraModel,
    gain: f32,
    proxy: &ProxyFrame,
    wide: i32,
) -> Layer {
    let fp = canvas.projection.frame_footprint(cam);
    let full = canvas.wrap && fp.x_end - fp.x_start >= canvas.width;
    // A photo around the whole ring repeats its ends, so blurs run across the seam of the canvas.
    let margin = if full { wide.min(canvas.width / 2) } else { 0 };
    let (x0, y0) = (fp.x_start - margin, fp.y_start as i32);
    let width = (fp.x_end - fp.x_start + 2 * margin).max(0) as usize;
    let height = (fp.y_end - fp.y_start) as usize;

    let focal = canvas.projection.px_per_rad();
    let proxy_focal = cam.focal_px * f64::from(proxy.width) / f64::from(cam.width);
    let shrink = (focal / proxy_focal).min(1.0);
    let (pw, ph, pixels) = downsample_rgb(proxy, (f64::from(proxy.width) * shrink) as u32);
    let small = cam.scaled(pw, ph);

    let clearance = f64::from(BORDER) * cam.focal_px / focal;
    let mut rgb = vec![[0.0f32; 3]; width * height];
    let mut edge = vec![0.0f32; width * height];
    let mut inner = vec![false; width * height];
    for y in 0..height {
        for x in 0..width {
            let ray = canvas
                .projection
                .output_to_world(x0 + x as i32, y0 + y as i32);
            let Some((sx, sy, distance)) = cam.world_to_pixel(ray) else {
                continue;
            };
            let k = y * width + x;
            edge[k] = distance.max(1e-6) as f32;
            let nearest = sx
                .min(sy)
                .min(f64::from(cam.width - 1) - sx)
                .min(f64::from(cam.height - 1) - sy);
            inner[k] = nearest >= clearance;
            let (px, py) = small.project(ray).unwrap_or((0.0, 0.0));
            rgb[k] = sample_rgb_bilinear(&pixels, pw, ph, px, py).map(|v| v * gain);
        }
    }
    Layer {
        x0,
        y0,
        width,
        height,
        core: margin as usize..(width - margin as usize),
        rgb,
        edge,
        inner,
    }
}

const NONE: u16 = u16::MAX;

/// Adds one photo after the other and cuts it against what is already there.
fn assign_photos(
    canvas: &Canvas,
    layers: &[Layer],
    cancel: CancelGuard<'_>,
) -> Result<Vec<u16>, StitchError> {
    let count = (canvas.width * canvas.height) as usize;
    let mut labels = vec![NONE; count];
    let mut color = vec![[0.0f32; 3]; count];
    let mut depth = vec![0.0f32; count];

    for (i, layer) in layers.iter().enumerate() {
        cancel.check()?;
        // Canvas pixel -> layer pixel, and which of them both sides could fill.
        let mut own = vec![u32::MAX; count];
        let mut nodes: Vec<usize> = Vec::new();
        let mut node_of = vec![u32::MAX; count];
        layer.for_core(canvas, |k, c| {
            if layer.inner[k] {
                own[c] = k as u32;
                if labels[c] != NONE {
                    node_of[c] = nodes.len() as u32;
                    nodes.push(c);
                }
            }
        });

        let mut graph = FlowGraph::new(nodes.len());
        let difference: Vec<f32> = nodes
            .iter()
            .map(|&c| {
                let (a, b) = (color[c], layer.rgb[own[c] as usize]);
                (0..3).map(|n| (a[n] - b[n]).abs()).sum()
            })
            .collect();
        for (n, &c) in nodes.iter().enumerate() {
            let (x, y) = (c as i32 % canvas.width, c as i32 / canvas.width);
            // Without a better reason the photo that sees the place closer to its middle wins.
            let mut lean = (layer.edge[own[c] as usize] - depth[c]) * 12.0;
            for (dir, (dx, dy)) in [(1, 0), (0, 1), (-1, 0), (0, -1)].into_iter().enumerate() {
                let Some(o) = canvas.index(x + dx, y + dy) else {
                    continue;
                };
                if node_of[o] != u32::MAX {
                    if dir < 2 {
                        let other = node_of[o] as usize;
                        let cost = difference[n] + difference[other] + 3.0;
                        graph.connect(n, other, dir, (cost * 8.0) as i32);
                    }
                } else if own[o] != u32::MAX {
                    lean += 1e5; // next to a place only the new photo covers
                } else if labels[o] != NONE {
                    lean -= 1e5; // next to a place the new photo does not reach
                }
            }
            graph.terminal[n] = (lean * 8.0) as i32;
        }
        let takes = graph.cut();
        for (n, &c) in nodes.iter().enumerate() {
            if !takes[n] {
                own[c] = u32::MAX;
            }
        }
        for c in 0..count {
            if own[c] != u32::MAX {
                let k = own[c] as usize;
                labels[c] = i as u16;
                color[c] = layer.rgb[k];
                depth[c] = layer.edge[k];
            }
        }
    }

    // What is left lies at the very border of a photo.
    for (i, layer) in layers.iter().enumerate() {
        layer.for_core(canvas, |k, c| {
            let open = labels[c] == NONE || depth[c] < 0.0;
            if open && layer.edge[k] > -depth[c] {
                labels[c] = i as u16;
                depth[c] = -layer.edge[k]; // negative: not final, a later photo may see it better
            }
        });
    }
    Ok(labels)
}

/// Maximum flow on the pixel grid (Dinic). `terminal` is positive towards the new photo and
/// negative towards the old one.
struct FlowGraph {
    /// Right, down, left, up.
    next: Vec<[u32; 4]>,
    capacity: Vec<[i32; 4]>,
    terminal: Vec<i32>,
}

impl FlowGraph {
    fn new(nodes: usize) -> Self {
        Self {
            next: vec![[u32::MAX; 4]; nodes],
            capacity: vec![[0; 4]; nodes],
            terminal: vec![0; nodes],
        }
    }

    fn connect(&mut self, a: usize, b: usize, dir: usize, capacity: i32) {
        self.next[a][dir] = b as u32;
        self.next[b][dir + 2] = a as u32;
        self.capacity[a][dir] = capacity;
        self.capacity[b][dir + 2] = capacity;
    }

    /// Nodes on the side of the new photo.
    fn cut(&mut self) -> Vec<bool> {
        let n = self.terminal.len();
        let mut level = vec![u32::MAX; n];
        let mut arc = vec![0u8; n];
        let mut queue = VecDeque::new();
        loop {
            level.fill(u32::MAX);
            queue.clear();
            for (v, &t) in self.terminal.iter().enumerate() {
                if t > 0 {
                    level[v] = 0;
                    queue.push_back(v);
                }
            }
            let sources: Vec<usize> = queue.iter().copied().collect();
            let mut reached = u32::MAX;
            while let Some(v) = queue.pop_front() {
                if level[v] >= reached {
                    break;
                }
                for d in 0..4 {
                    let o = self.next[v][d] as usize;
                    if self.capacity[v][d] > 0 && level[o] == u32::MAX {
                        level[o] = level[v] + 1;
                        if self.terminal[o] < 0 {
                            reached = reached.min(level[o]);
                        }
                        queue.push_back(o);
                    }
                }
            }
            if reached == u32::MAX {
                return level.iter().map(|&l| l != u32::MAX).collect();
            }
            arc.fill(0);
            for source in sources {
                self.push_from(source, &level, &mut arc);
            }
        }
    }

    /// Blocking flow from one source, depth first without recursion.
    fn push_from(&mut self, source: usize, level: &[u32], arc: &mut [u8]) {
        let mut path: Vec<(usize, usize)> = Vec::new();
        let mut v = source;
        while self.terminal[source] > 0 {
            if self.terminal[v] < 0 {
                let mut flow = self.terminal[source].min(-self.terminal[v]);
                for &(u, d) in &path {
                    flow = flow.min(self.capacity[u][d]);
                }
                self.terminal[source] -= flow;
                self.terminal[v] += flow;
                let mut back = path.len();
                for (at, &(u, d)) in path.iter().enumerate() {
                    self.capacity[u][d] -= flow;
                    let o = self.next[u][d] as usize;
                    self.capacity[o][(d + 2) % 4] += flow;
                    if self.capacity[u][d] == 0 {
                        back = back.min(at);
                    }
                }
                // Go on from the first full edge instead of from the start.
                if back < path.len() {
                    v = path[back].0;
                    path.truncate(back);
                }
                continue;
            }
            let mut advanced = false;
            while arc[v] < 4 {
                let d = arc[v] as usize;
                let o = self.next[v][d] as usize;
                if self.capacity[v][d] > 0 && level[o] == level[v] + 1 {
                    path.push((v, d));
                    v = o;
                    advanced = true;
                    break;
                }
                arc[v] += 1;
            }
            if !advanced {
                let Some((u, _)) = path.pop() else {
                    return;
                };
                arc[u] += 1;
                v = u;
            }
        }
    }
}

struct Blended {
    narrow: Vec<f32>,
    wide: Vec<f32>,
    smooth: Vec<[f32; 3]>,
}

fn blend_layer(
    canvas: &Canvas,
    layer: &Layer,
    labels: &[u16],
    index: usize,
    wide: i32,
    mode: BlendMode,
) -> Blended {
    let (w, h) = (layer.width, layer.height);
    let mask: Vec<f32> = (0..w * h)
        .map(|k| {
            let mine = layer
                .canvas_index(canvas, k)
                .is_some_and(|c| labels[c] == index as u16);
            f32::from(u8::from(mine))
        })
        .collect();
    let mut soft = box_blur(&box_blur(&mask, w, h, wide), w, h, wide / 2);
    // Fade out before the photo ends.
    for (value, edge) in soft.iter_mut().zip(&layer.edge) {
        *value = if *edge > 0.0 {
            *value * (edge * 12.0).min(1.0) + 1e-7
        } else {
            0.0
        };
    }
    let narrow = if mode == BlendMode::Feather {
        soft.clone()
    } else {
        let mut narrow = box_blur(&mask, w, h, 1);
        for ((value, edge), mine) in narrow.iter_mut().zip(&layer.edge).zip(&mask) {
            if *edge <= 0.0 && *mine == 0.0 {
                *value = 0.0;
            }
        }
        narrow
    };

    let valid: Vec<f32> = layer
        .edge
        .iter()
        .map(|&e| f32::from(u8::from(e > 0.0)))
        .collect();
    let blur = |v: &[f32]| box_blur(&box_blur(v, w, h, 4), w, h, 4);
    let share = blur(&valid);
    let channels: [Vec<f32>; 3] =
        std::array::from_fn(|n| blur(&layer.rgb.iter().map(|p| p[n]).collect::<Vec<_>>()));
    let smooth = (0..w * h)
        .map(|k| std::array::from_fn(|n| channels[n][k] / share[k].max(1e-4)))
        .collect();
    Blended {
        narrow,
        wide: soft,
        smooth,
    }
}

/// Mean over `2 * radius + 1` pixels in both directions, everything outside counts as 0.
fn box_blur(src: &[f32], w: usize, h: usize, radius: i32) -> Vec<f32> {
    let r = radius.max(0) as usize;
    let norm = 1.0 / (2 * r + 1) as f32;
    let mut across = vec![0.0f32; src.len()];
    let mut sums = vec![0.0f32; w.max(h) + 1];
    for y in 0..h {
        let row = &src[y * w..(y + 1) * w];
        for x in 0..w {
            sums[x + 1] = sums[x] + row[x];
        }
        for x in 0..w {
            across[y * w + x] = (sums[(x + r + 1).min(w)] - sums[x.saturating_sub(r)]) * norm;
        }
    }
    let mut out = vec![0.0f32; src.len()];
    for x in 0..w {
        for y in 0..h {
            sums[y + 1] = sums[y] + across[y * w + x];
        }
        for y in 0..h {
            out[y * w + x] =
                ((sums[(y + r + 1).min(h)] - sums[y.saturating_sub(r)]) * norm).max(0.0);
        }
    }
    out
}

/// Source pixels behind all weights, with room for the interpolation between small canvas pixels.
fn visible_rect(
    canvas: &Canvas,
    cam: &CameraModel,
    d: &FrameDescriptor,
    weights: &Weights,
) -> SourceRect {
    let (w, h) = (weights.width, weights.height);
    let (mut x0, mut y0, mut x1, mut y1) = (f64::MAX, f64::MAX, f64::MIN, f64::MIN);
    let used = |x: usize, y: usize| weights.values[y * w + x] > 0.0;
    for y in 0..h {
        for x in 0..w {
            if !used(x, y) {
                continue;
            }
            let enclosed = x > 0
                && y > 0
                && x + 1 < w
                && y + 1 < h
                && used(x - 1, y)
                && used(x + 1, y)
                && used(x, y - 1)
                && used(x, y + 1);
            if enclosed {
                continue;
            }
            for (dx, dy) in [(-2, -2), (2, -2), (-2, 2), (2, 2)] {
                let ray = canvas
                    .projection
                    .output_to_world(weights.x0 + x as i32 + dx, weights.y0 + y as i32 + dy);
                if let Some((px, py)) = cam.project(ray) {
                    x0 = x0.min(px);
                    y0 = y0.min(py);
                    x1 = x1.max(px);
                    y1 = y1.max(py);
                }
            }
        }
    }
    let low = |v: f64, size: u32| (v - 3.0).clamp(0.0, f64::from(size - 1)) as u32;
    let high = |v: f64, size: u32| (v + 4.0).clamp(1.0, f64::from(size)) as u32;
    let (left, top) = (low(x0, d.width), low(y0, d.height));
    SourceRect {
        x0: left,
        y0: top,
        width: high(x1, d.width).max(left + 1) - left,
        height: high(y1, d.height).max(top + 1) - top,
    }
}
