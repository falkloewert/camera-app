//! Draws the picture of a scan for the list: the room from outside, cut open. Same math as the shader in `viewer.html`.

use crate::mesh::{fill, is_front, Surface};
use crate::scan::{dot, sub, Bounds, Scene, Splats, Vec3};

pub const SIZE: usize = 640;
/// Direction from which the 3D page shows the room first.
const YAW: f32 = 0.6;
const PITCH: f32 = -1.1;
const FIELD: f32 = 0.8;
/// How far the box reaches around the room, as in the 3D page.
const MARGIN: f32 = 0.3;

pub struct Blob {
    pub depth: f32,
    x: f32,
    y: f32,
    /// Inverse covariance on the picture.
    a: f32,
    b: f32,
    c: f32,
    reach: [f32; 2],
    alpha: f32,
    color: Vec3,
}

/// A camera without a lens error. Row and column of its middle, and how many pixels one meter takes at one meter.
pub struct View {
    pub eye: Vec3,
    pub right: Vec3,
    pub up: Vec3,
    pub forward: Vec3,
    pub focal: f32,
    pub middle: [f32; 2],
}

impl Blob {
    /// None if nothing of splat `i` would be visible.
    pub fn new(splats: &Splats, i: usize, view: &View) -> Option<Self> {
        let View {
            eye,
            right,
            up,
            forward,
            focal,
            ..
        } = view;
        let d = sub(splats.position[i], *eye);
        let depth = dot(d, *forward);
        if depth < 0.1 {
            return None;
        }
        let (qx, qy) = (dot(d, *right) / depth, dot(d, *up) / depth);
        let s = focal / depth;
        let ju: Vec3 = [0, 1, 2].map(|k| s * (right[k] - qx * forward[k]));
        let jv: Vec3 = [0, 1, 2].map(|k| s * (up[k] - qy * forward[k]));
        // The covariance is the sum over the three axes of the splat.
        let [w, x, y, z] = splats.rotation[i];
        let axes = [
            [
                1.0 - 2.0 * (y * y + z * z),
                2.0 * (x * y + w * z),
                2.0 * (x * z - w * y),
            ],
            [
                2.0 * (x * y - w * z),
                1.0 - 2.0 * (x * x + z * z),
                2.0 * (y * z + w * x),
            ],
            [
                2.0 * (x * z + w * y),
                2.0 * (y * z - w * x),
                1.0 - 2.0 * (x * x + y * y),
            ],
        ];
        let (mut uu, mut uv, mut vv) = (0f32, 0f32, 0f32);
        for (axis, log) in axes.into_iter().zip(splats.scale[i]) {
            let size = log.exp();
            let (u, v) = (dot(axis, ju) * size, dot(axis, jv) * size);
            uu += u * u;
            uv += u * v;
            vv += v * v;
        }
        let sharp = (uu * vv - uv * uv).max(0.0);
        uu += 0.1;
        vv += 0.1;
        let area = uu * vv - uv * uv;
        let [r, g, b, opacity] = splats.color[i].map(|v| v as f32 / 255.0);
        let alpha = (opacity * (sharp / area).sqrt()).min(0.999);
        if alpha < 1.0 / 255.0 {
            return None;
        }
        let reach = (2.0 * (255.0 * alpha).ln()).sqrt();
        Some(Self {
            depth,
            x: view.middle[0] + focal * qx,
            y: view.middle[1] - focal * qy,
            a: vv / area,
            b: uv / area,
            c: uu / area,
            reach: [reach * uu.sqrt(), reach * vv.sqrt()],
            alpha,
            color: [r, g, b],
        })
    }

    /// Calls `paint` for each pixel with its place in the picture and how much the splat covers it.
    pub fn cover(&self, w: usize, h: usize, mut paint: impl FnMut(usize, f32)) {
        let span = |middle: f32, reach: f32, most: usize| {
            let from = (middle - reach).floor().max(0.0) as usize;
            from..((middle + reach).ceil().max(0.0) as usize).min(most)
        };
        for row in span(self.y, self.reach[1], h) {
            // Up is positive in the covariance, rows count down.
            let v = self.y - (row as f32 + 0.5);
            for column in span(self.x, self.reach[0], w) {
                let u = column as f32 + 0.5 - self.x;
                let far = self.a * u * u - 2.0 * self.b * u * v + self.c * v * v;
                let alpha = self.alpha * (-0.5 * far).exp();
                if alpha >= 1.0 / 255.0 {
                    paint(row * w + column, alpha);
                }
            }
        }
    }
}

/// Looks at the open box from outside.
struct Camera {
    eye: Vec3,
    right: Vec3,
    up: Vec3,
    forward: Vec3,
    focal: f32,
    low: Vec3,
    high: Vec3,
}

impl Camera {
    fn new(bounds: Bounds, size: usize) -> Self {
        let (sin, cos) = YAW.sin_cos();
        let (dip, level) = PITCH.sin_cos();
        let forward = [sin * level, dip, -cos * level];
        let right = [cos, 0.0, sin];
        let up = [-sin * dip, level, cos * dip];

        // Close enough that the open box fills the picture. Its corners are mostly empty and may be cut off.
        let (low, high) = (bounds.low, [bounds.high[0], bounds.cut, bounds.high[2]]);
        let middle: Vec3 = [0, 1, 2].map(|i| (low[i] + high[i]) / 2.0);
        let half = (FIELD / 2.0).tan();
        let mut distance = 0f32;
        for corner in 0..8 {
            let p: Vec3 = [0, 1, 2].map(|i| {
                if corner >> i & 1 == 0 {
                    low[i]
                } else {
                    high[i]
                }
            });
            let d = sub(p, middle);
            let side = dot(d, right).abs().max(dot(d, up).abs());
            distance = distance.max(side / half - dot(d, forward));
        }
        distance *= 0.9;
        Self {
            eye: [0, 1, 2].map(|i| middle[i] - forward[i] * distance),
            right,
            up,
            forward,
            focal: size as f32 / 2.0 / half,
            low: low.map(|v| v - MARGIN),
            high: [high[0] + MARGIN, bounds.cut, high[2] + MARGIN],
        }
    }

