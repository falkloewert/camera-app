use crate::archive::MAX_ZIP_BYTES;
use crate::auth::{now_unix, AuthStore, TlsIdentity};
use crate::jobs::{JobError, JobManager, StartOutcome};
use crate::net::is_allowed_peer;
use rustls::{ServerConnection, StreamOwned};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

const MAX_HEADER_BYTES: usize = 16 * 1024;

pub struct ServerContext {
    pub display_name: String,
    pub auth: AuthStore,
    pub jobs: JobManager,
    pub tmp_dir: PathBuf,
    /// When each paired phone last asked for something, by token id. Starts empty with the server.
    pub last_seen: Mutex<HashMap<String, u64>>,
    /// Scans being received right now, for the browser page.
    pub uploads: Mutex<Vec<Arc<Upload>>>,
}

/// A scan on its way from the phone. It turns into a job once all photos are here.
pub struct Upload {
    pub device_name: String,
    pub started_at: u64,
    pub total_bytes: u64,
    pub received_bytes: AtomicU64,
}

/// Lists an upload for as long as it lives, whatever way the request ends.
struct ListedUpload<'a> {
    list: &'a Mutex<Vec<Arc<Upload>>>,
    upload: Arc<Upload>,
}

impl<'a> ListedUpload<'a> {
    fn new(list: &'a Mutex<Vec<Arc<Upload>>>, device_name: &str, total_bytes: u64) -> Self {
        let upload = Arc::new(Upload {
            device_name: device_name.to_string(),
            started_at: now_unix(),
            total_bytes,
            received_bytes: AtomicU64::new(0),
        });
        list.lock().unwrap().push(Arc::clone(&upload));
        Self { list, upload }
    }
}

impl Drop for ListedUpload<'_> {
    fn drop(&mut self) {
        self.list
            .lock()
            .unwrap()
            .retain(|u| !Arc::ptr_eq(u, &self.upload));
    }
}

pub struct ServerHandle {
    pub local_addr: SocketAddr,
    pub cert_fingerprint_hex: String,
    pub cert_der: Vec<u8>,
    shutdown: Arc<AtomicBool>,
    join: Option<thread::JoinHandle<()>>,
}

impl ServerHandle {
    pub fn stop(&mut self) {
        self.shutdown.store(true, Ordering::SeqCst);
        // Unblock accept()
        let _ = TcpStream::connect(self.local_addr);
        if let Some(j) = self.join.take() {
            let _ = j.join();
        }
    }
}

impl Drop for ServerHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

pub fn start_server(
    bind_addr: &str,
    tls: TlsIdentity,
    ctx: Arc<ServerContext>,
) -> Result<ServerHandle, String> {
    fs::create_dir_all(&ctx.tmp_dir).map_err(|e| e.to_string())?;
    let listener = TcpListener::bind(bind_addr).map_err(|e| format!("bind {bind_addr}: {e}"))?;
    let local_addr = listener.local_addr().map_err(|e| e.to_string())?;
    let shutdown = Arc::new(AtomicBool::new(false));
    let shutdown_bg = Arc::clone(&shutdown);
    let server_config = Arc::clone(&tls.server_config);
    let fp = tls.cert_fingerprint_hex.clone();
    let cert_der = tls.cert_der.clone();

    let join = thread::spawn(move || {
        for incoming in listener.incoming() {
            if shutdown_bg.load(Ordering::SeqCst) {
                break;
            }
            let Ok(stream) = incoming else { continue };
            let Ok(peer) = stream.peer_addr() else {
                continue;
            };
            if !is_allowed_peer(peer.ip()) {
                continue;
            }
            let cfg = Arc::clone(&server_config);
            let ctx_c = Arc::clone(&ctx);
            thread::spawn(move || {
                let _ = handle_connection(stream, cfg, ctx_c);
            });
        }
    });

    Ok(ServerHandle {
        local_addr,
        cert_fingerprint_hex: fp,
        cert_der,
        shutdown,
        join: Some(join),
    })
}

pub(crate) struct RequestHead {
    pub(crate) method: String,
    pub(crate) path: String,
    pub(crate) headers: HashMap<String, String>,
    pub(crate) leftover: Vec<u8>,
}

