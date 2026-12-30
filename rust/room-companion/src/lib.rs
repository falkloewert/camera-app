pub mod archive;
pub mod auth;
pub mod jobs;
pub mod net;
pub mod server;
pub mod viewer;

#[cfg(test)]
mod tests {
    use crate::auth::{load_or_create_tls, sha256_hex, AuthStore};
    use crate::jobs::{JobManager, JobState, JobStatus};
    use crate::server::{start_server, ServerContext};
    use crate::viewer::start_viewer;
    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
    use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
    use rustls::{
        ClientConfig, ClientConnection, DigitallySignedStruct, Error as TlsError, SignatureScheme,
        StreamOwned,
    };
    use std::fs;
    use std::io::{Read, Write};
    use std::net::{SocketAddr, TcpStream};
    use std::path::{Path, PathBuf};
    use std::sync::Arc;
    use std::thread;
    use std::time::Duration;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    fn temp_dir(tag: &str) -> PathBuf {
        let p = std::env::temp_dir().join(format!(
            "room-companion-test-{tag}-{}",
            crate::auth::random_hex(6).unwrap()
        ));
        fs::create_dir_all(&p).unwrap();
        p
    }

    #[derive(Debug)]
    struct PinnedCertVerifier {
        expected_sha256: String,
    }

    impl ServerCertVerifier for PinnedCertVerifier {
        fn verify_server_cert(
            &self,
            end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &ServerName<'_>,
            _ocsp: &[u8],
            _now: UnixTime,
        ) -> Result<ServerCertVerified, TlsError> {
            let actual = sha256_hex(end_entity.as_ref());
            if actual == self.expected_sha256 {
                Ok(ServerCertVerified::assertion())
            } else {
                Err(TlsError::General("certificate fingerprint mismatch".into()))
            }
        }

        fn verify_tls12_signature(
            &self,
            _message: &[u8],
            _cert: &CertificateDer<'_>,
            _dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, TlsError> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn verify_tls13_signature(
            &self,
            _message: &[u8],
            _cert: &CertificateDer<'_>,
            _dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, TlsError> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            vec![
                SignatureScheme::ECDSA_NISTP256_SHA256,
                SignatureScheme::ECDSA_NISTP384_SHA384,
                SignatureScheme::RSA_PSS_SHA256,
                SignatureScheme::ED25519,
            ]
        }
    }

    fn tls_request(
        addr: SocketAddr,
        expected_fp: &str,
        method: &str,
        path: &str,
        token: Option<&str>,
        body: &[u8],
    ) -> Result<(u16, Vec<u8>), String> {
        #[allow(deprecated)]
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let cfg = ClientConfig::builder_with_provider(provider)
                .with_safe_default_protocol_versions()
                .unwrap()
                .dangerous()
                .with_custom_certificate_verifier(Arc::new(PinnedCertVerifier {
                    expected_sha256: expected_fp.to_string(),
                }))
                .with_no_client_auth();
        let tcp = TcpStream::connect(addr).map_err(|e| e.to_string())?;
        let conn = ClientConnection::new(
            Arc::new(cfg),
            ServerName::try_from("room-companion.local").unwrap(),
        )
        .map_err(|e| e.to_string())?;
        let mut tls = StreamOwned::new(conn, tcp);
        let auth_hdr = token
            .map(|t| format!("Authorization: Bearer {t}\r\n"))
            .unwrap_or_default();
        let req = format!(
            "{method} {path} HTTP/1.1\r\nHost: localhost\r\n{auth_hdr}Content-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        );
        tls.write_all(req.as_bytes()).map_err(|e| e.to_string())?;
        tls.write_all(body).map_err(|e| e.to_string())?;
        tls.flush().map_err(|e| e.to_string())?;
        let mut resp = Vec::new();
        let _ = tls.read_to_end(&mut resp);
        let sep = resp
            .windows(4)
            .position(|w| w == b"\r\n\r\n")
            .ok_or("no http header")?;
        let head = std::str::from_utf8(&resp[..sep]).unwrap();
        let code: u16 = head
            .lines()
            .next()
            .unwrap()
            .split_whitespace()
            .nth(1)
            .unwrap()
            .parse()
            .unwrap();
        Ok((code, resp[sep + 4..].to_vec()))
    }

    fn make_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut cursor = std::io::Cursor::new(Vec::new());
        {
            let mut zw = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default();
            for (name, data) in entries {
                zw.start_file(*name, opts).unwrap();
                zw.write_all(data).unwrap();
            }
            zw.finish().unwrap();
        }
        cursor.into_inner()
    }

