use crate::archive::{check_free_disk_space, extract_capture_zip};
use crate::auth::now_unix;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

pub const FULL_STEPS: u32 = 4500;
pub const RESULT_TTL_SECS: u64 = 24 * 60 * 60;
pub const DEFAULT_MIN_FREE_BYTES: u64 = 1500 * 1024 * 1024;
pub const DEFAULT_JOB_TIMEOUT_SECS: u64 = 30 * 60;

pub fn is_valid_stamp(stamp: &str) -> bool {
    let b = stamp.as_bytes();
    if b.len() != 19 {
        return false;
    }
    b.iter().enumerate().all(|(i, &c)| match i {
        8 | 15 => c == b'-',
        _ => c.is_ascii_digit(),
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum JobState {
    Running,
    Done,
    Failed,
    Cancelled,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JobStatus {
    pub stamp: String,
    pub state: JobState,
    pub stage: u32,
    pub step: u32,
    pub total_steps: u32,
    pub splats: u32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub summary: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

struct JobRecord {
    owner_token_id: String,
    status: JobStatus,
    dir: PathBuf,
    updated_at: u64,
}

struct ActiveWorker {
    key: String,
    child: Arc<Mutex<Child>>,
    stdin: Option<ChildStdin>,
    inhibitor: Option<Child>,
}

impl ActiveWorker {
    fn terminate(&mut self) {
        self.stdin.take();
        if let Ok(mut child) = self.child.lock() {
            let _ = child.kill();
            let _ = child.wait();
        }
        if let Some(mut inh) = self.inhibitor.take() {
            let _ = inh.kill();
            let _ = inh.wait();
        }
    }
}

#[derive(Debug)]
pub enum JobError {
    BadStamp,
    Busy,
    NoSpace(String),
    BadArchive(String),
    NotFound,
    NotReady,
    Internal(String),
}

pub enum StartOutcome {
    Started(JobStatus),
    Attached(JobStatus),
}

#[derive(Clone)]
pub struct JobManager {
    inner: Arc<JobManagerInner>,
}

struct JobManagerInner {
    jobs_root: PathBuf,
    worker_bin: PathBuf,
    worker_extra_args: Vec<String>,
    min_free_bytes: u64,
    job_timeout: Duration,
    state: Mutex<ManagerState>,
}

struct ManagerState {
    jobs: HashMap<String, JobRecord>,
    active: Option<ActiveWorker>,
}

impl Drop for JobManagerInner {
    fn drop(&mut self) {
        if let Ok(mut st) = self.state.lock() {
            if let Some(mut w) = st.active.take() {
                w.terminate();
            }
        }
    }
}

#[derive(Deserialize)]
struct WorkerMessage {
    stage: Option<u32>,
    step: Option<u32>,
    splats: Option<u32>,
    summary: Option<String>,
    error: Option<String>,
}

impl JobManager {
    pub fn new(
        data_dir: &Path,
        worker_bin: PathBuf,
        worker_extra_args: Vec<String>,
        min_free_bytes: u64,
        job_timeout: Duration,
    ) -> Result<Self, String> {
        let jobs_root = data_dir.join("jobs");
        fs::create_dir_all(&jobs_root).map_err(|e| e.to_string())?;
        // Clean up any orphaned directories left over from an earlier crash or old runs.
        if let Ok(entries) = fs::read_dir(&jobs_root) {
            for entry in entries.flatten() {
                let _ = fs::remove_dir_all(entry.path());
            }
        }
        Ok(Self {
            inner: Arc::new(JobManagerInner {
                jobs_root,
                worker_bin,
                worker_extra_args,
                min_free_bytes,
                job_timeout,
                state: Mutex::new(ManagerState {
                    jobs: HashMap::new(),
                    active: None,
                }),
            }),
        })
    }

    pub fn health(&self, owner_token_id: &str) -> (bool, Option<String>) {
        self.cleanup_expired();
        let st = self.inner.state.lock().unwrap();
        let busy = st.active.is_some();
        let my_running = st
            .jobs
            .values()
            .find(|r| r.owner_token_id == owner_token_id && r.status.state == JobState::Running)
            .map(|r| r.status.stamp.clone());
        (busy, my_running)
    }

    pub fn status(&self, owner_token_id: &str, stamp: &str) -> Result<JobStatus, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        self.cleanup_expired();
        let key = job_key(owner_token_id, stamp);
        let st = self.inner.state.lock().unwrap();
        st.jobs
            .get(&key)
            .map(|r| r.status.clone())
            .ok_or(JobError::NotFound)
    }

    /// Idempotent job start: if the same token already has a running or finished job for `stamp`,
    /// attaches to it without starting a duplicate. If another job is running, returns `Busy`.
    pub fn start_or_attach(
        &self,
        owner_token_id: &str,
        stamp: &str,
        zip_path: &Path,
    ) -> Result<StartOutcome, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        self.cleanup_expired();
        let key = job_key(owner_token_id, stamp);

        // Fast check under lock before touching disk.
        {
            let mut st = self.inner.state.lock().unwrap();
            if let Some(existing) = st.jobs.get(&key) {
                if matches!(existing.status.state, JobState::Running | JobState::Done) {
                    return Ok(StartOutcome::Attached(existing.status.clone()));
                }
            }
            if st.active.is_some() {
                return Err(JobError::Busy);
            }
            // Clear any earlier failed/cancelled record for this stamp.
            if let Some(old) = st.jobs.remove(&key) {
                let _ = fs::remove_dir_all(&old.dir);
            }
        }

        check_free_disk_space(&self.inner.jobs_root, self.inner.min_free_bytes)
            .map_err(|e| JobError::NoSpace(e.to_string()))?;

        let job_dir = self.inner.jobs_root.join(&key);
        let _ = fs::remove_dir_all(&job_dir);
        let capture_dir = job_dir.join("capture");
        let work_dir = job_dir.join("work");
        let output_ply = job_dir.join("result.ply");
        fs::create_dir_all(&work_dir).map_err(|e| JobError::Internal(e.to_string()))?;

        if let Err(err) = extract_capture_zip(zip_path, &capture_dir) {
            let _ = fs::remove_dir_all(&job_dir);
            return Err(JobError::BadArchive(err));
        }

        // Re-check busy and spawn under lock so two concurrent PUTs cannot both launch a GPU job.
        let mut st = self.inner.state.lock().unwrap();
        if let Some(existing) = st.jobs.get(&key) {
            if matches!(existing.status.state, JobState::Running | JobState::Done) {
                return Ok(StartOutcome::Attached(existing.status.clone()));
            }
        }
        if st.active.is_some() {
            let _ = fs::remove_dir_all(&job_dir);
            return Err(JobError::Busy);
        }

        let mut cmd = Command::new(&self.inner.worker_bin);
        for extra in &self.inner.worker_extra_args {
            cmd.arg(extra);
        }
        cmd.arg(&capture_dir)
            .arg(&work_dir)
            .arg(&output_ply)
            .arg("FULL")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit());

        let mut child = match cmd.spawn() {
            Ok(c) => c,
            Err(e) => {
                let _ = fs::remove_dir_all(&job_dir);
                return Err(JobError::Internal(format!(
                    "could not start worker '{}': {e}",
                    self.inner.worker_bin.display()
                )));
            }
        };

        let stdin = child.stdin.take();
        let stdout = child.stdout.take();
        let child_arc = Arc::new(Mutex::new(child));
        let inhibitor = spawn_standby_inhibitor(self.inner.job_timeout.as_secs().max(60));

        let initial = JobStatus {
            stamp: stamp.to_string(),
            state: JobState::Running,
            stage: 1,
            step: 0,
            total_steps: FULL_STEPS,
            splats: 0,
            summary: None,
            error: None,
        };
        st.jobs.insert(
            key.clone(),
            JobRecord {
                owner_token_id: owner_token_id.to_string(),
                status: initial.clone(),
                dir: job_dir.clone(),
                updated_at: now_unix(),
            },
        );
        st.active = Some(ActiveWorker {
            key: key.clone(),
            child: Arc::clone(&child_arc),
            stdin,
            inhibitor,
        });
        drop(st);

        let inner = Arc::clone(&self.inner);
        let key_bg = key;
        thread::spawn(move || {
            monitor_worker(inner, key_bg, child_arc, stdout, job_dir, output_ply);
        });

        Ok(StartOutcome::Started(initial))
    }

    pub fn cancel(&self, owner_token_id: &str, stamp: &str) -> Result<JobStatus, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        let key = job_key(owner_token_id, stamp);
        let mut st = self.inner.state.lock().unwrap();
        if let Some(active) = st.active.as_mut() {
            if active.key == key {
                active.terminate();
                st.active = None;
            }
        }
        let rec = st.jobs.get_mut(&key).ok_or(JobError::NotFound)?;
        rec.status.state = JobState::Cancelled;
        rec.updated_at = now_unix();
        let dir = rec.dir.clone();
        let status = rec.status.clone();
        drop(st);
        let _ = fs::remove_dir_all(&dir);
        Ok(status)
    }

    pub fn result_path(&self, owner_token_id: &str, stamp: &str) -> Result<PathBuf, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        self.cleanup_expired();
        let key = job_key(owner_token_id, stamp);
        let st = self.inner.state.lock().unwrap();
        let rec = st.jobs.get(&key).ok_or(JobError::NotFound)?;
        if rec.status.state != JobState::Done {
            return Err(JobError::NotReady);
        }
        let ply = rec.dir.join("result.ply");
        if !ply.exists() {
            return Err(JobError::NotFound);
        }
        Ok(ply)
    }

    pub fn delete(&self, owner_token_id: &str, stamp: &str) -> Result<(), JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        let key = job_key(owner_token_id, stamp);
        let mut st = self.inner.state.lock().unwrap();
        if let Some(active) = st.active.as_mut() {
            if active.key == key {
                active.terminate();
                st.active = None;
            }
        }
        let rec = st.jobs.remove(&key).ok_or(JobError::NotFound)?;
        drop(st);
        let _ = fs::remove_dir_all(&rec.dir);
        Ok(())
    }

    pub fn cleanup_expired(&self) {
        let now = now_unix();
        let mut st = self.inner.state.lock().unwrap();
        let expired: Vec<String> = st
            .jobs
            .iter()
            .filter(|(_, r)| {
                r.status.state != JobState::Running
                    && now.saturating_sub(r.updated_at) > RESULT_TTL_SECS
            })
            .map(|(k, _)| k.clone())
            .collect();
        for k in expired {
            if let Some(rec) = st.jobs.remove(&k) {
                let _ = fs::remove_dir_all(&rec.dir);
            }
        }
    }
}

