//! The page for pairing phones and looking at developed scans. Reachable from this computer only.
//!
//! It has a fixed address and no login: any program running on this computer can use it. Other websites open in the
//! same browser cannot, see [`refused`].

use crate::archive::free_bytes;
use crate::auth::random_hex;
use crate::jobs::JobError;
use crate::net::{build_pairing_uri, discover_local_hosts};
use crate::scans::{Cover, Run, Scan, Variant};
use crate::server::{read_body_bytes, read_request_head, RequestHead, ServerContext};
use crate::viewer::{valid_host, viewer_page};
use qrcode::render::svg;
use qrcode::{EcLevel, QrCode};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::fs::{self, File};
use std::io::{self, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

const PAGE: &str = include_str!("web/index.html");
/// Roboto Flex, SIL Open Font License, see `roboto_flex_OFL.txt` in the repository.
const FONT: &[u8] = include_bytes!("../../../core-ui/src/main/res/font/roboto_flex.ttf");

pub struct WebContext {
    pub server: Arc<ServerContext>,
    /// Port and certificate that phones connect to, both part of the QR code.
    pub phone_port: u16,
    pub cert_fingerprint_hex: String,
}

pub struct WebHandle {
    pub local_addr: SocketAddr,
    shutdown: Arc<AtomicBool>,
    join: Option<thread::JoinHandle<()>>,
}

impl WebHandle {
    pub fn url(&self) -> String {
        format!("http://{}/", self.local_addr)
    }
}

impl Drop for WebHandle {
    fn drop(&mut self) {
        self.shutdown.store(true, Ordering::SeqCst);
        // Unblock accept()
        let _ = TcpStream::connect(self.local_addr);
        if let Some(j) = self.join.take() {
            let _ = j.join();
        }
    }
}

pub fn start_web(port: u16, ctx: WebContext) -> Result<WebHandle, String> {
    let listener =
        TcpListener::bind(("127.0.0.1", port)).map_err(|e| format!("port {port}: {e}"))?;
    let local_addr = listener.local_addr().map_err(|e| e.to_string())?;
    let shutdown = Arc::new(AtomicBool::new(false));
    let shutdown_bg = Arc::clone(&shutdown);
    let ctx = Arc::new(ctx);
    let join = thread::spawn(move || {
        for incoming in listener.incoming() {
            if shutdown_bg.load(Ordering::SeqCst) {
                break;
            }
            let Ok(stream) = incoming else { continue };
            let ctx = Arc::clone(&ctx);
            thread::spawn(move || {
                let _ = handle(stream, &ctx, local_addr.port());
            });
        }
    });
    Ok(WebHandle {
        local_addr,
        shutdown,
        join: Some(join),
    })
}

/// Keeps other websites out: they can send requests to 127.0.0.1, but not with our own address in `Host` and `Origin`.
fn refused(req: &RequestHead, port: u16) -> Option<&'static str> {
    let header = |name: &str| req.headers.get(name).map(String::as_str);
    let host = header("host").unwrap_or("");
    if !valid_host(host, port) {
        return Some("invalid host");
    }
    if req.method != "GET" {
        let own = format!("http://{host}");
        return (header("origin") != Some(&own)).then_some("invalid origin");
    }
    // A link to the page may come from anywhere. Everything else is loaded by the page itself. Other local servers
    // count as "same-site", so that is not enough.
    let opened = header("sec-fetch-mode") == Some("navigate")
        && header("sec-fetch-dest") == Some("document");
    match header("sec-fetch-site") {
        None | Some("same-origin" | "none") => None,
        Some(_) if opened => None,
        Some(_) => Some("cross-site request"),
    }
}