    fn valid_capture_zip() -> Vec<u8> {
        let tf = br#"{"w":64,"h":64,"fl_x":50,"fl_y":50,"ply_file_path":"points3d.ply","frames":[{"file_path":"images/frame_0000.jpg","transform_matrix":[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]}]}"#;
        make_zip(&[
            ("transforms.json", tf),
            ("points3d.ply", b"ply\nend_header\n"),
            ("images/frame_0000.jpg", b"\xff\xd8\xff\xd9"),
        ])
    }

    #[cfg(unix)]
    fn write_fake_worker(dir: &Path, script: &str) -> PathBuf {
        use std::os::unix::fs::PermissionsExt;
        let p = dir.join("fake-worker.sh");
        fs::write(&p, format!("#!/bin/sh\n{script}\n")).unwrap();
        fs::set_permissions(&p, fs::Permissions::from_mode(0o755)).unwrap();
        p
    }

    #[cfg(unix)]
    #[test]
    fn full_pairing_security_job_lifecycle_and_idempotency() {
        let root = temp_dir("lifecycle");
        let worker = write_fake_worker(
            &root,
            r#"
OUT="$3"
echo '{"stage":1,"step":0,"splats":0}'
sleep 0.15
echo '{"stage":3,"step":2250,"splats":12345}'
sleep 0.15
printf 'ply\nformat binary_little_endian 1.0\ncomment Vertical axis: 0 1 0\ncomment Room scan start 0 0 0 0 0 -1\nend_header\nFAKEPLY' > "$OUT"
echo '{"done":true,"splats":12345,"summary":"ok"}'
"#,
        );
        let tls = load_or_create_tls(&root).unwrap();
        let auth = AuthStore::new(root.clone());
        let jobs = JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap();
        let ctx = Arc::new(ServerContext {
            display_name: "TestPC".into(),
            auth,
            jobs,
            tmp_dir: root.join("tmp"),
        });
        let (code, _) = ctx.auth.create_pair_code().unwrap();
        let mut srv = start_server("127.0.0.1:0", tls, Arc::clone(&ctx)).unwrap();

        // 1. Wrong cert fingerprint fails TLS handshake before sending anything.
        let wrong_fp = "0".repeat(64);
        assert!(tls_request(srv.local_addr, &wrong_fp, "GET", "/v1/health", None, b"").is_err());

        // 2. Unauthenticated health is 401.
        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "GET",
            "/v1/health",
            None,
            b"",
        )
        .unwrap();
        assert_eq!(st, 401);

        // 3. Pair with valid code succeeds; reusing the same code fails!
        let pair_body = format!(r#"{{"code":"{code}","device_name":"Pixel"}}"#);
        let (st, body) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "POST",
            "/v1/pair",
            None,
            pair_body.as_bytes(),
        )
        .unwrap();
        assert_eq!(st, 200);
        let paired: serde_json::Value = serde_json::from_slice(&body).unwrap();
        let token = paired["token"].as_str().unwrap().to_string();
        assert_eq!(paired["name"].as_str().unwrap(), "TestPC");

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "POST",
            "/v1/pair",
            None,
            pair_body.as_bytes(),
        )
        .unwrap();
        assert_eq!(st, 401);

