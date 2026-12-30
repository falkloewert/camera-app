//! Turns a raw room capture into a splat file. One run per process: the Android service that calls this lives in its
//! own process, and ending that process is how a run is cancelled and how all GPU memory comes back.

use brush_process::config::TrainStreamConfig;
use brush_process::message::{ProcessMessage, TrainMessage};
use brush_process::{DataSource, burn_init_setup, create_process_with_device};
use clap::Parser;
use room_sfm::io_fmt::{Camera, load_dataset};
use std::fs;
use std::io::{BufWriter, Write};
use std::path::Path;
use std::sync::atomic::{AtomicU32, Ordering::Relaxed};
use tokio_stream::StreamExt;

pub const ALIGNING: u32 = 1;
pub const PREPARING: u32 = 2;
pub const TRAINING: u32 = 3;
pub const SAVING: u32 = 4;

/// Single source of truth for Brush presets shared by phone JNI and PC worker.
/// `FULL` is what the phone manages itself, `MEDIUM` and `MAXIMUM` are for a computer. Measured in
/// `docs/forschung/raumscan.md`. The phone's viewer opens one million splats at most.
pub fn preset_args(name: &str) -> Result<Vec<String>, String> {
    let specific = match name {
        "PREVIEW" => {
            "--max-scene-batch-cache-size 512MiB --max-resolution 640 --growth-stop-iter 400 --max-splats 60000 --refine-every 50 --sh-degree 0 --total-train-iters 500"
        }
        "FULL" => {
            "--max-scene-batch-cache-size 512MiB --max-resolution 1280 --growth-stop-iter 3400 --max-splats 250000 --refine-every 100 --sh-degree 3 --total-train-iters 4500"
        }
        "MEDIUM" => {
            "--max-scene-batch-cache-size 1500MiB --max-resolution 1920 --growth-stop-iter 10000 --max-splats 250000 --refine-every 150 --sh-degree 3 --total-train-iters 15000"
        }
        "MAXIMUM" => {
            "--max-scene-batch-cache-size 1500MiB --max-resolution 1920 --growth-stop-iter 15000 --max-splats 1000000 --refine-every 200 --sh-degree 3 --total-train-iters 30000"
        }
        other => return Err(format!("unknown preset: {other}")),
    };
    let shared = "--render-mode mip --ssim-weight 0.25";
    Ok(specific
        .split_whitespace()
        .chain(shared.split_whitespace())
        .map(String::from)
        .collect())
}

/// Read by the service while [`develop`] blocks another thread.
pub struct Progress {
    pub stage: AtomicU32,
    pub step: AtomicU32,
    pub splats: AtomicU32,
}

pub static PROGRESS: Progress = Progress {
    stage: AtomicU32::new(0),
    step: AtomicU32::new(0),
    splats: AtomicU32::new(0),
};

/// `capture` is the raw package, `work` an empty folder for intermediate files, `preset` Brush's own command line
/// options. The finished file appears at `output` in one step.
pub fn develop(
    capture: &Path,
    work: &Path,
    output: &Path,
    preset: &[String],
) -> Result<String, String> {
    PROGRESS.stage.store(ALIGNING, Relaxed);
    let refined = work.join("refined");
    let report = room_sfm::refine_capture_package(capture, &refined)?;
    let summary = format!(
        "frames={} pairs={} landmarks={} reprojPx={:.2}->{:.2} posCm={:.2} k1={:.4} sfmSeconds={:.1}",
        report.frames,
        report.verified_pairs,
        report.landmarks,
        report.before_median_px,
        report.after_median_px,
        report.pos_correction_median_cm,
        report.k1,
        report.elapsed_secs
    );
    log::info!("{summary}");

    PROGRESS.stage.store(PREPARING, Relaxed);
    let export = work.join("export");
    let resolved = if preset.len() == 1 && !preset[0].starts_with('-') {
        preset_args(&preset[0])?
    } else {
        preset.to_vec()
    };
    let config = TrainStreamConfig::try_parse_from(
        ["brush"]
            .into_iter()
            .map(String::from)
            .chain(resolved.into_iter()),
    )
    .map_err(|e| e.to_string())?;
    train(&refined, &export, config)?;

    PROGRESS.stage.store(SAVING, Relaxed);
    let (_, cameras) = load_dataset(&refined)?;
    publish(
        &export.join("scene.ply"),
        output,
        &start_view(&cameras).ok_or("no cameras")?,
    )
    .map_err(|e| format!("saving: {e}"))?;
    Ok(summary)
}

fn train(dataset: &Path, export: &Path, mut config: TrainStreamConfig) -> Result<(), String> {
    config.process_config.export_path = export.to_string_lossy().into_owned();
    config.process_config.export_name = "scene.ply".into();
    // Only the final state is written, the last step always exports.
    config.process_config.export_every = u32::MAX;
    let source = DataSource::Path(dataset.to_string_lossy().into_owned());
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .map_err(|e| e.to_string())?;
    let mut last_warning = String::new();
    runtime.block_on(async {
        let device = burn_init_setup().await;
        let mut process = create_process_with_device(source, device, async move |_| Some(config));
        while let Some(message) = process.stream.next().await {
            match message.map_err(|e| format!("{e:#}"))? {
                ProcessMessage::TrainMessage(TrainMessage::TrainStep { iter, .. }) => {
                    PROGRESS.stage.store(TRAINING, Relaxed);
                    PROGRESS.step.store(iter, Relaxed);
                }
                ProcessMessage::SplatsUpdated { num_splats, .. } => {
                    PROGRESS.splats.store(num_splats, Relaxed);
                }
                ProcessMessage::Warning { error } => {
                    last_warning = format!("{error:#}");
                    log::warn!("{last_warning}");
                }
                _ => {}
            }
        }
        Ok::<(), String>(())
    })?;
    // Brush reports a failed export only as a warning.
    if export.join("scene.ply").exists() {
        Ok(())
    } else {
        Err(format!("no result, last warning: {last_warning}"))
    }
}

