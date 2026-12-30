//! Standalone worker process invoked by `room-companion` to run one room development job.
//!
//! Reads stdin until EOF on a watcher thread and exits immediately when the parent closes the pipe
//! or crashes, so no orphaned GPU job can remain running. Progress is streamed as JSON lines on stdout.

use room_develop::{PROGRESS, develop, preset_args};
use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::atomic::Ordering::Relaxed;
use std::thread;
use std::time::Duration;

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

fn emit(line: &str) {
    let mut out = io::stdout().lock();
    let _ = writeln!(out, "{line}");
    let _ = out.flush();
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 4 || args.len() > 5 {
        eprintln!(
            "Usage: {} <capture_dir> <work_dir> <output_ply> [PREVIEW|FULL|MEDIUM|MAXIMUM]",
            args.first()
                .map(String::as_str)
                .unwrap_or("room-develop-worker")
        );
        std::process::exit(2);
    }
    let capture = Path::new(&args[1]);
    let work = Path::new(&args[2]);
    let output = Path::new(&args[3]);
    let preset = args.get(4).cloned().unwrap_or_else(|| "FULL".to_string());

    let settings = match preset_args(&preset) {
        Ok(settings) => settings,
        Err(err) => {
            eprintln!("{err}");
            std::process::exit(2);
        }
    };

    // Exit immediately if parent process dies or closes stdin.
    thread::spawn(|| {
        let mut buf = [0u8; 64];
        let mut stdin = io::stdin().lock();
        while let Ok(n) = stdin.read(&mut buf) {
            if n == 0 {
                break;
            }
        }
        std::process::exit(1);
    });

    if let Some(at) = settings.iter().position(|a| a == "--total-train-iters") {
        emit(&format!("{{\"total_steps\":{}}}", settings[at + 1]));
    }

    // Stream progress updates to stdout every 500 ms.
    thread::spawn(|| {
        let mut last = (u32::MAX, u32::MAX, u32::MAX);
        loop {
            let cur = (
                PROGRESS.stage.load(Relaxed),
                PROGRESS.step.load(Relaxed),
                PROGRESS.splats.load(Relaxed),
            );
            if cur != last && cur.0 > 0 {
                last = cur;
                emit(&format!(
                    "{{\"stage\":{},\"step\":{},\"splats\":{}}}",
                    cur.0, cur.1, cur.2
                ));
            }
            thread::sleep(Duration::from_millis(500));
        }
    });

    match develop(capture, work, output, &settings) {
        Ok(summary) => {
            let splats = PROGRESS.splats.load(Relaxed);
            emit(&format!(
                "{{\"done\":true,\"splats\":{},\"summary\":\"{}\"}}",
                splats,
                json_escape(&summary)
            ));
        }
        Err(err) => {
            emit(&format!(
                "{{\"done\":false,\"error\":\"{}\"}}",
                json_escape(&err)
            ));
            std::process::exit(1);
        }
    }
}