fn handle(mut stream: TcpStream, ctx: &WebContext, port: u16) -> io::Result<()> {
    stream.set_read_timeout(Some(Duration::from_secs(20)))?;
    stream.set_write_timeout(Some(Duration::from_secs(60)))?;
    let Some(req) = read_request_head(&mut stream)? else {
        return Ok(());
    };
    let out = &mut stream;
    if let Some(reason) = refused(&req, port) {
        return send_error(out, "403 Forbidden", reason);
    }
    // Legacy compatibility read path (#472): old /rooms/, /room/ and /api/rooms/ URLs map here.
    let path = crate::legacy::web_path(&req.path);
    let jobs = &ctx.server.jobs;
    let parts: Vec<&str> = path.trim_matches('/').split('/').collect();
    // Resolve the unqualified URLs of old bookmarks to the highest available quality.
    let mut segments = parts.clone();
    if let ["scans", stamp, file @ ("scan.ply" | "scan.bin" | "mesh.bin" | "mesh.glb")] =
        parts.as_slice()
    {
        if let Some(preset) = jobs.scans().best(stamp) {
            segments = vec!["scans", stamp, preset, file]
        }
    }
    match (req.method.as_str(), segments.as_slice()) {
        ("GET", [""]) => send(out, "text/html; charset=utf-8", "no-store", PAGE.as_bytes()),
        ("GET", ["font.ttf"]) => send(out, "font/ttf", "max-age=604800", FONT),
        ("GET", ["scan", stamp]) if jobs.scans().ply(stamp).is_some() => {
            let Some(preset) = jobs.scans().best(stamp) else {
                return send_error(out, "404 Not Found", "unknown scan");
            };
            let page = viewer_page(&format!("/scans/{stamp}/{preset}/scan.bin"), "/");
            send(out, "text/html; charset=utf-8", "no-store", page.as_bytes())
        }
        ("GET", ["scans", stamp, preset, "scan.ply"]) => send_file(
            out,
            "application/octet-stream",
            jobs.scans().variant(stamp, preset),
        ),
        ("GET", ["scans", stamp, preset, "scan.bin"]) => {
            match jobs.scans().variant_packed(stamp, preset) {
                Some(Ok(scan)) => send(out, "application/octet-stream", "no-store", &scan),
                Some(Err(e)) => send_error(out, "500 Internal Server Error", &e),
                None => send_error(out, "404 Not Found", "scan not found"),
            }
        }
        ("GET", ["scans", stamp, preset, "mesh.bin"]) => {
            match jobs.scans().variant_mesh(stamp, preset) {
                Some(Err(e)) => send_error(out, "500 Internal Server Error", &e),
                path => send_file(out, "application/octet-stream", path.and_then(Result::ok)),
            }
        }
        ("GET", ["scans", stamp, preset, "mesh.glb"]) => {
            match jobs.scans().variant_glb(stamp, preset) {
                Some(Ok(mesh)) => send(out, "model/gltf-binary", "no-store", &mesh),
                Some(Err(e)) => send_error(out, "500 Internal Server Error", &e),
                None => send_error(out, "404 Not Found", "no photos"),
            }
        }
        ("GET", ["scans", stamp, "scan.zip"]) if jobs.scans().get(stamp).is_some() => {
            send_zip(out, ctx, stamp)
        }
        ("GET", ["scans", stamp, "cover"]) => send_picture(out, jobs.scans().cover(stamp)),
        ("GET", ["scans", stamp, "images", name]) => {
            let photo = jobs.scans().photo(stamp, &format!("images/{name}"));
            send_picture(out, photo)
        }
        ("GET", ["api", "scans", stamp, "estimates"]) => match jobs.scans().get(stamp) {
            Some(r) => send_json(out, &jobs.estimates(r.photos)),
            None => send_error(out, "404 Not Found", "unknown scan"),
        },
        ("POST", ["api", "scans", stamp, "variants", preset]) => {
            match jobs.develop_variant(stamp, preset) {
                Ok(_) => send_json(out, &json!({"ok":true})),
                Err(JobError::Busy) => {
                    send_error(out, "409 Conflict", "Already developing or available")
                }
                Err(JobError::NoSpace(_)) => {
                    send_error(out, "507 Insufficient Storage", "Not enough free space")
                }
                Err(_) => send_error(out, "400 Bad Request", "Cannot develop this quality"),
            }
        }
        ("DELETE", ["api", "scans", stamp, "variants", preset]) => {
            match jobs.delete_variant(stamp, preset) {
                Ok(_) => send_json(out, &json!({"ok":true})),
                Err(JobError::Busy) => send_error(out, "409 Conflict", "Scan is developing"),
                Err(_) => send_error(out, "404 Not Found", "Cannot delete this quality"),
            }
        }
        ("GET", ["api", "state"]) => send_json(out, &state(ctx)),
        ("GET", ["api", "scans", stamp]) => match jobs.scans().get(stamp) {
            Some(scan) => send_json(out, &scan),
            None => send_error(out, "404 Not Found", "scan not found"),
        },
        ("PUT", ["api", "scans", stamp, "name"]) => {
            let length = req.headers.get("content-length");
            let length = length.and_then(|v| v.parse().ok()).unwrap_or(0);
            let body = read_body_bytes(out, &req.leftover, length, 4096)?;
            let Ok(body) = serde_json::from_slice::<NewName>(&body) else {
                return send_error(out, "400 Bad Request", "invalid json");
            };
            match jobs.rename_scan(stamp, &body.name) {
                Ok(()) => send_json(out, &json!({ "ok": true })),
                Err(JobError::Internal(e)) => send_error(out, "500 Internal Server Error", &e),
                Err(_) => send_error(out, "404 Not Found", "scan not found"),
            }
        }
        ("DELETE", ["api", "scans", stamp]) => match jobs.delete_scan(stamp) {
            Ok(()) => send_json(out, &json!({ "ok": true })),
            Err(JobError::Busy) => send_error(out, "409 Conflict", "scan is developing"),
            Err(JobError::Internal(e)) => send_error(out, "500 Internal Server Error", &e),
            Err(_) => send_error(out, "404 Not Found", "scan not found"),
        },
        ("POST", ["api", "jobs", stamp, "cancel"]) => match jobs.cancel_scan(stamp) {
            Ok(status) => send_json(out, &json!(status)),
            Err(_) => send_error(out, "404 Not Found", "not developing"),
        },
        ("POST", ["api", "pair"]) => match pairing(ctx) {
            Ok(body) => send_json(out, &body),
            Err(e) => send_error(out, "500 Internal Server Error", &e),
        },
        ("DELETE", ["api", "devices", id]) => match ctx.server.auth.revoke_device(id) {
            Ok(true) => {
                jobs.forget(id);
                send_json(out, &json!({ "ok": true }))
            }
            Ok(false) => send_error(out, "404 Not Found", "device not found"),
            Err(e) => send_error(out, "500 Internal Server Error", &e),
        },
        _ => send_error(out, "404 Not Found", "not found"),
    }
}

