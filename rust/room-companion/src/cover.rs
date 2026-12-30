//! Draws the picture of a scan for the list: the room from outside, cut open. Same math as the shader in `viewer.html`.

use crate::scan::{dot, sub, Scene, Vec3};

pub const SIZE: usize = 640;
/// Direction from which the 3D page shows the room first.
const YAW: f32 = 0.6;
const PITCH: f32 = -1.1;
const FIELD: f32 = 0.8;
/// How far the box reaches around the room, as in the 3D page.
const MARGIN: f32 = 0.3;

struct Blob {
    depth: f32,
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

/// RGBA, transparent around the room.
pub fn draw(scene: &Scene) -> Vec<u8> {
    let (splats, bounds) = (&scene.splats, scene.bounds);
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
    let eye: Vec3 = [0, 1, 2].map(|i| middle[i] - forward[i] * distance);
    let focal = SIZE as f32 / 2.0 / half;

    let mut blobs: Vec<Blob> = Vec::new();
    for i in 0..splats.position.len() {
        let p = splats.position[i];
        let kept = scene.shown_outside(i)
            && p[1] <= bounds.cut
            && (0..3).all(|k| p[k] >= low[k] - MARGIN && p[k] <= bounds.high[k] + MARGIN);
        if !kept {
            continue;
        }
        let d = sub(p, eye);
        let depth = dot(d, forward);
        if depth < 0.1 {
            continue;
        }
        let (qx, qy) = (dot(d, right) / depth, dot(d, up) / depth);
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
            continue;
        }
        let reach = (2.0 * (255.0 * alpha).ln()).sqrt();
        blobs.push(Blob {
            depth,
            x: SIZE as f32 / 2.0 + focal * qx,
            y: SIZE as f32 / 2.0 - focal * qy,
            a: vv / area,
            b: uv / area,
            c: uu / area,
            reach: [reach * uu.sqrt(), reach * vv.sqrt()],
            alpha,
            color: [r, g, b],
        });
    }
    blobs.sort_by(|a, b| b.depth.total_cmp(&a.depth));

    let mut picture = vec![[0f32; 4]; SIZE * SIZE];
    let span = |middle: f32, reach: f32| {
        let from = (middle - reach).floor().max(0.0) as usize;
        from..((middle + reach).ceil().max(0.0) as usize).min(SIZE)
    };
    for blob in &blobs {
        for row in span(blob.y, blob.reach[1]) {
            // Up is positive in the covariance, rows count down.
            let v = blob.y - (row as f32 + 0.5);
            for column in span(blob.x, blob.reach[0]) {
                let u = column as f32 + 0.5 - blob.x;
                let far = blob.a * u * u - 2.0 * blob.b * u * v + blob.c * v * v;
                let alpha = blob.alpha * (-0.5 * far).exp();
                if alpha < 1.0 / 255.0 {
                    continue;
                }
                let pixel = &mut picture[row * SIZE + column];
                for (light, new) in pixel.iter_mut().zip(blob.color) {
                    *light = *light * (1.0 - alpha) + new * alpha;
                }
                pixel[3] = pixel[3] * (1.0 - alpha) + alpha;
            }
        }
    }
    picture
        .into_iter()
        .flat_map(|[r, g, b, a]| {
            let light = |v: f32| (v / a.max(1e-3) * 255.0).round().min(255.0) as u8;
            [light(r), light(g), light(b), (a * 255.0).round() as u8]
        })
        .collect()
}

pub fn png(scene: &Scene) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let mut encoder = png::Encoder::new(&mut out, SIZE as u32, SIZE as u32);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder.write_header().map_err(|e| e.to_string())?;
    writer
        .write_image_data(&draw(scene))
        .map_err(|e| e.to_string())?;
    writer.finish().map_err(|e| e.to_string())?;
    Ok(out)
}
