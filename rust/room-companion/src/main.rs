use qrcode::render::unicode;
use qrcode::QrCode;
use room_companion::auth::{load_or_create_tls, AuthStore};
use room_companion::jobs::{JobManager, DEFAULT_JOB_TIMEOUT_SECS, DEFAULT_MIN_FREE_BYTES};
use room_companion::net::{build_pairing_uri, discover_local_hosts, host_display_name};
use room_companion::server::{start_server, ServerContext};
use room_companion::viewer::start_viewer;
use room_companion::web::{start_web, WebContext};
use std::collections::HashMap;
use std::env;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

const DEFAULT_PORT: u16 = 7420;
const DEFAULT_WEB_PORT: u16 = 7421;

fn default_data_dir() -> PathBuf {
    if let Ok(d) = env::var("ROOM_COMPANION_DIR") {
        return PathBuf::from(d);
    }
    if let Ok(xdg) = env::var("XDG_CONFIG_HOME") {
        return PathBuf::from(xdg).join("room-companion");
    }
    if let Ok(appdata) = env::var("APPDATA") {
        return PathBuf::from(appdata).join("room-companion");
    }
    let home = env::var("HOME").unwrap_or_else(|_| ".".to_string());
    PathBuf::from(home).join(".config").join("room-companion")
}

/// Rooms and running jobs take gigabytes, so they stay out of the configuration folder unless one is chosen.
fn default_storage_dir() -> PathBuf {
    if let Ok(d) = env::var("ROOM_COMPANION_DIR") {
        return PathBuf::from(d);
    }
    if let Ok(xdg) = env::var("XDG_DATA_HOME") {
        return PathBuf::from(xdg).join("room-companion");
    }
    if let Ok(local) = env::var("LOCALAPPDATA") {
        return PathBuf::from(local).join("room-companion");
    }
    let home = env::var("HOME").unwrap_or_else(|_| ".".to_string());
    PathBuf::from(home).join(".local/share/room-companion")
}

fn default_worker_bin() -> PathBuf {
    if let Ok(w) = env::var("ROOM_DEVELOP_WORKER") {
        return PathBuf::from(w);
    }
    let exe_name = if cfg!(windows) {
        "room-develop-worker.exe"
    } else {
        "room-develop-worker"
    };
    if let Ok(exe) = env::current_exe() {
        if let Some(dir) = exe.parent() {
            let sibling = dir.join(exe_name);
            if sibling.exists() {
                return sibling;
            }
        }
    }
    PathBuf::from(exe_name)
}

fn parse_flag(args: &[String], flag: &str) -> Option<String> {
    args.windows(2).find(|w| w[0] == flag).map(|w| w[1].clone())
}

fn parse_all_flags(args: &[String], flag: &str) -> Vec<String> {
    args.windows(2)
        .filter(|w| w[0] == flag)
        .map(|w| w[1].clone())
        .collect()
}

fn print_usage() {
    eprintln!(
        "room-companion — develop and view 3D room scans on your computer\n\n\
         Commands:\n  \
           serve  [--port 7420] [--web-port 7421] [--bind 0.0.0.0] [--worker <path>] [--data-dir <dir>]\n  \
           pair   [--port 7420] [--host <ip> ...] [--data-dir <dir>]\n  \
           forget [--data-dir <dir>]\n  \
           view   <Room-...-3d.ply>"
    );
}

fn main() {
    let args: Vec<String> = env::args().collect();
    let Some(cmd) = args.get(1).map(String::as_str) else {
        print_usage();
        std::process::exit(2);
    };
    let rest = &args[2..];
    let data_dir = parse_flag(rest, "--data-dir")
        .map(PathBuf::from)
        .unwrap_or_else(default_data_dir);
    let port: u16 = parse_flag(rest, "--port")
        .and_then(|v| v.parse().ok())
        .unwrap_or(DEFAULT_PORT);

    match cmd {
        "serve" => run_serve(&data_dir, port, rest),
        "pair" => run_pair(&data_dir, port, rest),
        "forget" => run_forget(&data_dir),
        "view" => {
            let Some(ply) = rest.first() else {
                eprintln!("Usage: room-companion view <file.ply>");
                std::process::exit(2);
            };
            run_view(Path::new(ply));
        }
        _ => {
            print_usage();
            std::process::exit(2);
        }
    }
}