#[derive(Deserialize)]
struct NewName {
    name: String,
}

#[derive(Serialize)]
struct ScanSummary {
    variants: Vec<Variant>,
    stamp: String,
    name: Option<String>,
    photos: u32,
    photo_bytes: u64,
    scan_bytes: u64,
    mesh_bytes: u64,
    cover: Option<Cover>,
    /// The newest attempt, without its readings.
    last_run: Option<Run>,
}

impl From<Scan> for ScanSummary {
    fn from(mut scan: Scan) -> Self {
        let mut last_run = scan.runs.pop();
        if let Some(run) = last_run.as_mut() {
            run.samples.clear();
        }
        Self {
            variants: scan.variants,
            stamp: scan.stamp,
            name: scan.name,
            photos: scan.photos,
            photo_bytes: scan.photo_bytes,
            scan_bytes: scan.scan_bytes,
            mesh_bytes: scan.mesh_bytes,
            cover: scan.cover,
            last_run,
        }
    }
}

fn state(ctx: &WebContext) -> serde_json::Value {
    let server = &ctx.server;
    let seen = server.last_seen.lock().unwrap().clone();
    let devices: Vec<_> = server
        .auth
        .devices()
        .into_iter()
        .map(|d| {
            json!({
                "id": d.token_id,
                "name": d.device_name,
                "paired_at": d.created_at,
                "last_seen": seen.get(&d.token_id),
            })
        })
        .collect();
    let scans: Vec<ScanSummary> = server
        .jobs
        .scans()
        .list()
        .into_iter()
        .map(ScanSummary::from)
        .collect();
    let upload = server.uploads.lock().unwrap().first().map(|u| {
        json!({
            "device_name": u.device_name,
            "started_at": u.started_at,
            "total_bytes": u.total_bytes,
            "received_bytes": u.received_bytes.load(Ordering::Relaxed),
        })
    });
    let queue = server.jobs.queue();
    json!({
        "name": server.display_name,
        "devices": devices,
        "upload": upload,
        "current": queue.first(),
        "queue":queue,
        "free_bytes": free_bytes(server.jobs.scans().root()),
        "scans": scans,
    })
}

