use crate::ba::solve_cholesky;
use crate::features::ImageFeatures;
use crate::matching::PairMatches;
use image::RgbImage;

/// Per-camera linear-light RGB gain factors computed to equalize exposure & mild white-balance
/// shifts across overlapping camera views.
#[derive(Debug, Clone, Copy)]
pub struct ExposureGain {
    pub r: f32,
    pub g: f32,
    pub b: f32,
}

impl Default for ExposureGain {
    fn default() -> Self {
        Self {
            r: 1.0,
            g: 1.0,
            b: 1.0,
        }
    }
}

#[inline]
pub fn srgb_to_linear(v: u8) -> f32 {
    let x = v as f32 / 255.0;
    if x <= 0.04045 {
        x / 12.92
    } else {
        ((x + 0.055) / 1.055).powf(2.4)
    }
}

#[inline]
pub fn linear_to_srgb(v: f32) -> u8 {
    let x = v.clamp(0.0, 1.0);
    let s = if x <= 0.0031308 {
        12.92 * x
    } else {
        1.055 * x.powf(1.0 / 2.4) - 0.055
    };
    (s * 255.0).round().clamp(0.0, 255.0) as u8
}

/// Computes per-camera linear exposure gains from matched keypoint patch ratios.
/// Solves a global least-squares log-gain system anchored around zero mean (preserving overall
/// scene brightness) with strong luminance consistency and gentle per-channel WB damping.
pub fn estimate_exposure_gains(
    num_cams: usize,
    feats: &[ImageFeatures],
    pairs: &[PairMatches],
) -> Vec<ExposureGain> {
    if num_cams < 2 || pairs.is_empty() {
        return vec![ExposureGain::default(); num_cams];
    }

    // For each verified pair, compute robust median log(linear_j / linear_i) per channel.
    let mut edges: Vec<(usize, usize, [f64; 3], f64)> = Vec::new();
    for pm in pairs {
        let mut logs = [Vec::new(), Vec::new(), Vec::new()];
        for &(ka, kb) in &pm.matches {
            let ca = feats[pm.i].keypoints[ka].patch_rgb;
            let cb = feats[pm.j].keypoints[kb].patch_rgb;
            for ch in 0..3 {
                // Skip clipped highlights and crushed blacks where linear ratio is unreliable.
                if (0.015..=0.88).contains(&ca[ch]) && (0.015..=0.88).contains(&cb[ch]) {
                    logs[ch].push((cb[ch] as f64 / ca[ch] as f64).ln());
                }
            }
        }
        if logs[0].len() < 8 || logs[1].len() < 8 || logs[2].len() < 8 {
            continue;
        }
        let mut med = [0.0f64; 3];
        for ch in 0..3 {
            logs[ch].sort_by(f64::total_cmp);
            med[ch] = logs[ch][logs[ch].len() / 2];
        }
        let weight = (logs[1].len() as f64).sqrt().min(12.0);
        edges.push((pm.i, pm.j, med, weight));
    }
    if edges.is_empty() {
        return vec![ExposureGain::default(); num_cams];
    }

    // Solve log-gain g_i such that (g_i + log(I_i)) ~= (g_j + log(I_j)) => g_i - g_j ~= log(I_j / I_i).
    // Regularize gently toward 0 (keeps overall brightness & prevents drift on disconnected frames).
    let solve_channel = |ch: usize| -> Vec<f64> {
        let mut a = vec![0.0f64; num_cams * num_cams];
        let mut b = vec![0.0f64; num_cams];
        let reg = 0.08;
        for i in 0..num_cams {
            a[i * num_cams + i] += reg;
        }
        for &(i, j, med, w) in &edges {
            let d = med[ch];
            a[i * num_cams + i] += w;
            a[j * num_cams + j] += w;
            a[i * num_cams + j] -= w;
            a[j * num_cams + i] -= w;
            b[i] += w * d;
            b[j] -= w * d;
        }
        let mut sol = solve_cholesky(&mut a, &b, num_cams).unwrap_or_else(|| vec![0.0; num_cams]);
        let mean = sol.iter().sum::<f64>() / num_cams as f64;
        for v in &mut sol {
            *v -= mean;
        }
        sol
    };

    let gr = solve_channel(0);
    let gg = solve_channel(1);
    let gb = solve_channel(2);

    // Blend channel gains slightly toward luminance gain to avoid artificial color casts while
    // still removing real WB/exposure flicker.
    (0..num_cams)
        .map(|i| {
            let lum = 0.2126 * gr[i] + 0.7152 * gg[i] + 0.0722 * gb[i];
            let blend = |c: f64| -> f32 { (0.65 * lum + 0.35 * c).exp().clamp(0.65, 1.55) as f32 };
            ExposureGain {
                r: blend(gr[i]),
                g: blend(gg[i]),
                b: blend(gb[i]),
            }
        })
        .collect()
}

/// Applies linear-light exposure gain with soft highlight roll-off to avoid harsh clipping.
pub fn apply_exposure_gain(img: &mut RgbImage, gain: ExposureGain) {
    if (gain.r - 1.0).abs() < 0.015 && (gain.g - 1.0).abs() < 0.015 && (gain.b - 1.0).abs() < 0.015
    {
        return;
    }
    let lut = |g: f32| -> [u8; 256] {
        let mut table = [0u8; 256];
        for (i, slot) in table.iter_mut().enumerate() {
            let lin = srgb_to_linear(i as u8) * g;
            // Soft knee above 0.85 so bright lamps stay smooth instead of clipping flat.
            let mapped = if lin <= 0.85 {
                lin
            } else {
                0.85 + 0.15 * ((lin - 0.85) / (0.15 + (lin - 0.85)))
            };
            *slot = linear_to_srgb(mapped);
        }
        table
    };
    let lr = lut(gain.r);
    let lg = lut(gain.g);
    let lb = lut(gain.b);
    for p in img.pixels_mut() {
        p[0] = lr[p[0] as usize];
        p[1] = lg[p[1] as usize];
        p[2] = lb[p[2] as usize];
    }
}