/// Where the viewer begins: a level view from the middle of the walk. Position and direction in ARCore's
/// gravity-aligned space, metres, Y up.
fn start_view(cameras: &[Camera]) -> Option<[f64; 6]> {
    let middle = |axis: usize| {
        let mut values: Vec<f64> = cameras.iter().map(|c| c.eye()[axis]).collect();
        values.sort_by(f64::total_cmp);
        values[values.len() / 2]
    };
    let centre = (!cameras.is_empty()).then(|| [middle(0), middle(1), middle(2)])?;
    let cost = |c: &Camera| c.eye().distance(centre.into()) + 2.0 * c.forward().y.abs();
    let best = cameras.iter().min_by(|a, b| cost(a).total_cmp(&cost(b)))?;
    let (eye, forward) = (best.eye(), best.forward());
    Some([eye.x, eye.y, eye.z, forward.x, forward.y, forward.z])
}

/// Completes Brush's header and moves the file into place. Brush guesses the vertical axis from how the phone was held,
/// which is wrong for portrait photos. ARCore measured gravity, so it is always Y.
fn publish(from: &Path, to: &Path, view: &[f64; 6]) -> std::io::Result<()> {
    let ply = fs::read(from)?;
    let marker = b"end_header\n";
    let body = ply
        .windows(marker.len())
        .position(|w| w == marker)
        .ok_or_else(|| std::io::Error::other("unexpected PLY header"))?;
    let partial = to.with_extension("part");
    let mut out = BufWriter::new(fs::File::create(&partial)?);
    for line in String::from_utf8_lossy(&ply[..body]).lines() {
        if line.starts_with("comment Vertical axis") {
            let values: Vec<String> = view.iter().map(|v| format!("{v:.5}")).collect();
            writeln!(out, "comment Vertical axis: 0 1 0")?;
            writeln!(out, "comment Room scan start {}", values.join(" "))?;
        } else {
            writeln!(out, "{line}")?;
        }
    }
    out.write_all(&ply[body..])?;
    out.into_inner()
        .map_err(std::io::Error::other)?
        .sync_all()?;
    fs::rename(partial, to)
}

mod android {
    use super::*;
    use jni::JNIEnv;
    use jni::objects::{JClass, JObjectArray, JString};
    use jni::sys::{jlong, jlongArray, jstring};
    use std::ptr::null_mut;

    fn run(
        env: &mut JNIEnv,
        capture: &JString,
        work: &JString,
        output: &JString,
        preset: &JObjectArray,
    ) -> Result<String, String> {
        let mut text = |s: &JString| -> Result<String, String> {
            env.get_string(s).map(Into::into).map_err(|e| e.to_string())
        };
        let (capture, work, output) = (text(capture)?, text(work)?, text(output)?);
        let count = env.get_array_length(preset).map_err(|e| e.to_string())?;
        let mut args = Vec::new();
        for i in 0..count {
            let item = env
                .get_object_array_element(preset, i)
                .map_err(|e| e.to_string())?;
            args.push(
                env.get_string(&JString::from(item))
                    .map_err(|e| e.to_string())?
                    .into(),
            );
        }
        develop(
            Path::new(&capture),
            Path::new(&work),
            Path::new(&output),
            &args,
        )
    }

    /// Blocks until done. "ok …" with a summary or "error …" with the reason.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_de_falkloewert_cameraapp_scan_RoomDevelop_develop(
        mut env: JNIEnv,
        _class: JClass,
        capture: JString,
        work: JString,
        output: JString,
        preset: JObjectArray,
    ) -> jstring {
        #[cfg(target_os = "android")]
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("RoomDevelop"),
        );
        // A panic must not unwind into the JVM.
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            run(&mut env, &capture, &work, &output, &preset)
        }))
        .unwrap_or_else(|panic| {
            let reason = panic
                .downcast_ref::<String>()
                .cloned()
                .or_else(|| panic.downcast_ref::<&str>().map(|s| (*s).to_owned()));
            Err(format!("panic: {}", reason.unwrap_or_default()))
        });
        let text = match result {
            Ok(summary) => format!("ok {summary}"),
            Err(reason) => format!("error {reason}"),
        };
        env.new_string(text).map_or(null_mut(), |s| s.into_raw())
    }

    /// Stage, training step, splat count.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_de_falkloewert_cameraapp_scan_RoomDevelop_progress(
        env: JNIEnv,
        _class: JClass,
    ) -> jlongArray {
        let values = [&PROGRESS.stage, &PROGRESS.step, &PROGRESS.splats]
            .map(|v| jlong::from(v.load(Relaxed)));
        let Ok(array) = env.new_long_array(3) else {
            return null_mut();
        };
        if env.set_long_array_region(&array, 0, &values).is_err() {
            return null_mut();
        }
        array.into_raw()
    }
}