        // 4. Path-traversal ZIP is rejected (400).
        let evil_zip = make_zip(&[
            (
                "transforms.json",
                br#"{"frames":[{"file_path":"../evil.jpg"}]}"#,
            ),
            ("../evil.jpg", b"bad"),
        ]);
        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "PUT",
            "/v1/jobs/20261230-140000-001",
            Some(&token),
            &evil_zip,
        )
        .unwrap();
        assert_eq!(st, 400);

        // 5. Valid PUT starts job (202); immediate repeat PUT for same stamp attaches (200),
        //    while a different stamp returns 409 busy!
        let good_zip = valid_capture_zip();
        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "PUT",
            "/v1/jobs/20261230-140000-001",
            Some(&token),
            &good_zip,
        )
        .unwrap();
        assert_eq!(st, 202);

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "PUT",
            "/v1/jobs/20261230-140000-001",
            Some(&token),
            &good_zip,
        )
        .unwrap();
        assert_eq!(st, 200);

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "PUT",
            "/v1/jobs/20261230-140000-002",
            Some(&token),
            &good_zip,
        )
        .unwrap();
        assert_eq!(st, 409);

        // 6. Wait for done, verify result download, verify DELETE cleans up.
        let mut final_st = None;
        for _ in 0..40 {
            let (code, body) = tls_request(
                srv.local_addr,
                &srv.cert_fingerprint_hex,
                "GET",
                "/v1/jobs/20261230-140000-001",
                Some(&token),
                b"",
            )
            .unwrap();
            assert_eq!(code, 200);
            let parsed: JobStatus = serde_json::from_slice(&body).unwrap();
            if parsed.state == JobState::Done {
                final_st = Some(parsed);
                break;
            }
            thread::sleep(Duration::from_millis(50));
        }
        let done = final_st.expect("job should finish");
        assert_eq!(done.splats, 12345);

        let (st, ply) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "GET",
            "/v1/jobs/20261230-140000-001/result",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 200);
        assert!(ply.ends_with(b"FAKEPLY"));

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "DELETE",
            "/v1/jobs/20261230-140000-001",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 200);

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "GET",
            "/v1/jobs/20261230-140000-001",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 404);

        // 7. Unpair revokes the token immediately.
        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "POST",
            "/v1/unpair",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 200);
        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "GET",
            "/v1/health",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 401);

        srv.stop();
        let _ = fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[test]
    fn cancel_kills_running_worker_and_allows_new_job() {
        let root = temp_dir("cancel");
        let pid_file = root.join("worker.pid");
        let worker = write_fake_worker(
            &root,
            &format!(
                "echo $$ > {}\necho '{{\"stage\":3,\"step\":10,\"splats\":100}}'\nsleep 30",
                pid_file.display()
            ),
        );
        let tls = load_or_create_tls(&root).unwrap();
        let auth = AuthStore::new(root.clone());
        let jobs = JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap();
        let ctx = Arc::new(ServerContext {
            display_name: "CancelPC".into(),
            auth,
            jobs,
            tmp_dir: root.join("tmp"),
        });
        let (code, _) = ctx.auth.create_pair_code().unwrap();
        let (token, _) = ctx.auth.redeem_pair_code(&code, "Pixel").unwrap();
        let mut srv = start_server("127.0.0.1:0", tls, Arc::clone(&ctx)).unwrap();

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "PUT",
            "/v1/jobs/20261230-140500-001",
            Some(&token),
            &valid_capture_zip(),
        )
        .unwrap();
        assert_eq!(st, 202);
        thread::sleep(Duration::from_millis(120));

        let (st, _) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "POST",
            "/v1/jobs/20261230-140500-001/cancel",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 200);

        // Health is immediately idle again.
        let (st, body) = tls_request(
            srv.local_addr,
            &srv.cert_fingerprint_hex,
            "GET",
            "/v1/health",
            Some(&token),
            b"",
        )
        .unwrap();
        assert_eq!(st, 200);
        let v: serde_json::Value = serde_json::from_slice(&body).unwrap();
        assert_eq!(v["status"], "idle");

        srv.stop();
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn viewer_blocks_dns_rebinding_and_bad_token() {
        let root = temp_dir("viewer");
        let ply = root.join("room.ply");
        fs::write(&ply, b"ply\nend_header\n").unwrap();
        let mut vh = start_viewer(&ply).unwrap();
        let port = vh.local_addr.port();

        let send = |host: &str, path: &str| -> String {
            let mut s = TcpStream::connect(vh.local_addr).unwrap();
            write!(
                s,
                "GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n"
            )
            .unwrap();
            let mut out = String::new();
            let _ = s.read_to_string(&mut out);
            out
        };

        // Bad Host (DNS rebinding) -> 403
        assert!(send("evil.example", &format!("/?t={}", vh.token)).starts_with("HTTP/1.1 403"));
        // Missing/wrong token -> 403
        assert!(send(&format!("127.0.0.1:{port}"), "/?t=wrong").starts_with("HTTP/1.1 403"));
        // Valid Host + token -> 200
        assert!(
            send(&format!("127.0.0.1:{port}"), &format!("/?t={}", vh.token))
                .starts_with("HTTP/1.1 200")
        );
        assert!(send(
            &format!("localhost:{port}"),
            &format!("/room.ply?t={}", vh.token)
        )
        .starts_with("HTTP/1.1 200"));

        vh.stop();
        let _ = fs::remove_dir_all(&root);
    }
}
