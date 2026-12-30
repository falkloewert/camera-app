use rcgen::{CertificateParams, KeyPair, PKCS_ECDSA_P256_SHA256};
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use rustls::ServerConfig;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::fs;
use std::io::BufReader;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

pub const PAIR_CODE_TTL_SECS: u64 = 300;

pub fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

pub fn random_hex(bytes: usize) -> Result<String, String> {
    let mut buf = vec![0u8; bytes];
    getrandom::getrandom(&mut buf).map_err(|e| format!("rng failed: {e}"))?;
    Ok(hex::encode(buf))
}

pub fn sha256_hex(data: &[u8]) -> String {
    let mut h = Sha256::new();
    h.update(data);
    hex::encode(h.finalize())
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn write_private_file(path: &Path, content: &[u8]) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, content).map_err(|e| e.to_string())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600));
    }
    fs::rename(&tmp, path).map_err(|e| e.to_string())?;
    Ok(())
}

pub struct TlsIdentity {
    pub server_config: Arc<ServerConfig>,
    pub cert_fingerprint_hex: String,
    pub cert_der: Vec<u8>,
}

/// Loads or creates a local self-signed ECDSA P-256 TLS certificate in `data_dir`.
pub fn load_or_create_tls(data_dir: &Path) -> Result<TlsIdentity, String> {
    fs::create_dir_all(data_dir).map_err(|e| e.to_string())?;
    let cert_path = data_dir.join("cert.pem");
    let key_path = data_dir.join("key.pem");

    if !cert_path.exists() || !key_path.exists() {
        let mut params = CertificateParams::new(vec!["room-companion.local".to_string()])
            .map_err(|e| e.to_string())?;
        params
            .distinguished_name
            .push(rcgen::DnType::CommonName, "room-companion");
        let key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).map_err(|e| e.to_string())?;
        let cert = params.self_signed(&key_pair).map_err(|e| e.to_string())?;
        write_private_file(&cert_path, cert.pem().as_bytes())?;
        write_private_file(&key_path, key_pair.serialize_pem().as_bytes())?;
    }

    let cert_pem = fs::read(&cert_path).map_err(|e| format!("read cert: {e}"))?;
    let key_pem = fs::read(&key_path).map_err(|e| format!("read key: {e}"))?;

    let certs: Vec<CertificateDer<'static>> =
        rustls_pemfile::certs(&mut BufReader::new(&*cert_pem))
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| format!("parse cert: {e}"))?;
    let first_cert = certs.first().ok_or("no cert in cert.pem")?;
    let cert_der = first_cert.as_ref().to_vec();
    let cert_fingerprint_hex = sha256_hex(&cert_der);

    let key: PrivateKeyDer<'static> = rustls_pemfile::private_key(&mut BufReader::new(&*key_pem))
        .map_err(|e| format!("parse key: {e}"))?
        .ok_or("no private key in key.pem")?;

    #[allow(deprecated)]
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let server_config = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| format!("tls versions: {e}"))?
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map_err(|e| format!("tls config: {e}"))?;

    Ok(TlsIdentity {
        server_config: Arc::new(server_config),
        cert_fingerprint_hex,
        cert_der,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairCodeFile {
    pub code_sha256: String,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairedDevice {
    pub token_id: String,
    pub token_sha256: String,
    pub device_name: String,
    pub created_at: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct PairedStoreFile {
    devices: Vec<PairedDevice>,
}

pub struct AuthStore {
    data_dir: PathBuf,
    /// Phones and the browser page both change the list of devices.
    changing: Mutex<()>,
}

impl AuthStore {
    pub fn new(data_dir: PathBuf) -> Self {
        Self {
            data_dir,
            changing: Mutex::new(()),
        }
    }

    fn pair_code_path(&self) -> PathBuf {
        self.data_dir.join("pair_code.json")
    }

    fn paired_path(&self) -> PathBuf {
        self.data_dir.join("paired.json")
    }

    /// Creates a fresh 128-bit one-time pairing code valid for 5 minutes and persists its hash.
    pub fn create_pair_code(&self) -> Result<(String, u64), String> {
        let code = random_hex(16)?; // 128 bits
        let expires_at = now_unix() + PAIR_CODE_TTL_SECS;
        let record = PairCodeFile {
            code_sha256: sha256_hex(code.as_bytes()),
            expires_at,
        };
        let bytes = serde_json::to_vec_pretty(&record).map_err(|e| e.to_string())?;
        write_private_file(&self.pair_code_path(), &bytes)?;
        Ok((code, expires_at))
    }

    /// Exchanges a valid, unexpired one-time pairing code for a 256-bit bearer token.
    /// Consumes the pairing code immediately on success.
    pub fn redeem_pair_code(
        &self,
        code: &str,
        device_name: &str,
    ) -> Result<(String, PairedDevice), String> {
        let path = self.pair_code_path();
        let raw = fs::read_to_string(&path).map_err(|_| "no active pairing code".to_string())?;
        let record: PairCodeFile =
            serde_json::from_str(&raw).map_err(|_| "corrupt pairing code".to_string())?;
        if now_unix() > record.expires_at {
            let _ = fs::remove_file(&path);
            return Err("pairing code expired".to_string());
        }
        let got_hash = sha256_hex(code.trim().as_bytes());
        if !constant_time_eq(got_hash.as_bytes(), record.code_sha256.as_bytes()) {
            return Err("invalid pairing code".to_string());
        }
        // Single-use: remove immediately once matched.
        let _ = fs::remove_file(&path);

        let token = random_hex(32)?; // 256 bits
        let token_id = random_hex(8)?;
        let clean_name: String = device_name
            .trim()
            .chars()
            .filter(|c| !c.is_control())
            .take(64)
            .collect();
        let device = PairedDevice {
            token_id,
            token_sha256: sha256_hex(token.as_bytes()),
            device_name: if clean_name.is_empty() {
                "Android".to_string()
            } else {
                clean_name
            },
            created_at: now_unix(),
        };
        let _guard = self.changing.lock().unwrap();
        let mut store = self.load_paired();
        store.devices.push(device.clone());
        self.save_paired(&store)?;
        Ok((token, device))
    }

    pub fn verify_token(&self, bearer: &str) -> Option<PairedDevice> {
        let hash = sha256_hex(bearer.trim().as_bytes());
        let store = self.load_paired();
        store
            .devices
            .into_iter()
            .find(|d| constant_time_eq(d.token_sha256.as_bytes(), hash.as_bytes()))
    }

    pub fn revoke_token(&self, bearer: &str) -> Result<bool, String> {
        let hash = sha256_hex(bearer.trim().as_bytes());
        self.remove_where(|d| constant_time_eq(d.token_sha256.as_bytes(), hash.as_bytes()))
    }

    pub fn revoke_device(&self, token_id: &str) -> Result<bool, String> {
        self.remove_where(|d| d.token_id == token_id)
    }

    fn remove_where(&self, gone: impl Fn(&PairedDevice) -> bool) -> Result<bool, String> {
        let _guard = self.changing.lock().unwrap();
        let mut store = self.load_paired();
        let before = store.devices.len();
        store.devices.retain(|d| !gone(d));
        if store.devices.len() == before {
            return Ok(false);
        }
        self.save_paired(&store)?;
        Ok(true)
    }

    pub fn devices(&self) -> Vec<PairedDevice> {
        self.load_paired().devices
    }

    pub fn forget_all(&self) -> Result<usize, String> {
        let store = self.load_paired();
        let n = store.devices.len();
        let _ = fs::remove_file(self.pair_code_path());
        self.save_paired(&PairedStoreFile::default())?;
        Ok(n)
    }

    pub fn paired_count(&self) -> usize {
        self.devices().len()
    }

    fn load_paired(&self) -> PairedStoreFile {
        fs::read_to_string(self.paired_path())
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default()
    }

    fn save_paired(&self, store: &PairedStoreFile) -> Result<(), String> {
        let bytes = serde_json::to_vec_pretty(store).map_err(|e| e.to_string())?;
        write_private_file(&self.paired_path(), &bytes)
    }
}
