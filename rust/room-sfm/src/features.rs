use crate::exposure::srgb_to_linear;
use image::imageops::FilterType;
use std::f32::consts::{PI, SQRT_2};
use std::path::Path;

#[derive(Debug, Clone)]
pub struct Keypoint {
    /// Coordinates in original full-resolution image pixels.
    pub x: f64,
    pub y: f64,
    pub rgb: [u8; 3],
    /// Mean 5x5 linear RGB patch around the keypoint for cross-view exposure equalization.
    pub patch_rgb: [f32; 3],
    pub desc: [f32; 128],
}

#[derive(Debug, Clone)]
pub struct ImageFeatures {
    pub keypoints: Vec<Keypoint>,
}

struct GrayImage {
    w: usize,
    h: usize,
    data: Vec<f32>,
}

impl GrayImage {
    #[inline]
    fn get(&self, x: isize, y: isize) -> f32 {
        let cx = x.clamp(0, self.w as isize - 1) as usize;
        let cy = y.clamp(0, self.h as isize - 1) as usize;
        self.data[cy * self.w + cx]
    }

    fn blur(&self, sigma: f32) -> GrayImage {
        let radius = (sigma * 2.5).ceil() as isize;
        let mut kernel = Vec::with_capacity((2 * radius + 1) as usize);
        let mut sum = 0.0f32;
        for i in -radius..=radius {
            let v = (-0.5 * (i as f32 / sigma).powi(2)).exp();
            kernel.push(v);
            sum += v;
        }
        for v in &mut kernel {
            *v /= sum;
        }
        let mut tmp = vec![0.0f32; self.w * self.h];
        for y in 0..self.h {
            let row = y * self.w;
            for x in 0..self.w {
                let mut acc = 0.0f32;
                for (ki, &kv) in kernel.iter().enumerate() {
                    let sx =
                        (x as isize + ki as isize - radius).clamp(0, self.w as isize - 1) as usize;
                    acc += self.data[row + sx] * kv;
                }
                tmp[row + x] = acc;
            }
        }
        let mut out = vec![0.0f32; self.w * self.h];
        for y in 0..self.h {
            for x in 0..self.w {
                let mut acc = 0.0f32;
                for (ki, &kv) in kernel.iter().enumerate() {
                    let sy =
                        (y as isize + ki as isize - radius).clamp(0, self.h as isize - 1) as usize;
                    acc += tmp[sy * self.w + x] * kv;
                }
                out[y * self.w + x] = acc;
            }
        }
        GrayImage {
            w: self.w,
            h: self.h,
            data: out,
        }
    }

    fn downsample2(&self) -> GrayImage {
        let nw = self.w / 2;
        let nh = self.h / 2;
        let mut data = vec![0.0f32; nw * nh];
        for y in 0..nh {
            for x in 0..nw {
                data[y * nw + x] = self.data[(y * 2) * self.w + (x * 2)];
            }
        }
        GrayImage { w: nw, h: nh, data }
    }
}

struct Candidate {
    oct: usize,
    scale_idx: usize,
    x: f32,
    y: f32,
    sigma: f32,
    score: f32,
}