pub(crate) fn read_request_head<R: Read>(stream: &mut R) -> io::Result<Option<RequestHead>> {
    let mut buf = Vec::with_capacity(1024);
    let mut chunk = [0u8; 1024];
    let header_end = loop {
        let n = stream.read(&mut chunk)?;
        if n == 0 {
            if buf.is_empty() {
                return Ok(None);
            }
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "truncated headers",
            ));
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos;
        }
        if buf.len() > MAX_HEADER_BYTES {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "headers too large",
            ));
        }
    };
    let head_str = std::str::from_utf8(&buf[..header_end])
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "non-utf8 headers"))?;
    let mut lines = head_str.split("\r\n");
    let req_line = lines
        .next()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "empty request"))?;
    let mut parts = req_line.split_whitespace();
    let method = parts
        .next()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "missing method"))?
        .to_string();
    let raw_target = parts
        .next()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "missing path"))?;
    let path = raw_target
        .split('?')
        .next()
        .unwrap_or(raw_target)
        .to_string();

    let mut headers = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    let leftover = buf[header_end + 4..].to_vec();
    Ok(Some(RequestHead {
        method,
        path,
        headers,
        leftover,
    }))
}

pub(crate) fn read_body_bytes<R: Read>(
    stream: &mut R,
    leftover: &[u8],
    content_length: usize,
    max_len: usize,
) -> io::Result<Vec<u8>> {
    if content_length > max_len {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "body too large"));
    }
    let mut out = Vec::with_capacity(content_length);
    let take = leftover.len().min(content_length);
    out.extend_from_slice(&leftover[..take]);
    while out.len() < content_length {
        let mut buf = [0u8; 4096];
        let want = (content_length - out.len()).min(buf.len());
        let n = stream.read(&mut buf[..want])?;
        if n == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "short body"));
        }
        out.extend_from_slice(&buf[..n]);
    }
    Ok(out)
}

fn stream_body_to_file<R: Read>(
    stream: &mut R,
    leftover: &[u8],
    content_length: u64,
    dest: &Path,
    received: &AtomicU64,
) -> io::Result<()> {
    let mut file = File::create(dest)?;
    let mut remaining = content_length;
    if !leftover.is_empty() && remaining > 0 {
        let take = (leftover.len() as u64).min(remaining) as usize;
        file.write_all(&leftover[..take])?;
        remaining -= take as u64;
        received.store(content_length - remaining, Ordering::Relaxed);
    }
    let mut buf = [0u8; 32 * 1024];
    while remaining > 0 {
        let want = (buf.len() as u64).min(remaining) as usize;
        let n = stream.read(&mut buf[..want])?;
        if n == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "short upload"));
        }
        file.write_all(&buf[..n])?;
        remaining -= n as u64;
        received.store(content_length - remaining, Ordering::Relaxed);
    }
    file.flush()
}

fn write_json<W: Write, T: Serialize>(stream: &mut W, status: &str, body: &T) -> io::Result<()> {
    let payload = serde_json::to_vec(body).unwrap_or_else(|_| b"{}".to_vec());
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        payload.len()
    )?;
    stream.write_all(&payload)?;
    stream.flush()
}

#[derive(Serialize)]
struct ErrorBody<'a> {
    error: &'a str,
}

fn write_error<W: Write>(stream: &mut W, status: &str, msg: &str) -> io::Result<()> {
    write_json(stream, status, &ErrorBody { error: msg })
}

fn write_file_response<W: Write>(stream: &mut W, path: &Path) -> io::Result<()> {
    let mut file = File::open(path)?;
    let len = file.metadata()?.len();
    write!(
        stream,
        "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {len}\r\nConnection: close\r\n\r\n"
    )?;
    io::copy(&mut file, stream)?;
    stream.flush()
}

#[derive(Deserialize)]
struct PairRequest {
    code: String,
    #[serde(default)]
    device_name: String,
}

#[derive(Serialize)]
struct PairResponse {
    token: String,
    name: String,
}

#[derive(Serialize)]
struct HealthResponse {
    status: &'static str,
    name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    busy_job: Option<String>,
    version: u32,
}