fn run_serve(data_dir: &Path, port: u16, rest: &[String]) {
    let bind_ip = parse_flag(rest, "--bind").unwrap_or_else(|| "0.0.0.0".to_string());
    let worker = parse_flag(rest, "--worker")
        .map(PathBuf::from)
        .unwrap_or_else(default_worker_bin);
    let tls = load_or_create_tls(data_dir).unwrap_or_else(|e| {
        eprintln!("TLS setup failed: {e}");
        std::process::exit(1);
    });
    let auth = AuthStore::new(data_dir.to_path_buf());
    let storage_dir = parse_flag(rest, "--data-dir")
        .map(PathBuf::from)
        .unwrap_or_else(default_storage_dir);
    let jobs = JobManager::new(
        &storage_dir,
        worker.clone(),
        vec![],
        DEFAULT_MIN_FREE_BYTES,
        Duration::from_secs(DEFAULT_JOB_TIMEOUT_SECS),
    )
    .unwrap_or_else(|e| {
        eprintln!("Job manager setup failed: {e}");
        std::process::exit(1);
    });
    let name = host_display_name();
    let paired_count = auth.paired_count();
    let ctx = Arc::new(ServerContext {
        display_name: name.clone(),
        auth,
        jobs,
        tmp_dir: data_dir.join("tmp"),
        last_seen: Mutex::new(HashMap::new()),
        uploads: Mutex::new(Vec::new()),
    });
    let bind_addr = format!("{bind_ip}:{port}");
    let handle = start_server(&bind_addr, tls, Arc::clone(&ctx)).unwrap_or_else(|e| {
        eprintln!("Server failed to start: {e}");
        std::process::exit(1);
    });
    println!(
        "room-companion listening on {} (name: {}, worker: {}, paired devices: {})",
        handle.local_addr,
        name,
        worker.display(),
        paired_count
    );
    println!("TLS SHA-256: {}", handle.cert_fingerprint_hex);
    println!("Rooms are kept in {}", storage_dir.join("rooms").display());
    let web_port: u16 = parse_flag(rest, "--web-port")
        .and_then(|v| v.parse().ok())
        .unwrap_or(DEFAULT_WEB_PORT);
    // Phones can still develop when the page cannot start, for example because its port is taken.
    let web = start_web(
        web_port,
        WebContext {
            server: ctx,
            phone_port: handle.local_addr.port(),
            cert_fingerprint_hex: handle.cert_fingerprint_hex.clone(),
        },
    );
    match &web {
        Ok(w) => println!("Pair phones and view rooms: {}", w.url()),
        Err(e) => eprintln!("Browser page not available: {e}"),
    }
    loop {
        thread::sleep(Duration::from_secs(3600));
    }
}

fn run_pair(data_dir: &Path, port: u16, rest: &[String]) {
    let tls = load_or_create_tls(data_dir).unwrap_or_else(|e| {
        eprintln!("TLS setup failed: {e}");
        std::process::exit(1);
    });
    let auth = AuthStore::new(data_dir.to_path_buf());
    let (code, _) = auth.create_pair_code().unwrap_or_else(|e| {
        eprintln!("Could not create pairing code: {e}");
        std::process::exit(1);
    });
    let explicit_hosts = parse_all_flags(rest, "--host");
    let hosts = if explicit_hosts.is_empty() {
        discover_local_hosts()
    } else {
        explicit_hosts
    };
    let name = host_display_name();
    let uri = build_pairing_uri(&hosts, port, &tls.cert_fingerprint_hex, &code, &name);

    if let Ok(qr) = QrCode::with_error_correction_level(uri.as_bytes(), qrcode::EcLevel::L) {
        let rendered = qr
            .render::<unicode::Dense1x2>()
            .dark_color(unicode::Dense1x2::Light)
            .light_color(unicode::Dense1x2::Dark)
            .quiet_zone(true)
            .build();
        println!("{rendered}");
    }
    println!("Pairing link (valid 5 minutes, single use):");
    println!("{uri}");
}

fn run_forget(data_dir: &Path) {
    let auth = AuthStore::new(data_dir.to_path_buf());
    match auth.forget_all() {
        Ok(n) => println!("Removed {n} paired device(s)."),
        Err(e) => {
            eprintln!("Failed: {e}");
            std::process::exit(1);
        }
    }
}

fn run_view(ply: &Path) {
    let handle = start_viewer(ply).unwrap_or_else(|e| {
        eprintln!("Could not open viewer: {e}");
        std::process::exit(1);
    });
    println!("3D viewer ready (press Ctrl+C to stop):");
    println!("{}", handle.url());
    loop {
        thread::sleep(Duration::from_secs(3600));
    }
}