pub fn extract_features(
    path: &Path,
    max_width: u32,
    max_keypoints: usize,
) -> Result<ImageFeatures, String> {
    let img = image::open(path).map_err(|e| e.to_string())?.to_rgb8();
    let orig_w = img.width();
    let orig_h = img.height();

    let (work_img, scale_to_orig) = if orig_w > max_width {
        let nh = ((orig_h as f64) * (max_width as f64) / (orig_w as f64)).round() as u32;
        let resized = image::imageops::resize(&img, max_width, nh, FilterType::Triangle);
        (resized, orig_w as f64 / max_width as f64)
    } else {
        (img.clone(), 1.0)
    };

    let w = work_img.width() as usize;
    let h = work_img.height() as usize;
    let mut gray_data = Vec::with_capacity(w * h);
    for p in work_img.pixels() {
        let y = (0.299 * p[0] as f32 + 0.587 * p[1] as f32 + 0.114 * p[2] as f32) / 255.0;
        gray_data.push(y);
    }
    let base = GrayImage {
        w,
        h,
        data: gray_data,
    }
    .blur(1.2);

    // 3 octaves, 3 scales per octave (6 blurred images per octave -> 5 DoG layers -> 3 extrema layers).
    const OCTAVES: usize = 3;
    const SCALES: usize = 3;
    let sigma0 = 1.6f32;
    let k = 2.0f32.powf(1.0 / SCALES as f32);

    let mut oct_gauss: Vec<Vec<GrayImage>> = Vec::with_capacity(OCTAVES);
    let mut current = base;
    for oct in 0..OCTAVES {
        let mut layers = Vec::with_capacity(SCALES + 3);
        let mut prev_sigma = if oct == 0 { 1.2 } else { sigma0 };
        layers.push(current);
        for s in 1..(SCALES + 3) {
            let target = sigma0 * k.powi(s as i32);
            let ds = (target * target - prev_sigma * prev_sigma).max(0.25).sqrt();
            let blurred = layers.last().unwrap().blur(ds);
            layers.push(blurred);
            prev_sigma = target;
        }
        current = layers[SCALES].downsample2();
        oct_gauss.push(layers);
    }

    let mut candidates = Vec::new();
    for (oct, layers) in oct_gauss.iter().enumerate() {
        let mut dogs = Vec::with_capacity(layers.len() - 1);
        for s in 0..(layers.len() - 1) {
            let a = &layers[s];
            let b = &layers[s + 1];
            let diff: Vec<f32> = b
                .data
                .iter()
                .zip(a.data.iter())
                .map(|(bv, av)| bv - av)
                .collect();
            dogs.push(GrayImage {
                w: a.w,
                h: a.h,
                data: diff,
            });
        }
        let ow = layers[0].w;
        let oh = layers[0].h;
        if ow < 16 || oh < 16 {
            continue;
        }
        for s in 1..=SCALES {
            let d_prev = &dogs[s - 1];
            let d_curr = &dogs[s];
            let d_next = &dogs[s + 1];
            for y in 4..(oh - 4) {
                for x in 4..(ow - 4) {
                    let v = d_curr.data[y * ow + x];
                    if v.abs() < 0.006 {
                        continue;
                    }
                    let mut is_max = true;
                    let mut is_min = true;
                    'nbr: for dl in [d_prev, d_curr, d_next] {
                        for dy in -1isize..=1 {
                            let row = (y as isize + dy) as usize * ow;
                            for dx in -1isize..=1 {
                                let nv = dl.data[row + (x as isize + dx) as usize];
                                if nv > v {
                                    is_max = false;
                                }
                                if nv < v {
                                    is_min = false;
                                }
                                if !is_max && !is_min {
                                    break 'nbr;
                                }
                            }
                        }
                    }
                    if !is_max && !is_min {
                        continue;
                    }
                    // 2D Hessian edge filter + sub-pixel localization
                    let idx = y * ow + x;
                    let dxx = d_curr.data[idx + 1] + d_curr.data[idx - 1] - 2.0 * v;
                    let dyy = d_curr.data[idx + ow] + d_curr.data[idx - ow] - 2.0 * v;
                    let dxy = 0.25
                        * (d_curr.data[idx + ow + 1]
                            - d_curr.data[idx + ow - 1]
                            - d_curr.data[idx - ow + 1]
                            + d_curr.data[idx - ow - 1]);
                    let det = dxx * dyy - dxy * dxy;
                    let tr = dxx + dyy;
                    if det <= 1e-8 || tr * tr / det > 12.1 {
                        continue;
                    }
                    let gx = 0.5 * (d_curr.data[idx + 1] - d_curr.data[idx - 1]);
                    let gy = 0.5 * (d_curr.data[idx + ow] - d_curr.data[idx - ow]);
                    let ox = -(dyy * gx - dxy * gy) / det;
                    let oy = -(-dxy * gx + dxx * gy) / det;
                    if ox.abs() > 0.75 || oy.abs() > 0.75 {
                        continue;
                    }
                    let score = (v + 0.5 * (gx * ox + gy * oy)).abs();
                    if score < 0.007 {
                        continue;
                    }
                    candidates.push(Candidate {
                        oct,
                        scale_idx: s,
                        x: x as f32 + ox,
                        y: y as f32 + oy,
                        sigma: sigma0 * k.powi(s as i32),
                        score,
                    });
                }
            }
        }
    }

    // Spatial bucketing (16x10 grid) so keypoints cover all walls/corners evenly.
    let gx_cells = 16usize;
    let gy_cells = 10usize;
    let mut buckets: Vec<Vec<Candidate>> = (0..(gx_cells * gy_cells)).map(|_| Vec::new()).collect();
    for c in candidates {
        let oct_scale = (1usize << c.oct) as f32;
        let wx = c.x * oct_scale;
        let wy = c.y * oct_scale;
        let bx = ((wx / w as f32) * gx_cells as f32).clamp(0.0, (gx_cells - 1) as f32) as usize;
        let by = ((wy / h as f32) * gy_cells as f32).clamp(0.0, (gy_cells - 1) as f32) as usize;
        buckets[by * gx_cells + bx].push(c);
    }
    let per_bucket = (max_keypoints / (gx_cells * gy_cells)).max(4);
    let mut selected = Vec::with_capacity(max_keypoints);
    for mut b in buckets {
        b.sort_by(|a, b| b.score.total_cmp(&a.score));
        b.truncate(per_bucket);
        selected.extend(b);
    }
    selected.sort_by(|a, b| b.score.total_cmp(&a.score));
    selected.truncate(max_keypoints);

    // Compute orientation + 128-dim RootSIFT descriptor for each selected keypoint.
    let mut keypoints = Vec::with_capacity(selected.len());
    for c in selected {
        let gimg = &oct_gauss[c.oct][c.scale_idx];
        let angle = dominant_orientation(gimg, c.x, c.y, c.sigma);
        let Some(desc) = compute_rootsift(gimg, c.x, c.y, c.sigma, angle) else {
            continue;
        };
        let oct_scale = (1usize << c.oct) as f64;
        let ox = (c.x as f64 * oct_scale) * scale_to_orig;
        let oy = (c.y as f64 * oct_scale) * scale_to_orig;
        let px = (ox.round() as i64).clamp(0, orig_w as i64 - 1) as u32;
        let py = (oy.round() as i64).clamp(0, orig_h as i64 - 1) as u32;
        let p = img.get_pixel(px, py);
        let mut lin = [0.0f32; 3];
        let mut pn = 0.0f32;
        for dy in -2i64..=2 {
            let sy = (py as i64 + dy).clamp(0, orig_h as i64 - 1) as u32;
            for dx in -2i64..=2 {
                let sx = (px as i64 + dx).clamp(0, orig_w as i64 - 1) as u32;
                let sp = img.get_pixel(sx, sy);
                lin[0] += srgb_to_linear(sp[0]);
                lin[1] += srgb_to_linear(sp[1]);
                lin[2] += srgb_to_linear(sp[2]);
                pn += 1.0;
            }
        }
        keypoints.push(Keypoint {
            x: ox,
            y: oy,
            rgb: [p[0], p[1], p[2]],
            patch_rgb: [lin[0] / pn, lin[1] / pn, lin[2] / pn],
            desc,
        });
    }

    Ok(ImageFeatures { keypoints })
}

