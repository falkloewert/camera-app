//! Which photo is visible where, decided on a small copy of the canvas.
//!
//! Averaging overlapping photos doubles everything that does not line up perfectly, and near objects
//! never do when the phone is not turned around its lens. So every pixel gets one photo. A minimum cut
//! leads each border through places where both photos look alike.
//!
//! Where a straight edge (window frame, ceiling corner, rug border) must cross a seam under parallax,
//! a smooth local displacement field pulls both photos gently together at the seam and decays to zero
//! inside each photo.
//!
//! Brightness still has to change gently. The small canvas therefore also carries a correction map:
//! the difference between a wide and a narrow transition of the blurred photos. The renderer adds it
//! to the full-size pixels. Together that is a two-band blend without any blur at full size.

use std::collections::{BTreeMap, VecDeque};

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
    /// Smooth per-pixel full-res source-coordinate offset `(du, dv)` closing parallax steps at seams.
    /// Empty when no local warp was needed for this layer.
    pub warp: Vec<[f32; 2]>,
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
    luma: Vec<f32>,
    /// Horizontal and vertical luma gradient at each pixel, for edge-avoiding seam cuts.
    grad: Vec<[f32; 2]>,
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

    let mut layers = map_parallel(cams.len(), |i| {
        cancel.check()?;
        Ok(warp_layer(&canvas, &cams[i], gains[i], &proxies[i], wide))
    })?;
    let labels = assign_photos(&canvas, &layers, cancel)?;
    let warps = compute_seam_warps(&canvas, &mut layers, cams, &labels, scale, cancel)?;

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
    for ((layer, b), warp) in layers.iter().zip(blended).zip(warps) {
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
            warp,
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

    /// Maps canvas `(cx, cy)` to this layer's local `(lx, ly)` inside its core, accounting for 360° wrap.
    fn local_coords(&self, canvas: &Canvas, cx: i32, cy: i32) -> Option<(i32, i32)> {
        let ly = cy - self.y0;
        if ly < 0 || ly >= self.height as i32 {
            return None;
        }
        let mut lx = cx - self.x0;
        if canvas.wrap {
            if lx < self.core.start as i32 {
                lx += canvas.width;
            } else if lx >= self.core.end as i32 {
                lx -= canvas.width;
            }
        }
        if lx >= 0 && lx < self.width as i32 {
            Some((lx, ly))
        } else {
            None
        }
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
    let luma: Vec<f32> = rgb
        .iter()
        .map(|p| 0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2])
        .collect();
    let mut grad = vec![[0.0f32; 2]; width * height];
    for y in 1..height.saturating_sub(1) {
        for x in 1..width.saturating_sub(1) {
            let k = y * width + x;
            if edge[k] > 0.0
                && edge[k - 1] > 0.0
                && edge[k + 1] > 0.0
                && edge[k - width] > 0.0
                && edge[k + width] > 0.0
            {
                grad[k] = [
                    0.5 * (luma[k + 1] - luma[k - 1]),
                    0.5 * (luma[k + width] - luma[k - width]),
                ];
            }
        }
    }
    Layer {
        x0,
        y0,
        width,
        height,
        core: margin as usize..(width - margin as usize),
        rgb,
        luma,
        grad,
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
    let mut grad = vec![[0.0f32; 2]; count];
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
        // Squared color + gradient mismatch so seams strongly avoid slicing through misaligned
        // straight edges (window frames, ceiling corners, furniture) and route through flat areas.
        let difference: Vec<f32> = nodes
            .iter()
            .map(|&c| {
                let k = own[c] as usize;
                let (a, b) = (color[c], layer.rgb[k]);
                let color_sq =
                    ((a[0] - b[0]).powi(2) + (a[1] - b[1]).powi(2) + (a[2] - b[2]).powi(2)) / 3.0;
                let (ga, gb) = (grad[c], layer.grad[k]);
                let grad_sq = (ga[0] - gb[0]).powi(2) + (ga[1] - gb[1]).powi(2);
                ((color_sq + 2.0 * grad_sq) / 8.0).min(10_000.0)
            })
            .collect();
        for (n, &c) in nodes.iter().enumerate() {
            let (x, y) = (c as i32 % canvas.width, c as i32 / canvas.width);
            // Gentle tie-breaker toward photo centers so identical flat regions stay neat, while
            // never forcing the seam through a misaligned edge.
            let mut terminal = ((layer.edge[own[c] as usize] - depth[c]) * 2.0).round() as i32;
            for (dir, (dx, dy)) in [(1, 0), (0, 1), (-1, 0), (0, -1)].into_iter().enumerate() {
                let Some(o) = canvas.index(x + dx, y + dy) else {
                    continue;
                };
                if node_of[o] != u32::MAX {
                    if dir < 2 {
                        let other = node_of[o] as usize;
                        let cost = (difference[n] + difference[other] + 4.0) as i32;
                        graph.connect(n, other, dir, cost);
                    }
                } else if own[o] != u32::MAX {
                    terminal = terminal.saturating_add(20_000_000);
                } else if labels[o] != NONE {
                    terminal = terminal.saturating_sub(20_000_000);
                }
            }
            graph.terminal[n] = terminal;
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
                grad[c] = layer.grad[k];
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

#[derive(Clone, Copy)]
struct SeamSample {
    cx: i32,
    cy: i32,
    la: u16,
    lb: u16,
}

#[derive(Clone, Copy)]
struct SeamShift {
    cx: i32,
    cy: i32,
    la: u16,
    lb: u16,
    dx: f32,
    dy: f32,
}

/// Estimates smooth local parallax shifts along every seam, splits them 50/50 between both
/// neighboring photos, diffuses them smoothly to zero away from the seam, warps the coarse
/// layers so two-band brightness correction stays aligned, and returns per-layer full-res
/// source-pixel offsets `(du, dv)`.
fn compute_seam_warps(
    canvas: &Canvas,
    layers: &mut [Layer],
    cams: &[CameraModel],
    labels: &[u16],
    scale: f64,
    cancel: CancelGuard<'_>,
) -> Result<Vec<Vec<[f32; 2]>>, StitchError> {
    let w = canvas.width;
    let h = canvas.height;
    let n_layers = layers.len();
    if n_layers < 2 {
        return Ok(vec![Vec::new(); n_layers]);
    }

    // 1. Sample seam boundary pixels (every 2nd pixel in checkerboard order for speed).
    let mut samples: Vec<SeamSample> = Vec::new();
    for y in 0..h {
        for x in 0..w {
            if (x + y) & 1 != 0 {
                continue;
            }
            let c = (y * w + x) as usize;
            let la = labels[c];
            if la == NONE {
                continue;
            }
            for (dx, dy) in [(1, 0), (0, 1)] {
                let Some(o) = canvas.index(x + dx, y + dy) else {
                    continue;
                };
                let lb = labels[o];
                if lb != NONE && lb != la {
                    let (a, b) = if la < lb { (la, lb) } else { (lb, la) };
                    samples.push(SeamSample {
                        cx: x,
                        cy: y,
                        la: a,
                        lb: b,
                    });
                    break;
                }
            }
        }
    }

    // 2. Measure local 2D shift at each seam sample via regularized ZNCC patch matching.
    const MAX_SEARCH: i32 = 4; // up to +-3.5 coarse pixels (~20 full-res px per side)
    let raw: Vec<Option<SeamShift>> = map_parallel(samples.len(), |idx| {
        if idx % 64 == 0 {
            cancel.check()?;
        }
        let s = samples[idx];
        let layer_a = &layers[s.la as usize];
        let layer_b = &layers[s.lb as usize];
        let (Some((ax, ay)), Some((bx, by))) = (
            layer_a.local_coords(canvas, s.cx, s.cy),
            layer_b.local_coords(canvas, s.cx, s.cy),
        ) else {
            return Ok(None);
        };
        let Some((dx, dy)) = match_seam_patch(layer_a, (ax, ay), layer_b, (bx, by), MAX_SEARCH)
        else {
            return Ok(None);
        };
        // Forward-backward consistency rejects occlusion boundaries (e.g. near door frame over far garden).
        if dx.hypot(dy) > 0.25 {
            let bx2 = bx + dx.round() as i32;
            let by2 = by + dy.round() as i32;
            let Some((rdx, rdy)) =
                match_seam_patch(layer_b, (bx2, by2), layer_a, (ax, ay), MAX_SEARCH)
            else {
                return Ok(None);
            };
            // b(bx + round(d)) was searched around a(ax, ay); consistent when rdx ≈ round(dx) - dx.
            let err = (rdx - (dx.round() - dx)).hypot(rdy - (dy.round() - dy));
            if err > 0.85 {
                return Ok(None);
            }
        }
        Ok(Some(SeamShift {
            cx: s.cx,
            cy: s.cy,
            la: s.la,
            lb: s.lb,
            dx,
            dy,
        }))
    })?;

    let valid: Vec<SeamShift> = raw.into_iter().flatten().collect();

    // 3. Spatial median consistency filter per photo pair to kill any isolated spurious match.
    let mut by_pair: BTreeMap<(u16, u16), Vec<SeamShift>> = BTreeMap::new();
    for sh in valid {
        by_pair.entry((sh.la, sh.lb)).or_default().push(sh);
    }

    // Constraints per layer: (local_k, target_dx, target_dy)
    let mut constraints: Vec<Vec<(usize, f32, f32)>> = vec![Vec::new(); n_layers];
    for ((la, lb), pts) in by_pair {
        let mut xs = Vec::new();
        let mut ys = Vec::new();
        for p in &pts {
            xs.clear();
            ys.clear();
            for q in &pts {
                let mut ddx = (p.cx - q.cx).abs();
                if canvas.wrap {
                    ddx = ddx.min(w - ddx);
                }
                let ddy = (p.cy - q.cy).abs();
                if ddx * ddx + ddy * ddy <= 144 {
                    xs.push(q.dx);
                    ys.push(q.dy);
                }
            }
            if xs.len() < 2 && p.dx.hypot(p.dy) > 1.2 {
                continue;
            }
            xs.sort_by(|a, b| a.total_cmp(b));
            ys.sort_by(|a, b| a.total_cmp(b));
            let mx = xs[xs.len() / 2];
            let my = ys[ys.len() / 2];
            if (p.dx - mx).hypot(p.dy - my) > 1.8 {
                continue;
            }
            let fdx = 0.5 * (p.dx + mx);
            let fdy = 0.5 * (p.dy + my);
            if let Some((ax, ay)) = layers[la as usize].local_coords(canvas, p.cx, p.cy) {
                let ka = ay as usize * layers[la as usize].width + ax as usize;
                constraints[la as usize].push((ka, -0.5 * fdx, -0.5 * fdy));
            }
            if let Some((bx, by)) = layers[lb as usize].local_coords(canvas, p.cx, p.cy) {
                let kb = by as usize * layers[lb as usize].width + bx as usize;
                constraints[lb as usize].push((kb, 0.5 * fdx, 0.5 * fdy));
            }
        }
    }

    // 4. Diffuse smooth displacement field per layer, warp coarse rgb, convert to source (du, dv).
    let max_src_shift = (f64::from(MAX_SEARCH) + 0.5) / scale;
    let solved = map_parallel(n_layers, |i| {
        cancel.check()?;
        let layer = &layers[i];
        let cons = &constraints[i];
        let has_shift = cons.iter().any(|c| c.1.hypot(c.2) > 0.1);
        if !has_shift {
            return Ok((Vec::new(), None));
        }
        let lw = layer.width;
        let lh = layer.height;
        let n = lw * lh;
        let mut target_x = vec![0.0f32; n];
        let mut target_y = vec![0.0f32; n];
        let mut w_con = vec![0.0f32; n];
        for &(k, tx, ty) in cons {
            target_x[k] += tx;
            target_y[k] += ty;
            w_con[k] += 1.0;
        }
        for ((tx_slot, ty_slot), w_slot) in target_x.iter_mut().zip(&mut target_y).zip(&mut w_con) {
            if *w_slot > 0.0 {
                let mut tx = *tx_slot / *w_slot;
                let mut ty = *ty_slot / *w_slot;
                // Cap per-layer shift to 2.0 coarse px so straight lines stay visually straight.
                let len = tx.hypot(ty);
                if len > 2.0 {
                    tx *= 2.0 / len;
                    ty *= 2.0 / len;
                }
                *tx_slot = tx;
                *ty_slot = ty;
                *w_slot = 1.5;
            }
        }

        // Long-range screened Poisson SOR diffusion: very low spatial slope (~3-4% max) so
        // straight window/door frames never visibly bend while seam steps close cleanly.
        let mut ux = vec![0.0f32; n];
        let mut uy = vec![0.0f32; n];
        const LAMBDA: f32 = 0.0006;
        const OMEGA: f32 = 1.65;
        let full_ring = layer.core.start > 0;
        let ring_w = canvas.width as usize;
        for _ in 0..70 {
            for y in 0..lh {
                let row = y * lw;
                for x in 0..lw {
                    let k = row + x;
                    if layer.edge[k] <= 0.0 {
                        continue;
                    }
                    let mut sx = w_con[k] * target_x[k];
                    let mut sy = w_con[k] * target_y[k];
                    let mut den = LAMBDA + w_con[k];
                    if x > 0 && layer.edge[k - 1] > 0.0 {
                        sx += ux[k - 1];
                        sy += uy[k - 1];
                        den += 1.0;
                    }
                    if x + 1 < lw && layer.edge[k + 1] > 0.0 {
                        sx += ux[k + 1];
                        sy += uy[k + 1];
                        den += 1.0;
                    }
                    if y > 0 && layer.edge[k - lw] > 0.0 {
                        sx += ux[k - lw];
                        sy += uy[k - lw];
                        den += 1.0;
                    }
                    if y + 1 < lh && layer.edge[k + lw] > 0.0 {
                        sx += ux[k + lw];
                        sy += uy[k + lw];
                        den += 1.0;
                    }
                    ux[k] += OMEGA * (sx / den - ux[k]);
                    uy[k] += OMEGA * (sy / den - uy[k]);
                }
            }
            if full_ring {
                let m = layer.core.start;
                for y in 0..lh {
                    let row = y * lw;
                    for x in 0..m {
                        ux[row + x] = ux[row + x + ring_w];
                        uy[row + x] = uy[row + x + ring_w];
                        ux[row + m + ring_w + x] = ux[row + m + x];
                        uy[row + m + ring_w + x] = uy[row + m + x];
                    }
                }
            }
        }

        // Resample coarse layer rgb using (ux, uy) so two-band correction stays aligned.
        let mut warped_rgb = layer.rgb.clone();
        let cam = &cams[i];
        let mut src_warp = vec![[0.0f32; 2]; n];
        for y in 0..lh {
            for x in 0..lw {
                let k = y * lw + x;
                if layer.edge[k] <= 0.0 {
                    continue;
                }
                let dx = ux[k];
                let dy = uy[k];
                if dx.abs() < 1e-4 && dy.abs() < 1e-4 {
                    continue;
                }
                // Sample warped coarse RGB.
                let sx_c = (x as f32 + dx).clamp(0.0, (lw - 1) as f32);
                let sy_c = (y as f32 + dy).clamp(0.0, (lh - 1) as f32);
                let x0 = sx_c.floor() as usize;
                let y0 = sy_c.floor() as usize;
                let x1 = (x0 + 1).min(lw - 1);
                let y1 = (y0 + 1).min(lh - 1);
                let fx = sx_c - x0 as f32;
                let fy = sy_c - y0 as f32;
                let idx = [y0 * lw + x0, y0 * lw + x1, y1 * lw + x0, y1 * lw + x1];
                let ws = [
                    (1.0 - fx) * (1.0 - fy),
                    fx * (1.0 - fy),
                    (1.0 - fx) * fy,
                    fx * fy,
                ];
                let mut acc = [0.0f32; 3];
                let mut wsum = 0.0f32;
                for (&ik, &wi) in idx.iter().zip(&ws) {
                    if layer.edge[ik] > 0.0 {
                        for (a, &v) in acc.iter_mut().zip(&layer.rgb[ik]) {
                            *a += v * wi;
                        }
                        wsum += wi;
                    }
                }
                if wsum > 1e-4 {
                    warped_rgb[k] = acc.map(|v| v / wsum);
                }

                // Convert coarse canvas shift (dx, dy) -> full-res source pixel offset (du, dv).
                let cx = f64::from(layer.x0) + x as f64;
                let cy = f64::from(layer.y0) + y as f64;
                let ray0 = canvas.projection.output_to_world_f(cx, cy);
                let ray1 = canvas
                    .projection
                    .output_to_world_f(cx + f64::from(dx), cy + f64::from(dy));
                if let (Some((p0x, p0y)), Some((p1x, p1y))) = (cam.project(ray0), cam.project(ray1))
                {
                    let mut du = p1x - p0x;
                    let mut dv = p1y - p0y;
                    let len = du.hypot(dv);
                    if len > max_src_shift {
                        let s = max_src_shift / len;
                        du *= s;
                        dv *= s;
                    }
                    src_warp[k] = [du as f32, dv as f32];
                }
            }
        }
        Ok((src_warp, Some(warped_rgb)))
    })?;

    let mut warps = Vec::with_capacity(n_layers);
    for (layer, (src_warp, warped_rgb)) in layers.iter_mut().zip(solved) {
        if let Some(rgb) = warped_rgb {
            layer.rgb = rgb;
        }
        warps.push(src_warp);
    }
    Ok(warps)
}

/// Finds the minimum-norm local shift `(dx, dy)` in `layer_b` matching `layer_a`'s 9x9 patch around `(ax, ay)`.
/// Returns `Some((dx, dy))` when confident (including `(0, 0)` anchor if already tightly aligned).
fn match_seam_patch(
    a: &Layer,
    (ax, ay): (i32, i32),
    b: &Layer,
    (bx, by): (i32, i32),
    max_search: i32,
) -> Option<(f32, f32)> {
    const R: i32 = 4;
    const SIDE: usize = (2 * R + 1) as usize;
    let r = R;
    let side = SIDE;
    let (aw, ah) = (a.width as i32, a.height as i32);
    let (bw, bh) = (b.width as i32, b.height as i32);
    if ax < r || ay < r || ax + r >= aw || ay + r >= ah {
        return None;
    }
    let search = max_search
        .min(bx - r)
        .min(by - r)
        .min(bw - 1 - r - bx)
        .min(bh - 1 - r - by);
    if search < 2 {
        return None;
    }

    let mut patch = [0.0f32; SIDE * SIDE];
    let mut mean_a = 0.0f32;
    for dy in -r..=r {
        let row = (ay + dy) as usize * a.width;
        for dx in -r..=r {
            let k = row + (ax + dx) as usize;
            if a.edge[k] <= 0.0 {
                return None;
            }
            let idx = (dy + r) as usize * side + (dx + r) as usize;
            let v = a.luma[k];
            patch[idx] = v;
            mean_a += v;
        }
    }
    let count = (side * side) as f32;
    mean_a /= count;
    let mut energy_a = 0.0f32;
    for v in &mut patch {
        *v -= mean_a;
        energy_a += *v * *v;
    }
    if energy_a < 10.0 * count {
        return None;
    }

    let shifts = (2 * search + 1) as usize;
    let mut raw_scores = vec![-1.0f32; shifts * shifts];
    let mut best_pen = -2.0f32;
    let mut best_pos = (0i32, 0i32);
    let mut best_raw = -1.0f32;
    let mut zero_raw = -1.0f32;

    for sy in -search..=search {
        for sx in -search..=search {
            let mut sum_b = 0.0f32;
            let mut sq_b = 0.0f32;
            let mut cross = 0.0f32;
            let mut ok = true;
            for py in -r..=r {
                let row_b = (by + sy + py) as usize * b.width;
                let row_p = (py + r) as usize * side;
                for px in -r..=r {
                    let kb = row_b + (bx + sx + px) as usize;
                    if b.edge[kb] <= 0.0 {
                        ok = false;
                        break;
                    }
                    let vb = b.luma[kb];
                    sum_b += vb;
                    sq_b += vb * vb;
                    cross += patch[row_p + (px + r) as usize] * vb;
                }
                if !ok {
                    break;
                }
            }
            if !ok {
                continue;
            }
            let var_b = sq_b - sum_b * sum_b / count;
            if var_b < 10.0 * count {
                continue;
            }
            let z = cross / (var_b * energy_a).sqrt();
            let si = (sy + search) as usize * shifts + (sx + search) as usize;
            raw_scores[si] = z;
            if sx == 0 && sy == 0 {
                zero_raw = z;
            }
            // Small minimum-norm penalty solves the aperture problem along straight edges.
            let pen = z - 0.0025 * (sx * sx + sy * sy) as f32;
            if pen > best_pen {
                best_pen = pen;
                best_pos = (sx, sy);
                best_raw = z;
            }
        }
    }

    if zero_raw >= 0.93 {
        return Some((0.0, 0.0));
    }
    let (bx_s, by_s) = best_pos;
    if best_raw < 0.85
        || best_raw <= zero_raw + 0.04
        || bx_s.abs() >= search
        || by_s.abs() >= search
    {
        return None;
    }

    let k = (by_s + search) as usize * shifts + (bx_s + search) as usize;
    let peak = |l: f32, m: f32, r: f32| {
        if l < 0.0 || r < 0.0 {
            return 0.0;
        }
        let bend = l - 2.0 * m + r;
        if bend < -1e-6 {
            (0.5 * (l - r) / bend).clamp(-0.5, 0.5)
        } else {
            0.0
        }
    };
    let fdx = bx_s as f32 + peak(raw_scores[k - 1], best_raw, raw_scores[k + 1]);
    let fdy = by_s as f32 + peak(raw_scores[k - shifts], best_raw, raw_scores[k + shifts]);
    Some((fdx, fdy))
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

/// Source pixels behind all weights, with room for interpolation and local seam warp.
fn visible_rect(
    canvas: &Canvas,
    cam: &CameraModel,
    d: &FrameDescriptor,
    weights: &Weights,
) -> SourceRect {
    let (w, h) = (weights.width, weights.height);
    let (mut x0, mut y0, mut x1, mut y1) = (f64::MAX, f64::MAX, f64::MIN, f64::MIN);
    let mut max_du = 0.0f64;
    let mut max_dv = 0.0f64;
    if !weights.warp.is_empty() {
        for (&v, &[du, dv]) in weights.values.iter().zip(&weights.warp) {
            if v > 0.0 {
                max_du = max_du.max(f64::from(du.abs()));
                max_dv = max_dv.max(f64::from(dv.abs()));
            }
        }
    }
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
    let low = |v: f64, pad: f64, size: u32| (v - 3.0 - pad).clamp(0.0, f64::from(size - 1)) as u32;
    let high = |v: f64, pad: f64, size: u32| (v + 4.0 + pad).clamp(1.0, f64::from(size)) as u32;
    let (left, top) = (low(x0, max_du, d.width), low(y0, max_dv, d.height));
    SourceRect {
        x0: left,
        y0: top,
        width: high(x1, max_du, d.width).max(left + 1) - left,
        height: high(y1, max_dv, d.height).max(top + 1) - top,
    }
}
