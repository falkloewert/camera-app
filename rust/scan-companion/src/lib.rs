pub mod archive;
pub mod auth;
pub mod cover;
mod estimate;
pub mod jobs;
pub mod legacy;
pub mod mesh;
pub mod metrics;
pub mod net;
pub mod scan;
pub mod scans;
pub mod server;
pub mod viewer;
pub mod web;

#[cfg(test)]
mod tests {
    use crate::auth::{load_or_create_tls, sha256_hex, AuthStore};
    use crate::jobs::{JobError, JobManager, JobState, JobStatus, StartOutcome};
    use crate::server::{start_server, ServerContext};
    use crate::viewer::start_viewer;
    use crate::web::{start_web, WebContext};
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
            "scan-companion-test-{tag}-{}",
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

    fn tls_connect(
        addr: SocketAddr,
        expected_fp: &str,
    ) -> Result<StreamOwned<ClientConnection, TcpStream>, String> {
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
            ServerName::try_from("scan-companion.local").unwrap(),
        )
        .map_err(|e| e.to_string())?;
        Ok(StreamOwned::new(conn, tcp))
    }

    fn tls_request(
        addr: SocketAddr,
        expected_fp: &str,
        method: &str,
        path: &str,
        token: Option<&str>,
        body: &[u8],
    ) -> Result<(u16, Vec<u8>), String> {
        let mut tls = tls_connect(addr, expected_fp)?;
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
            ("depth.bin.gz", b"depth"),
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
printf 'ply\nformat binary_little_endian 1.0\ncomment Vertical axis: 0 1 0\ncomment 3D scan start 0 0 0 0 0 -1\nend_header\nFAKEPLY' > "$OUT"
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
            last_seen: Default::default(),
            uploads: Default::default(),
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
        let capture =
            fs::read(root.join("scans/20261230-140000-001/capture/transforms.json")).unwrap();
        for (proof, expected) in [("wrong".to_owned(), 404), (sha256_hex(&capture), 200)] {
            let mut tls = tls_connect(srv.local_addr, &srv.cert_fingerprint_hex).unwrap();
            write!(tls,"GET /v1/scans/20261230-140000-001/FULL HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\nX-Capture: {proof}\r\n\r\n").unwrap();
            tls.flush().unwrap();
            let mut header = [0; 12];
            tls.read_exact(&mut header).unwrap();
            assert_eq!(
                String::from_utf8_lossy(&header),
                format!("HTTP/1.1 {expected}")
            );
        }
        // Legacy compatibility read path (#472): an already installed app still asks /v1/rooms/.
        let mut tls = tls_connect(srv.local_addr, &srv.cert_fingerprint_hex).unwrap();
        write!(tls,"GET /v1/rooms/20261230-140000-001/FULL HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\nX-Capture: {}\r\n\r\n", sha256_hex(&capture)).unwrap();
        tls.flush().unwrap();
        let mut header = [0; 12];
        tls.read_exact(&mut header).unwrap();
        assert_eq!(String::from_utf8_lossy(&header), "HTTP/1.1 200");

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
            last_seen: Default::default(),
            uploads: Default::default(),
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

    fn capture_zip_on_disk(root: &Path) -> PathBuf {
        let zip = root.join("capture.zip");
        fs::write(&zip, valid_capture_zip()).unwrap();
        zip
    }

    #[cfg(unix)]
    fn wait_until_idle(jobs: &JobManager) {
        for _ in 0..100 {
            if jobs.current().is_none() {
                return;
            }
            thread::sleep(Duration::from_millis(30));
        }
        panic!("job did not finish");
    }

    #[cfg(unix)]
    #[test]
    fn scans_survive_phone_cleanup_failed_runs_and_restart() {
        const STAMP: &str = "20261230-161207-308";
        let root = temp_dir("scans");
        let mode = root.join("mode");
        let worker = write_fake_worker(
            &root,
            &format!(
                r#"
echo '{{"stage":1,"step":0,"splats":0}}'
sleep 0.2
echo '{{"stage":3,"step":9,"splats":77}}'
MODE=$(cat {})
if [ "$MODE" = fail ]; then echo '{{"done":false,"error":"too few photos"}}'; exit 1; fi
printf "$MODE" > "$3"
"#,
                mode.display()
            ),
        );
        let manager =
            || JobManager::new(&root, worker.clone(), vec![], 1, Duration::from_secs(30)).unwrap();
        let zip = capture_zip_on_disk(&root);
        let develop = |jobs: &JobManager, outcome: &str| {
            fs::write(&mode, outcome).unwrap();
            jobs.start_or_attach("phone", "Pixel", STAMP, "FULL", &zip)
                .unwrap_or_else(|e| panic!("{e:?}"));
            assert!(matches!(jobs.delete_scan(STAMP), Err(JobError::Busy)));
            wait_until_idle(jobs);
        };
        let jobs = manager();

        // A first attempt that fails keeps the photos and says why.
        develop(&jobs, "fail");
        let scan = jobs.scans().get(STAMP).unwrap();
        assert_eq!((scan.photos, scan.scan_bytes), (1, 0));
        assert_eq!(scan.runs[0].error.as_deref(), Some("too few photos"));
        assert!(jobs.scans().ply(STAMP).is_none());
        assert!(jobs.scans().cover(STAMP).is_some());

        // The scan outlives the phone's DELETE after its download.
        develop(&jobs, "first");
        jobs.delete("phone", STAMP).unwrap();
        let ply = jobs.scans().ply(STAMP).unwrap();
        assert_eq!(fs::read(&ply).unwrap(), b"first");

        // A failing repeat leaves the good scan alone, a working one replaces it.
        develop(&jobs, "fail");
        assert_eq!(fs::read(&ply).unwrap(), b"first");
        develop(&jobs, "second");
        assert_eq!(fs::read(&ply).unwrap(), b"second");

        // Everything is still there after a restart.
        drop(jobs);
        let jobs = manager();
        let scan = jobs.scans().list().pop().unwrap();
        assert_eq!(scan.runs.len(), 4);
        assert_eq!(scan.scan_bytes, 6);
        assert!(scan.photo_bytes > 0);
        assert!(scan.runs[3].stage_secs[0] >= 0.15);

        // Deleting also drops the finished job, so the next Develop really runs again.
        assert_eq!(
            fs::read(jobs.result_path("phone", STAMP).unwrap()).unwrap(),
            b"second"
        );
        jobs.delete("phone", STAMP).unwrap();
        develop(&jobs, "third");
        jobs.delete_scan(STAMP).unwrap();
        assert!(jobs.scans().list().is_empty());
        develop(&jobs, "third");
        assert_eq!(fs::read(&ply).unwrap(), b"third");
        let _ = fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[test]
    fn queue_recovers_in_order_and_skips_cancelled_jobs() {
        let root = temp_dir("fifo");
        let worker = write_fake_worker(&root, r#"sleep 0.3; printf "$4" > "$3""#);
        let manager =
            || JobManager::new(&root, worker.clone(), vec![], 1, Duration::from_secs(30)).unwrap();
        let jobs = manager();
        let zip = capture_zip_on_disk(&root);
        let stamps = [
            "20261230-100003-001",
            "20261230-100001-001",
            "20261230-100002-001",
            "20261230-100004-001",
        ];
        for stamp in stamps {
            jobs.submit("phone", "Phone", stamp, "FULL", &zip, true)
                .unwrap_or_else(|e| panic!("{e:?}"));
        }
        assert!(jobs.estimates(100).is_empty());
        assert_eq!(jobs.queue()[1].status.state, JobState::Queued);
        assert!(jobs.list("other").is_empty());
        assert!(matches!(jobs.delete_scan(stamps[1]), Err(JobError::Busy)));
        jobs.cancel("phone", stamps[3]).unwrap();
        // Simulate process loss: stop the child, leaving exactly the on-disk queue.
        jobs.stop_for_test();
        drop(jobs);
        let jobs = manager();
        assert_eq!(
            jobs.queue()
                .iter()
                .map(|j| j.status.stamp.as_str())
                .collect::<Vec<_>>(),
            stamps[..3]
        );
        wait_until_idle(&jobs);
        for stamp in &stamps[..3] {
            assert_eq!(jobs.status("phone", stamp).unwrap().state, JobState::Done);
            assert_eq!(jobs.scans().get(stamp).unwrap().runs.len(), 1);
        }
        assert!(jobs.scans().get(stamps[3]).is_none());
        let _ = fs::remove_dir_all(root);
    }

    #[cfg(unix)]
    #[test]
    fn preset_reaches_the_worker_and_is_never_mixed_up() {
        const STAMP: &str = "20261230-161207-308";
        let root = temp_dir("preset");
        let worker = write_fake_worker(
            &root,
            r#"echo '{"total_steps":30000}'; echo '{"stage":3,"step":100}'; sleep 0.3; printf "$4" > "$3""#,
        );
        let jobs = JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap();
        let zip = capture_zip_on_disk(&root);
        let start = |preset: &str| jobs.start_or_attach("phone", "Pixel", STAMP, preset, &zip);
        let result = || fs::read_to_string(jobs.result_path("phone", STAMP).unwrap()).unwrap();
        assert!(matches!(start("HUGE"), Err(JobError::BadPreset)));

        // A phone that lost the connection joins the run as it is, whatever it asks for.
        assert!(matches!(start("FULL"), Ok(StartOutcome::Started(_))));
        let Ok(StartOutcome::Attached(running)) = start("MAXIMUM") else {
            panic!("a running job must not start twice")
        };
        assert_eq!(running.preset, "FULL");
        wait_until_idle(&jobs);
        assert_eq!(result(), "FULL");

        // Nobody picked that one up. It answers the same question again, but not another one.
        assert!(matches!(start("FULL"), Ok(StartOutcome::Attached(_))));
        assert!(matches!(start("MAXIMUM"), Ok(StartOutcome::Started(_))));
        wait_until_idle(&jobs);
        assert_eq!(result(), "MAXIMUM");
        let done = jobs.status("phone", STAMP).unwrap();
        assert_eq!((done.step, done.total_steps), (30000, 30000));
        let runs = jobs.scans().get(STAMP).unwrap().runs;
        let presets: Vec<_> = runs.iter().map(|r| r.preset.as_deref()).collect();
        assert_eq!(presets, [Some("FULL"), Some("MAXIMUM")]);
        let _ = fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[test]
    fn cancelled_run_leaves_its_successor_alone() {
        const STAMP: &str = "20261230-161207-308";
        let root = temp_dir("successor");
        let worker = write_fake_worker(
            &root,
            "echo '{\"stage\":3,\"step\":1,\"splats\":1}'\nsleep 0.3\nls \"$1/images\" >/dev/null || exit 1\nprintf ok > \"$3\"",
        );
        let jobs = JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap();
        let zip = capture_zip_on_disk(&root);
        for _ in 0..5 {
            jobs.start_or_attach("phone", "Pixel", STAMP, "FULL", &zip)
                .unwrap_or_else(|e| panic!("{e:?}"));
            jobs.cancel("phone", STAMP).unwrap();
        }
        assert!(
            jobs.scans().list().is_empty(),
            "cancelled runs are not kept"
        );
        jobs.start_or_attach("phone", "Pixel", STAMP, "FULL", &zip)
            .unwrap_or_else(|e| panic!("{e:?}"));
        wait_until_idle(&jobs);
        let scan = jobs.scans().get(STAMP).unwrap();
        assert_eq!(scan.runs.len(), 1);
        assert_eq!(scan.runs[0].state, JobState::Done);
        let _ = fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[test]
    fn phone_and_browser_share_the_queue_but_keep_results_separate() {
        let root = temp_dir("variants");
        let worker = write_fake_worker(
            &root,
            r#"test -f "$1/transforms.json" || exit 1; sleep 0.15; printf "$4" > "$3""#,
        );
        let manager =
            || JobManager::new(&root, worker.clone(), vec![], 1, Duration::from_secs(30)).unwrap();
        let jobs = manager();
        let zip = capture_zip_on_disk(&root);
        let stamp = "20261230-114422-001";
        jobs.submit("phone", "Phone", stamp, "FULL", &zip, true)
            .unwrap_or_else(|e| panic!("{e:?}"));
        wait_until_idle(&jobs);
        let dir = root.join("scans").join(stamp);
        // Recreate the old layout from before #472, migrated on restart: old file names and an
        // unqualified output with a failed last attempt of a different preset.
        let legacy_ply = crate::legacy::LEGACY_SPLAT_FILE;
        let legacy_meta = crate::legacy::LEGACY_METADATA_FILE;
        fs::rename(dir.join("FULL/scan.ply"), dir.join(legacy_ply)).unwrap();
        let mut scan = jobs.scans().get(stamp).unwrap();
        scan.runs[0].preset = None;
        let mut failed = scan.runs[0].clone();
        failed.state = JobState::Failed;
        failed.preset = Some("MEDIUM".into());
        scan.runs.push(failed);
        fs::write(dir.join(legacy_meta), serde_json::to_vec(&scan).unwrap()).unwrap();
        drop(jobs);
        let jobs = manager();
        assert!(jobs.scans().variant(stamp, "FULL").is_some());
        assert!(jobs.scans().variant(stamp, "MEDIUM").is_none());
        jobs.submit("phone", "Phone", "20261230-114422-002", "FULL", &zip, true)
            .unwrap_or_else(|e| panic!("{e:?}"));
        jobs.develop_variant(stamp, "MEDIUM")
            .unwrap_or_else(|e| panic!("{e:?}"));
        assert_eq!(jobs.queue()[1].status.state, JobState::Queued);
        assert!(matches!(
            jobs.delete_variant(stamp, "FULL"),
            Err(JobError::Busy)
        ));
        jobs.cancel_scan(stamp).unwrap();
        wait_until_idle(&jobs);
        for p in ["MEDIUM", "MAXIMUM"] {
            jobs.develop_variant(stamp, p)
                .unwrap_or_else(|e| panic!("{e:?}"));
            wait_until_idle(&jobs);
            assert_eq!(
                fs::read_to_string(jobs.scans().variant(stamp, p).unwrap()).unwrap(),
                p
            );
        }
        assert_eq!(jobs.scans().get(stamp).unwrap().variants.len(), 3);
        assert!(jobs.scans().variant(stamp, "..").is_none());
        jobs.delete_variant(stamp, "MEDIUM").unwrap();
        assert_eq!(
            fs::read(jobs.result_path("phone", stamp).unwrap()).unwrap(),
            b"FULL"
        );
        assert!(jobs.list("browser").is_empty());
        assert_eq!(manager().scans().get(stamp).unwrap().variants.len(), 2);
        assert!(dir.join("capture/transforms.json").is_file());
        let _ = fs::remove_dir_all(root);
    }

    #[cfg(unix)]
    #[test]
    fn name_and_positions_survive_developing_again() {
        const STAMP: &str = "20261230-161207-308";
        let root = temp_dir("again");
        let sample = root.join("sample.ply");
        fs::write(&sample, crate::scan::tests::ply_of(&[[0.0; 3]; 200])).unwrap();
        // The second run fails, the third one succeeds with other positions.
        let worker = write_fake_worker(
            &root,
            &format!(
                r#"cd {}; echo x >> runs; N=$(wc -l < runs)
[ "$N" = 2 ] && {{ echo '{{"error":"bad"}}'; exit 1; }}
mkdir -p "$2/refined"; echo "$N" > "$2/refined/transforms.json"
cp sample.ply "$3""#,
                root.display()
            ),
        );
        let jobs = JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap();
        let zip = capture_zip_on_disk(&root);
        let dir = root.join("scans").join(STAMP);
        let develop = || {
            jobs.start_or_attach("phone", "Pixel", STAMP, "FULL", &zip)
                .unwrap_or_else(|e| panic!("{e:?}"));
            wait_until_idle(&jobs);
            let positions = fs::read_to_string(dir.join("FULL/aligned/transforms.json")).unwrap();
            positions.trim().to_string()
        };
        assert_eq!(develop(), "1");
        jobs.rename_scan(STAMP, "  Living \n space ").unwrap();
        let picture = jobs.scans().cover(STAMP).unwrap();
        assert!(fs::read(&picture).unwrap().starts_with(b"\x89PNG"));

        jobs.cancel("phone", STAMP).unwrap();
        assert_eq!(develop(), "1", "a failed run changes nothing");
        assert!(picture.is_file());
        jobs.cancel("phone", STAMP).unwrap();
        assert_eq!(develop(), "3");
        assert!(!picture.is_file(), "drawn again for the new scan");
        let scan = jobs.scans().get(STAMP).unwrap();
        assert_eq!(scan.runs.len(), 3);
        assert_eq!(scan.name.as_deref(), Some("Living space"));

        let file = fs::File::create(root.join("all.zip")).unwrap();
        jobs.scans().zip(STAMP, file).unwrap();
        let all = zip::ZipArchive::new(fs::File::open(root.join("all.zip")).unwrap()).unwrap();
        let mut names: Vec<&str> = all.file_names().collect();
        names.sort();
        assert_eq!(
            names,
            [
                "FULL/aligned/transforms.json",
                "FULL/scan.ply",
                "capture/depth.bin.gz",
                "capture/images/frame_0000.jpg",
                "capture/points3d.ply",
                "capture/transforms.json",
                "scan.json",
            ]
            .map(|n| format!("{STAMP}/{n}"))
        );
        jobs.rename_scan(STAMP, " ").unwrap();
        assert_eq!(jobs.scans().get(STAMP).unwrap().name, None);
        assert!(jobs.rename_scan("20261230-161207-309", "x").is_err());
        let _ = fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[test]
    fn page_shows_a_scan_while_its_photos_arrive() {
        let root = temp_dir("upload");
        let worker = write_fake_worker(&root, "sleep 5");
        let tls = load_or_create_tls(&root).unwrap();
        let ctx = Arc::new(ServerContext {
            display_name: "UploadPC".into(),
            auth: AuthStore::new(root.clone()),
            jobs: JobManager::new(&root, worker, vec![], 1, Duration::from_secs(30)).unwrap(),
            tmp_dir: root.join("tmp"),
            last_seen: Default::default(),
            uploads: Default::default(),
        });
        let (code, _) = ctx.auth.create_pair_code().unwrap();
        let (token, _) = ctx.auth.redeem_pair_code(&code, "Pixel").unwrap();
        let srv = start_server("127.0.0.1:0", tls, Arc::clone(&ctx)).unwrap();
        let zip = valid_capture_zip();
        let half = zip.len() / 2;
        let begin = || {
            let mut phone = tls_connect(srv.local_addr, &srv.cert_fingerprint_hex).unwrap();
            write!(phone, "PUT /v1/jobs/20261230-161207-308 HTTP/1.1\r\nAuthorization: Bearer {token}\r\nContent-Length: {}\r\n\r\n", zip.len()).unwrap();
            phone.write_all(&zip[..half]).unwrap();
            phone.flush().unwrap();
            phone
        };
        let received = || {
            let list = ctx.uploads.lock().unwrap();
            list.first()
                .map(|u| u.received_bytes.load(std::sync::atomic::Ordering::Relaxed))
        };
        let wait_for = |expected: Option<u64>| {
            for _ in 0..100 {
                if received() == expected {
                    return;
                }
                thread::sleep(Duration::from_millis(20));
            }
            panic!("expected {expected:?}, got {:?}", received());
        };

        // A lost connection leaves nothing behind.
        let lost = begin();
        wait_for(Some(half as u64));
        assert!(ctx.jobs.current().is_none());
        drop(lost);
        wait_for(None);

        // A complete one hands over to the job without a gap.
        let mut phone = begin();
        wait_for(Some(half as u64));
        phone.write_all(&zip[half..]).unwrap();
        phone.flush().unwrap();
        while received().is_some() {
            thread::sleep(Duration::from_millis(1));
        }
        assert_eq!(ctx.jobs.current().unwrap().device_name, "Pixel");
        drop(srv);
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn page_answers_only_itself() {
        let root = temp_dir("web");
        let tls = load_or_create_tls(&root).unwrap();
        let ctx = Arc::new(ServerContext {
            display_name: "WebPC".into(),
            auth: AuthStore::new(root.clone()),
            jobs: JobManager::new(&root, "none".into(), vec![], 1, Duration::from_secs(1)).unwrap(),
            tmp_dir: root.join("tmp"),
            last_seen: Default::default(),
            uploads: Default::default(),
        });
        let phones = start_server("127.0.0.1:0", tls, Arc::clone(&ctx)).unwrap();
        let web = start_web(
            0,
            WebContext {
                server: Arc::clone(&ctx),
                phone_port: phones.local_addr.port(),
                cert_fingerprint_hex: phones.cert_fingerprint_hex.clone(),
            },
        )
        .unwrap();
        assert!(web.local_addr.ip().is_loopback());
        let host = format!("127.0.0.1:{}", web.local_addr.port());
        let send = |method: &str, path: &str, headers: &str| -> (u16, String) {
            let mut s = TcpStream::connect(web.local_addr).unwrap();
            write!(s, "{method} {path} HTTP/1.1\r\n{headers}\r\n").unwrap();
            let mut raw = Vec::new();
            let _ = s.read_to_end(&mut raw);
            let text = String::from_utf8_lossy(&raw).into_owned();
            let status = text.split(' ').nth(1).unwrap().parse().unwrap();
            (status, text.split_once("\r\n\r\n").unwrap().1.to_string())
        };
        let own = format!("Host: {host}\r\nOrigin: http://{host}\r\n");

        // Reading: only our own address, and other sites may link here but not embed or fetch.
        assert_eq!(send("GET", "/", &format!("Host: {host}\r\n")).0, 200);
        assert_eq!(send("GET", "/", "Host: evil.example\r\n").0, 403);
        assert_eq!(send("GET", "/", "").0, 403);
        for (site, mode, dest, status) in [
            ("same-origin", "cors", "empty", 200),
            ("same-site", "cors", "empty", 403),
            ("cross-site", "no-cors", "image", 403),
            ("cross-site", "navigate", "iframe", 403),
            ("cross-site", "navigate", "document", 200),
        ] {
            let headers = format!("Host: {host}\r\nSec-Fetch-Site: {site}\r\nSec-Fetch-Mode: {mode}\r\nSec-Fetch-Dest: {dest}\r\n");
            assert_eq!(
                send("GET", "/api/state", &headers).0,
                status,
                "{site} {dest}"
            );
        }

        // Changing something needs our own origin.
        for origin in ["", "Origin: http://127.0.0.1:3000\r\n", "Origin: null\r\n"] {
            let headers = format!("Host: {host}\r\n{origin}");
            assert_eq!(send("POST", "/api/pair", &headers).0, 403, "{origin}");
        }

        // The code from the page pairs a phone, which then shows up and can be removed.
        let (status, body) = send("POST", "/api/pair", &own);
        assert_eq!(status, 200);
        let pair: serde_json::Value = serde_json::from_str(&body).unwrap();
        let uri = pair["uri"].as_str().unwrap();
        assert!(uri.starts_with("scan3d://pair?"));
        assert!(uri.contains(&format!("&port={}&", phones.local_addr.port())));
        assert!(uri.contains(&phones.cert_fingerprint_hex));
        assert!(pair["qr"].as_str().unwrap().contains("<svg"));
        let code = uri
            .split("code=")
            .nth(1)
            .unwrap()
            .split('&')
            .next()
            .unwrap();
        let (_, device) = ctx.auth.redeem_pair_code(code, "Pixel 9 Pro").unwrap();
        let (_, body) = send("GET", "/api/state", &own);
        assert!(body.contains("Pixel 9 Pro") && !body.contains(&device.token_sha256));
        let path = format!("/api/devices/{}", device.token_id);
        assert_eq!(send("DELETE", &path, &own).0, 200);
        assert_eq!(ctx.auth.paired_count(), 0);

        // Paths never leave the scans folder.
        for path in ["/scans/../scan.ply", "/scans/%2e%2e/cover", "/scan/x"] {
            assert_eq!(send("GET", path, &own).0, 404, "{path}");
        }
        assert_eq!(send("DELETE", "/api/scans/..", &own).0, 404);

        // A scan without a 3D view shows its photo and can be named, but only from the page.
        let scan = "20261230-161207-308";
        let folder = root.join("scans").join(scan);
        fs::create_dir_all(folder.join("capture/images")).unwrap();
        fs::write(folder.join("capture/images/a.jpg"), b"photo").unwrap();
        let known = format!(
            r#"{{"stamp":"{scan}","device_name":"Pixel","photos":1,"photo_bytes":5,"scan_bytes":0,"cover":{{"file":"images/a.jpg","turn":90}},"runs":[]}}"#
        );
        fs::write(folder.join("scan.json"), known).unwrap();
        let path = format!("/api/scans/{scan}/name");
        let body = r#"{"name":"Büro"}"#;
        let with = |headers: &str| format!("{headers}Content-Length: {}\r\n", body.len());
        let rename = |headers: &str, body: &str| {
            let mut s = TcpStream::connect(web.local_addr).unwrap();
            write!(s, "PUT {path} HTTP/1.1\r\n{headers}\r\n{body}").unwrap();
            let mut raw = Vec::new();
            let _ = s.read_to_end(&mut raw);
            String::from_utf8_lossy(&raw)[9..12].to_string()
        };
        assert_eq!(rename(&with(&format!("Host: {host}\r\n")), body), "403");
        assert_eq!(rename(&own, ""), "400");
        assert_eq!(rename(&with(&own), body), "200");
        assert!(send("GET", "/api/state", &own).1.contains("Büro"));
        let files = format!("/scans/{scan}");
        for (file, status) in [
            ("cover", 200),
            ("images/a.jpg", 200),
            ("images/scan.json", 404),
            ("images/..", 404),
            ("scan.bin", 404),
            ("scan.zip", 200),
        ] {
            assert_eq!(
                send("GET", &format!("{files}/{file}"), &own).0,
                status,
                "{file}"
            );
        }
        // Legacy compatibility read path (#472): old bookmarks and page URLs still work.
        assert_eq!(send("GET", &format!("/api/rooms/{scan}"), &own).0, 200);
        assert_eq!(send("GET", &format!("/rooms/{scan}/cover"), &own).0, 200);
        assert_eq!(fs::read_dir(root.join("tmp")).unwrap().count(), 0);
        drop(web);
        drop(phones);
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn viewer_blocks_dns_rebinding_and_bad_token() {
        let root = temp_dir("viewer");
        let ply = root.join("scan.ply");
        fs::write(&ply, crate::scan::tests::ply_of(&[[0.0; 3]])).unwrap();
        let mut vh = start_viewer(&ply).unwrap();
        let port = vh.local_addr.port();

        let send = |host: &str, path: &str| -> String {
            let mut s = TcpStream::connect(vh.local_addr).unwrap();
            write!(
                s,
                "GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n"
            )
            .unwrap();
            let mut out = Vec::new();
            let _ = s.read_to_end(&mut out);
            String::from_utf8_lossy(&out).into_owned()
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
            &format!("/scan.bin?t={}", vh.token)
        )
        .starts_with("HTTP/1.1 200"));

        vh.stop();
        let _ = fs::remove_dir_all(&root);
    }
}