fn bearer_token(headers: &HashMap<String, String>) -> Option<&str> {
    let auth = headers.get("authorization")?;
    auth.strip_prefix("Bearer ")
        .map(str::trim)
        .filter(|s| !s.is_empty())
}

fn handle_connection(
    tcp: TcpStream,
    tls_cfg: Arc<rustls::ServerConfig>,
    ctx: Arc<ServerContext>,
) -> io::Result<()> {
    let _ = tcp.set_read_timeout(Some(Duration::from_secs(60)));
    let _ = tcp.set_write_timeout(Some(Duration::from_secs(60)));
    let conn = ServerConnection::new(tls_cfg).map_err(|e| io::Error::other(e.to_string()))?;
    let mut tls = StreamOwned::new(conn, tcp);

    let Some(mut req) = read_request_head(&mut tls)? else {
        return Ok(());
    };
    // Legacy compatibility read path (#472): an already installed app still asks for /v1/rooms/.
    req.path = crate::legacy::phone_api_path(&req.path).into_owned();
    let content_len: u64 = req
        .headers
        .get("content-length")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);

    // Public (unauthenticated) pairing endpoint: protected by TLS pinning + 128-bit one-time code.
    if req.method == "POST" && req.path == "/v1/pair" {
        let body = match read_body_bytes(&mut tls, &req.leftover, content_len as usize, 4096) {
            Ok(b) => b,
            Err(e) => return write_error(&mut tls, "400 Bad Request", &e.to_string()),
        };
        let parsed: PairRequest = match serde_json::from_slice(&body) {
            Ok(p) => p,
            Err(_) => return write_error(&mut tls, "400 Bad Request", "invalid json"),
        };
        match ctx.auth.redeem_pair_code(&parsed.code, &parsed.device_name) {
            Ok((token, _)) => write_json(
                &mut tls,
                "200 OK",
                &PairResponse {
                    token,
                    name: ctx.display_name.clone(),
                },
            ),
            Err(msg) => write_error(&mut tls, "401 Unauthorized", &msg),
        }?;
        return Ok(());
    }

    // All remaining endpoints require a valid paired bearer token.
    let Some(token) = bearer_token(&req.headers) else {
        return write_error(&mut tls, "401 Unauthorized", "missing bearer token");
    };
    let Some(device) = ctx.auth.verify_token(token) else {
        return write_error(&mut tls, "401 Unauthorized", "invalid token");
    };
    ctx.last_seen
        .lock()
        .unwrap()
        .insert(device.token_id.clone(), now_unix());

    if req.method == "POST" && req.path == "/v1/unpair" {
        let _ = ctx.auth.revoke_token(token);
        ctx.jobs.forget(&device.token_id);
        return write_json(&mut tls, "200 OK", &serde_json::json!({ "ok": true }));
    }

    if req.method == "GET" && req.path == "/v1/health" {
        let (busy, my_running) = ctx.jobs.health(&device.token_id);
        return write_json(
            &mut tls,
            "200 OK",
            &HealthResponse {
                status: if busy { "busy" } else { "idle" },
                name: ctx.display_name.clone(),
                busy_job: my_running,
                version: 4,
            },
        );
    }

    if req.method == "GET" {
        if let Some(rest) = req.path.strip_prefix("/v1/scans/") {
            // A paired phone must also possess the original capture. Works for old
            // scans and after re-pairing, without exposing a list of other scans.
            let (stamp, preset) = rest.split_once('/').unwrap_or((rest, ""));
            let scans = ctx.jobs.scans();
            if let Some(scan) = scans.get(stamp) {
                let proof = fs::read(scans.root().join(stamp).join("capture/transforms.json"))
                    .ok()
                    .map(|b| crate::auth::sha256_hex(&b));
                if proof.is_some() && req.headers.get("x-capture") == proof.as_ref() {
                    if preset.is_empty() {
                        return write_json(&mut tls, "200 OK", &scan.variants);
                    }
                    if let Some(path) = scans.variant(stamp, preset) {
                        return write_file_response(&mut tls, &path);
                    }
                }
            }
            return write_error(&mut tls, "404 Not Found", "scan not found");
        }
        if req.path == "/v1/jobs" {
            return write_json(&mut tls, "200 OK", &ctx.jobs.list(&device.token_id));
        }
        if let Some(n) = req
            .path
            .strip_prefix("/v1/estimates/")
            .and_then(|n| n.parse::<u32>().ok())
            .filter(|n| (1..=600).contains(n))
        {
            return write_json(&mut tls, "200 OK", &ctx.jobs.estimates(n));
        }
    }
    if let Some(rest) = req.path.strip_prefix("/v1/jobs/") {
        let segs: Vec<&str> = rest.split('/').collect();
        match (req.method.as_str(), segs.as_slice()) {
            ("PUT", [stamp]) => {
                if content_len == 0 || content_len > MAX_ZIP_BYTES {
                    return write_error(&mut tls, "413 Payload Too Large", "invalid upload size");
                }
                // Phones from before there was a choice do not send it.
                let preset = req.headers.get("x-preset").map_or("FULL", String::as_str);
                // Listed until the job has started, so the page never shows a gap in between.
                let listed = ListedUpload::new(&ctx.uploads, &device.device_name, content_len);
                let tmp_zip = ctx.tmp_dir.join(format!(
                    "upload-{}.zip",
                    crate::auth::random_hex(16).map_err(io::Error::other)?
                ));
                let upload_res = stream_body_to_file(
                    &mut tls,
                    &req.leftover,
                    content_len,
                    &tmp_zip,
                    &listed.upload.received_bytes,
                );
                if let Err(e) = upload_res {
                    let _ = fs::remove_file(&tmp_zip);
                    return write_error(&mut tls, "400 Bad Request", &e.to_string());
                }
                let start_res = ctx.jobs.submit(
                    &device.token_id,
                    &device.device_name,
                    stamp,
                    preset,
                    &tmp_zip,
                    req.headers.get("x-queue").is_some_and(|s| s == "1"),
                );
                let _ = fs::remove_file(&tmp_zip);
                drop(listed);
                return match start_res {
                    Ok(StartOutcome::Started(st)) => write_json(&mut tls, "202 Accepted", &st),
                    Ok(StartOutcome::Attached(st)) => write_json(&mut tls, "200 OK", &st),
                    Err(e) => write_job_error(&mut tls, e),
                };
            }
            ("GET", [stamp]) => {
                return match ctx.jobs.status(&device.token_id, stamp) {
                    Ok(st) => write_json(&mut tls, "200 OK", &st),
                    Err(e) => write_job_error(&mut tls, e),
                };
            }
            ("POST", [stamp, "cancel"]) => {
                return match ctx.jobs.cancel(&device.token_id, stamp) {
                    Ok(st) => write_json(&mut tls, "200 OK", &st),
                    Err(e) => write_job_error(&mut tls, e),
                };
            }
            ("GET", [stamp, "result"]) => {
                return match ctx.jobs.result_path(&device.token_id, stamp) {
                    Ok(path) => write_file_response(&mut tls, &path),
                    Err(e) => write_job_error(&mut tls, e),
                };
            }
            ("DELETE", [stamp]) => {
                return match ctx.jobs.delete(&device.token_id, stamp) {
                    Ok(()) => write_json(&mut tls, "200 OK", &serde_json::json!({ "ok": true })),
                    Err(e) => write_job_error(&mut tls, e),
                };
            }
            _ => {}
        }
    }

    write_error(&mut tls, "404 Not Found", "not found")
}

fn write_job_error<W: Write>(stream: &mut W, err: JobError) -> io::Result<()> {
    match err {
        JobError::BadStamp => write_error(stream, "400 Bad Request", "invalid stamp"),
        JobError::BadPreset => write_error(stream, "400 Bad Request", "unknown preset"),
        JobError::Busy => write_error(stream, "409 Conflict", "busy"),
        JobError::NoSpace(m) => write_error(stream, "507 Insufficient Storage", &m),
        JobError::BadArchive(m) => write_error(stream, "400 Bad Request", &m),
        JobError::NotFound => write_error(stream, "404 Not Found", "job not found"),
        JobError::NotReady => write_error(stream, "409 Conflict", "result not ready"),
        JobError::Internal(m) => write_error(stream, "500 Internal Server Error", &m),
    }
}