fn dominant_orientation(img: &GrayImage, cx: f32, cy: f32, sigma: f32) -> f32 {
    let mut hist = [0.0f32; 36];
    let rad = (3.0 * 1.5 * sigma).round() as isize;
    let inv2s2 = -0.5 / (1.5 * sigma).powi(2);
    let ix = cx.round() as isize;
    let iy = cy.round() as isize;
    for dy in -rad..=rad {
        for dx in -rad..=rad {
            let r2 = (dx * dx + dy * dy) as f32;
            if r2 > (rad * rad) as f32 {
                continue;
            }
            let x = ix + dx;
            let y = iy + dy;
            if x <= 0 || y <= 0 || x >= img.w as isize - 1 || y >= img.h as isize - 1 {
                continue;
            }
            let gx = img.get(x + 1, y) - img.get(x - 1, y);
            let gy = img.get(x, y + 1) - img.get(x, y - 1);
            let mag = (gx * gx + gy * gy).sqrt();
            let w = (r2 * inv2s2).exp();
            let mut ang = gy.atan2(gx);
            if ang < 0.0 {
                ang += 2.0 * PI;
            }
            let bin = ((ang / (2.0 * PI)) * 36.0) as usize % 36;
            hist[bin] += mag * w;
        }
    }
    let mut best_bin = 0;
    let mut best_val = -1.0f32;
    for (i, &v) in hist.iter().enumerate() {
        if v > best_val {
            best_val = v;
            best_bin = i;
        }
    }
    let prev = hist[(best_bin + 35) % 36];
    let curr = hist[best_bin];
    let next = hist[(best_bin + 1) % 36];
    let denom = prev - 2.0 * curr + next;
    let shift = if denom.abs() > 1e-6 {
        0.5 * (prev - next) / denom
    } else {
        0.0
    };
    ((best_bin as f32 + 0.5 + shift) / 36.0) * 2.0 * PI
}