fn job_key(owner_token_id: &str, stamp: &str) -> String {
    format!("{owner_token_id}_{stamp}")
}

fn spawn_standby_inhibitor(seconds: u64) -> Option<Child> {
    #[cfg(target_os = "linux")]
    {
        Command::new("systemd-inhibit")
            .args([
                "--what=idle:sleep",
                "--mode=block",
                "--why=Developing 3D room scan",
                "sleep",
                &seconds.to_string(),
            ])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .ok()
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = seconds;
        None
    }
}

fn monitor_worker(
    inner: Arc<JobManagerInner>,
    key: String,
    child_arc: Arc<Mutex<Child>>,
    stdout: Option<std::process::ChildStdout>,
    job_dir: PathBuf,
    output_ply: PathBuf,
) {
    let started = Instant::now();
    let timeout = inner.job_timeout;
    let child_for_watchdog = Arc::clone(&child_arc);
    let inner_for_watchdog = Arc::clone(&inner);
    let key_for_watchdog = key.clone();

    // Watchdog thread enforces max runtime so a hung GPU driver cannot hold the slot forever.
    thread::spawn(move || loop {
        thread::sleep(Duration::from_secs(1));
        let still_mine = {
            let st = inner_for_watchdog.state.lock().unwrap();
            st.active
                .as_ref()
                .is_some_and(|a| a.key == key_for_watchdog)
        };
        if !still_mine {
            return;
        }
        if started.elapsed() >= timeout {
            if let Ok(mut c) = child_for_watchdog.lock() {
                let _ = c.kill();
            }
            return;
        }
    });

    let mut summary: Option<String> = None;
    let mut worker_error: Option<String> = None;
    if let Some(out) = stdout {
        let reader = BufReader::new(out);
        for line in reader.lines().map_while(Result::ok) {
            if let Ok(msg) = serde_json::from_str::<WorkerMessage>(&line) {
                if let Some(s) = msg.summary {
                    summary = Some(s);
                }
                if let Some(e) = msg.error {
                    worker_error = Some(e);
                }
                let mut st = inner.state.lock().unwrap();
                if let Some(rec) = st.jobs.get_mut(&key) {
                    if rec.status.state == JobState::Running {
                        if let Some(stage) = msg.stage {
                            rec.status.stage = stage;
                        }
                        if let Some(step) = msg.step {
                            rec.status.step = step;
                        }
                        if let Some(splats) = msg.splats {
                            rec.status.splats = splats;
                        }
                        rec.updated_at = now_unix();
                    }
                }
            }
        }
    }

    let exit_ok = child_arc
        .lock()
        .ok()
        .and_then(|mut c| c.wait().ok())
        .is_some_and(|s| s.success());
    let timed_out = started.elapsed() >= timeout;

    // Delete raw photos and intermediate files immediately once worker finishes.
    let _ = fs::remove_dir_all(job_dir.join("capture"));
    let _ = fs::remove_dir_all(job_dir.join("work"));

    let mut st = inner.state.lock().unwrap();
    if let Some(mut active) = st.active.take() {
        if active.key == key {
            if let Some(mut inh) = active.inhibitor.take() {
                let _ = inh.kill();
                let _ = inh.wait();
            }
        } else {
            st.active = Some(active);
        }
    }
    if let Some(rec) = st.jobs.get_mut(&key) {
        if rec.status.state == JobState::Running {
            if exit_ok && output_ply.exists() && !timed_out {
                rec.status.state = JobState::Done;
                rec.status.stage = 4;
                rec.status.step = FULL_STEPS;
                rec.status.summary = summary;
            } else {
                rec.status.state = JobState::Failed;
                rec.status.error = Some(if timed_out {
                    "job timed out".to_string()
                } else {
                    worker_error.unwrap_or_else(|| "worker exited with error".to_string())
                });
                let _ = fs::remove_file(&output_ply);
            }
            rec.updated_at = now_unix();
        }
    }
}
