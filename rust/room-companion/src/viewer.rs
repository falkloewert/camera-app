use crate::auth::{constant_time_eq, random_hex};
use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;

pub struct ViewerHandle {
    pub local_addr: SocketAddr,
    pub token: String,
    shutdown: Arc<AtomicBool>,
    join: Option<thread::JoinHandle<()>>,
}

impl ViewerHandle {
    pub fn url(&self) -> String {
        format!(
            "http://127.0.0.1:{}/?t={}",
            self.local_addr.port(),
            self.token
        )
    }

    pub fn stop(&mut self) {
        self.shutdown.store(true, Ordering::SeqCst);
        let _ = TcpStream::connect(self.local_addr);
        if let Some(j) = self.join.take() {
            let _ = j.join();
        }
    }
}

impl Drop for ViewerHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

/// Starts a loopback-only HTTP server for viewing one Gaussian-Splat PLY file in a browser.
/// Guards against DNS rebinding via strict `Host` validation + a 128-bit random URL token.
pub fn start_viewer(ply_path: &Path) -> Result<ViewerHandle, String> {
    if !ply_path.is_file() {
        return Err(format!("PLY file not found: {}", ply_path.display()));
    }
    let token = random_hex(16)?;
    let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
    let local_addr = listener.local_addr().map_err(|e| e.to_string())?;
    let shutdown = Arc::new(AtomicBool::new(false));
    let shutdown_bg = Arc::clone(&shutdown);
    let ply_owned = ply_path.to_path_buf();
    let token_bg = token.clone();
    let port = local_addr.port();

    let join = thread::spawn(move || {
        for incoming in listener.incoming() {
            if shutdown_bg.load(Ordering::SeqCst) {
                break;
            }
            let Ok(stream) = incoming else { continue };
            let ply = ply_owned.clone();
            let tok = token_bg.clone();
            thread::spawn(move || {
                let _ = handle_viewer_conn(stream, &ply, &tok, port);
            });
        }
    });

    Ok(ViewerHandle {
        local_addr,
        token,
        shutdown,
        join: Some(join),
    })
}

pub(crate) fn valid_host(host: &str, port: u16) -> bool {
    let expected_ip = format!("127.0.0.1:{port}");
    let expected_local = format!("localhost:{port}");
    host.eq_ignore_ascii_case(&expected_ip) || host.eq_ignore_ascii_case(&expected_local)
}

fn query_token(target: &str) -> Option<&str> {
    let q = target.split_once('?')?.1;
    for pair in q.split('&') {
        if let Some(val) = pair.strip_prefix("t=") {
            return Some(val);
        }
    }
    None
}

fn handle_viewer_conn(
    mut stream: TcpStream,
    ply_path: &PathBuf,
    expected_token: &str,
    port: u16,
) -> io::Result<()> {
    let mut buf = [0u8; 4096];
    let n = stream.read(&mut buf)?;
    if n == 0 {
        return Ok(());
    }
    let text = String::from_utf8_lossy(&buf[..n]);
    let mut lines = text.split("\r\n");
    let Some(req_line) = lines.next() else {
        return Ok(());
    };
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let target = parts.next().unwrap_or("");

    let mut host = "";
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            if k.eq_ignore_ascii_case("host") {
                host = v.trim();
            }
        }
    }

    if !valid_host(host, port) {
        return write_plain(&mut stream, "403 Forbidden", "invalid host");
    }
    let got_token = query_token(target).unwrap_or("");
    if !constant_time_eq(got_token.as_bytes(), expected_token.as_bytes()) {
        return write_plain(&mut stream, "403 Forbidden", "invalid token");
    }
    if method != "GET" {
        return write_plain(&mut stream, "405 Method Not Allowed", "method not allowed");
    }
    let path = target.split('?').next().unwrap_or("/");
    match path {
        "/" => {
            let html = viewer_page(&format!("/room.ply?t={expected_token}"), None);
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
                html.len()
            )?;
            stream.write_all(html.as_bytes())?;
            stream.flush()
        }
        "/room.ply" => {
            let mut file = File::open(ply_path)?;
            let len = file.metadata()?.len();
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {len}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            )?;
            io::copy(&mut file, &mut stream)?;
            stream.flush()
        }
        _ => write_plain(&mut stream, "404 Not Found", "not found"),
    }
}

fn write_plain(stream: &mut TcpStream, status: &str, body: &str) -> io::Result<()> {
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    )?;
    stream.flush()
}

/// Self-contained WebGL 2 Gaussian-Splat PLY viewer (reads binary PLY directly in browser). `back` is an optional link
/// to the list of rooms.
pub fn viewer_page(ply_url: &str, back: Option<&str>) -> String {
    let link = back
        .map(|url| format!(r#"<a href="{url}">Rooms</a>"#))
        .unwrap_or_default();
    include_str!("web/viewer.html")
        .replace("__PLY__", ply_url)
        .replace("__BACK__", &link)
}