fn compute_rootsift(
    img: &GrayImage,
    cx: f32,
    cy: f32,
    sigma: f32,
    angle: f32,
) -> Option<[f32; 128]> {
    let mut desc = [0.0f32; 128];
    let cos_a = angle.cos();
    let sin_a = angle.sin();
    let hist_width = 3.0 * sigma;
    let rad = (hist_width * 2.5 * SQRT_2).round() as isize;
    let ix = cx.round() as isize;
    let iy = cy.round() as isize;

    for dy in -rad..=rad {
        for dx in -rad..=rad {
            let x = ix + dx;
            let y = iy + dy;
            if x <= 0 || y <= 0 || x >= img.w as isize - 1 || y >= img.h as isize - 1 {
                continue;
            }
            let rx = (dx as f32 * cos_a + dy as f32 * sin_a) / hist_width + 1.5;
            let ry = (-dx as f32 * sin_a + dy as f32 * cos_a) / hist_width + 1.5;
            if rx <= -1.0 || rx >= 4.0 || ry <= -1.0 || ry >= 4.0 {
                continue;
            }
            let gx = img.get(x + 1, y) - img.get(x - 1, y);
            let gy = img.get(x, y + 1) - img.get(x, y - 1);
            let mag = (gx * gx + gy * gy).sqrt();
            let weight = (-((rx - 1.5).powi(2) + (ry - 1.5).powi(2)) / 8.0).exp();
            let mut ori = gy.atan2(gx) - angle;
            while ori < 0.0 {
                ori += 2.0 * PI;
            }
            while ori >= 2.0 * PI {
                ori -= 2.0 * PI;
            }
            let obin = (ori / (2.0 * PI)) * 8.0;

            let r0 = ry.floor() as isize;
            let c0 = rx.floor() as isize;
            let o0 = obin.floor() as isize;
            let dr = ry - r0 as f32;
            let dc = rx - c0 as f32;
            let do_ = obin - o0 as f32;

            for ir in 0..2 {
                let rr = r0 + ir;
                if !(0..4).contains(&rr) {
                    continue;
                }
                let wr = if ir == 0 { 1.0 - dr } else { dr };
                for ic in 0..2 {
                    let cc = c0 + ic;
                    if !(0..4).contains(&cc) {
                        continue;
                    }
                    let wc = if ic == 0 { 1.0 - dc } else { dc };
                    for io in 0..2 {
                        let oo = ((o0 + io) % 8 + 8) % 8;
                        let wo = if io == 0 { 1.0 - do_ } else { do_ };
                        desc[(rr as usize * 4 + cc as usize) * 8 + oo as usize] +=
                            mag * weight * wr * wc * wo;
                    }
                }
            }
        }
    }

    // Standard SIFT clamp + L2 norm, then RootSIFT (L1 norm + sqrt -> L2 norm).
    let l2: f32 = desc.iter().map(|v| v * v).sum::<f32>().sqrt();
    if l2 < 1e-6 {
        return None;
    }
    for v in &mut desc {
        *v = (*v / l2).min(0.2);
    }
    let l1: f32 = desc.iter().sum();
    if l1 < 1e-6 {
        return None;
    }
    let mut norm2 = 0.0f32;
    for v in &mut desc {
        *v = (*v / l1).sqrt();
        norm2 += *v * *v;
    }
    let inv = 1.0 / norm2.sqrt().max(1e-6);
    for v in &mut desc {
        *v *= inv;
    }
    Some(desc)
}