fn pairing(ctx: &WebContext) -> Result<serde_json::Value, String> {
    let (code, expires_at) = ctx.server.auth.create_pair_code()?;
    let uri = build_pairing_uri(
        &discover_local_hosts(),
        ctx.phone_port,
        &ctx.cert_fingerprint_hex,
        &code,
        &ctx.server.display_name,
    );
    let qr = QrCode::with_error_correction_level(uri.as_bytes(), EcLevel::L)
        .map_err(|e| e.to_string())?
        .render::<svg::Color>()
        .min_dimensions(320, 320)
        .build();
    Ok(json!({ "qr": qr, "uri": uri, "expires_at": expires_at }))
}

fn send_head(
    out: &mut TcpStream,
    status: &str,
    kind: &str,
    cache: &str,
    len: u64,
) -> io::Result<()> {
    write!(
        out,
        "HTTP/1.1 {status}\r\nContent-Type: {kind}\r\nContent-Length: {len}\r\nCache-Control: {cache}\r\n\
         Connection: close\r\nX-Content-Type-Options: nosniff\r\nCross-Origin-Resource-Policy: same-origin\r\n\
         Referrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'self'; \
         script-src 'self' 'unsafe-inline'; worker-src blob:; style-src 'self' 'unsafe-inline'; \
         img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n"
    )
}

fn send(out: &mut TcpStream, kind: &str, cache: &str, body: &[u8]) -> io::Result<()> {
    send_head(out, "200 OK", kind, cache, body.len() as u64)?;
    out.write_all(body)
}

fn send_json<T: Serialize>(out: &mut TcpStream, body: &T) -> io::Result<()> {
    send(
        out,
        "application/json",
        "no-store",
        &serde_json::to_vec(body)?,
    )
}

fn send_error(out: &mut TcpStream, status: &str, message: &str) -> io::Result<()> {
    let body = json!({ "error": message }).to_string();
    send_head(
        out,
        status,
        "application/json",
        "no-store",
        body.len() as u64,
    )?;
    out.write_all(body.as_bytes())
}

fn send_file(out: &mut TcpStream, kind: &str, path: Option<impl AsRef<Path>>) -> io::Result<()> {
    let Some(mut file) = path.and_then(|p| File::open(p).ok()) else {
        return send_error(out, "404 Not Found", "not found");
    };
    let len = file.metadata()?.len();
    send_head(out, "200 OK", kind, "no-store", len)?;
    io::copy(&mut file, out)?;
    Ok(())
}

fn send_picture(out: &mut TcpStream, path: Option<PathBuf>) -> io::Result<()> {
    let png = path
        .as_ref()
        .is_some_and(|p| p.extension().is_some_and(|e| e.eq_ignore_ascii_case("png")));
    send_file(out, if png { "image/png" } else { "image/jpeg" }, path)
}

/// Complete before the first byte is sent. Deleting the scan meanwhile can not cut the download short.
fn send_zip(out: &mut TcpStream, ctx: &WebContext, stamp: &str) -> io::Result<()> {
    let folder = &ctx.server.tmp_dir;
    let needed = ctx.server.jobs.scans().get(stamp);
    let needed = needed.map_or(0, |r| r.scan_bytes + r.photo_bytes) + 100_000_000;
    if free_bytes(folder).is_some_and(|free| free < needed) {
        return send_error(out, "507 Insufficient Storage", "not enough free space");
    }
    let path = folder.join(format!(
        "export-{}.zip",
        random_hex(8).map_err(io::Error::other)?
    ));
    let made = File::create_new(&path).and_then(|f| ctx.server.jobs.scans().zip(stamp, f));
    let sent = match made {
        Ok(_) => send_file(out, "application/zip", Some(&path)),
        Err(e) => send_error(out, "500 Internal Server Error", &e.to_string()),
    };
    let _ = fs::remove_file(&path);
    sent
}
