//! Stitches a list of photos: `cargo run --release --example stitch -- list.txt out.jpg [free|horizontal|vertical] [scale]`.
//!
//! One photo per line: `file yaw pitch roll hfov`, angles in degrees, file relative to the list.

use std::path::Path;
use std::time::Instant;

use panorama_stitcher::{CameraPose, PanoramaMode, StitchConfig, StitchSession};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [list, out, options @ ..] = &args[..] else {
        return Err("usage: stitch list.txt out.jpg [free|horizontal|vertical] [scale]".into());
    };
    let mode = match options.first().map(String::as_str) {
        None | Some("free") => PanoramaMode::Free,
        Some("horizontal") => PanoramaMode::Horizontal,
        Some("vertical") => PanoramaMode::Vertical,
        Some(other) => return Err(format!("unknown mode {other}").into()),
    };
    let mut session = StitchSession::new(StitchConfig {
        mode,
        output_scale: options.get(1).map_or(Ok(1.0), |s| s.parse())?,
        memory_budget_bytes: 640 << 20, // what the app allows on a Pixel
        enable_alignment: std::env::var_os("SENSOR_ONLY").is_none(),
        ..StitchConfig::default()
    });
    let dir = Path::new(list).parent().unwrap_or(Path::new("."));
    for line in std::fs::read_to_string(list)?.lines() {
        let mut words = line.split_whitespace();
        let file = words.next().ok_or("empty line")?;
        let n: Vec<f64> = words.map(str::parse).collect::<Result<_, _>>()?;
        let [yaw, pitch, roll, hfov] = n[..] else {
            return Err(format!("expected four angles: {line}").into());
        };
        session.add_frame_file(dir.join(file), CameraPose::new(yaw, pitch, roll), hfov);
    }
    let start = Instant::now();
    let mut last = (0.0f32, 0.0f32);
    let stats = session.stitch_to_jpeg_file(
        out,
        Some(&mut |done: f32| {
            let now = start.elapsed().as_secs_f32();
            if done <= 0.451 {
                eprintln!(
                    "  {:3.0} % after {now:.1} s (+{:.1})",
                    done * 100.0,
                    now - last.1
                );
                last = (done, now);
            }
        }),
    )?;
    println!(
        "{out}: {} photos, {}x{}, {:.1} s, {} pairs, moved up to {:.1} deg, {} MB",
        stats.input_frame_count,
        stats.output_width,
        stats.output_height,
        start.elapsed().as_secs_f32(),
        stats.alignment_pairs_matched,
        stats.max_pose_correction_deg,
        stats.peak_estimated_ram_bytes >> 20,
    );
    Ok(())
}