    fn shows(&self, p: Vec3) -> bool {
        (0..3).all(|k| p[k] >= self.low[k] && p[k] <= self.high[k])
    }
}

/// RGBA, transparent around the room.
pub fn draw(scene: &Scene) -> Vec<u8> {
    let splats = &scene.splats;
    let camera = Camera::new(scene.bounds, SIZE);
    let view = View {
        eye: camera.eye,
        right: camera.right,
        up: camera.up,
        forward: camera.forward,
        focal: camera.focal,
        middle: [SIZE as f32 / 2.0; 2],
    };

    let mut blobs: Vec<Blob> = Vec::new();
    for i in 0..splats.position.len() {
        let p = splats.position[i];
        if !scene.shown_outside(i) || !camera.shows(p) {
            continue;
        }
        blobs.extend(Blob::new(splats, i, &view));
    }
    blobs.sort_by(|a, b| b.depth.total_cmp(&a.depth));

    let mut picture = vec![[0f32; 4]; SIZE * SIZE];
    for blob in &blobs {
        blob.cover(SIZE, SIZE, |at, alpha| {
            let pixel = &mut picture[at];
            for (light, new) in pixel.iter_mut().zip(blob.color) {
                *light = *light * (1.0 - alpha) + new * alpha;
            }
            pixel[3] = pixel[3] * (1.0 - alpha) + alpha;
        });
    }
    picture
        .into_iter()
        .flat_map(|[r, g, b, a]| {
            let light = |v: f32| (v / a.max(1e-3) * 255.0).round().min(255.0) as u8;
            [light(r), light(g), light(b), (a * 255.0).round() as u8]
        })
        .collect()
}

/// The same view of the surface. Its back is invisible, so walls towards the viewer open up.
fn draw_surface(scene: &Scene, surface: &Surface) -> Result<Vec<u8>, String> {
    // Drawn larger and then averaged, otherwise edges flicker.
    const FINE: usize = 3;
    let size = SIZE * FINE;
    let camera = Camera::new(scene.bounds, size);
    let texture = image::load_from_memory(&surface.jpeg)
        .map_err(|e| e.to_string())?
        .into_rgb8();
    let places: Vec<Option<Vec3>> = surface
        .position
        .iter()
        .map(|&p| {
            let d = sub(p, camera.eye);
            let depth = dot(d, camera.forward);
            let s = camera.focal / depth;
            let half = size as f32 / 2.0;
            (camera.shows(p) && depth > 0.1).then(|| {
                [
                    half + s * dot(d, camera.right),
                    half - s * dot(d, camera.up),
                    depth,
                ]
            })
        })
        .collect();
    let mut nearest = vec![f32::MAX; size * size];
    let mut picture = vec![[0u8; 4]; size * size];
    for (q, quad) in surface.quads.iter().enumerate() {
        let corners = quad.map(|i| places[i as usize]);
        let [Some(a), Some(b), Some(c), Some(d)] = corners else {
            continue;
        };
        for (triangle, numbers) in [([a, b, c], [0, 1, 2]), ([a, c, d], [0, 2, 3])] {
            if !is_front(triangle) {
                continue;
            }
            let colors = numbers.map(|k| surface.texel(q, k));
            fill(triangle, size, size, |x, y, share, depth| {
                let at = y * size + x;
                if depth >= nearest[at] {
                    return;
                }
                nearest[at] = depth;
                let along = |k: usize| (0..3).map(|i| share[i] * colors[i][k]).sum::<f32>() as u32;
                let [r, g, b] = texture.get_pixel(along(0), along(1)).0;
                picture[at] = [r, g, b, 255];
            });
        }
    }
    let mut out = Vec::with_capacity(SIZE * SIZE * 4);
    for i in 0..SIZE * SIZE {
        let (x, y) = (i % SIZE * FINE, i / SIZE * FINE);
        let mut sum = [0u32; 4];
        for k in 0..FINE * FINE {
            let pixel = picture[(y + k / FINE) * size + x + k % FINE];
            (0..4).for_each(|c| sum[c] += pixel[c] as u32);
        }
        let solid = (sum[3] / 255).max(1);
        out.extend([sum[0] / solid, sum[1] / solid, sum[2] / solid].map(|v| v as u8));
        out.push((sum[3] / (FINE * FINE) as u32) as u8);
    }
    Ok(out)
}

pub fn png(scene: &Scene, surface: Option<&Surface>) -> Result<Vec<u8>, String> {
    let pixels = match surface {
        Some(surface) => draw_surface(scene, surface)?,
        None => draw(scene),
    };
    let mut out = Vec::new();
    let mut encoder = png::Encoder::new(&mut out, SIZE as u32, SIZE as u32);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder.write_header().map_err(|e| e.to_string())?;
    writer
        .write_image_data(&pixels)
        .map_err(|e| e.to_string())?;
    writer.finish().map_err(|e| e.to_string())?;
    Ok(out)
}
