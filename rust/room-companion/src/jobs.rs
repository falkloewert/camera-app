use crate::archive::{check_free_disk_space, extract_capture_zip};
use crate::auth::now_unix;
use crate::metrics::{Meter, Sample};
use crate::rooms::{RoomStore, Run};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

/// What the phone may ask for, lowest quality first. The settings behind the names are in rust/room-develop.
pub const PRESETS: [&str; 3] = ["FULL", "MEDIUM", "MAXIMUM"];
pub const RESULT_TTL_SECS: u64 = 24 * 60 * 60;
pub const DEFAULT_MIN_FREE_BYTES: u64 = 1500 * 1024 * 1024;
pub const DEFAULT_JOB_TIMEOUT_SECS: u64 = 90 * 60;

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
    pub preset: String,
    pub state: JobState,
    pub stage: u32,
    pub step: u32,
    /// 0 until the worker has reported it, long before training starts.
    pub total_steps: u32,
    pub splats: u32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub summary: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

/// What is developing right now, for the browser page.
#[derive(Debug, Clone, Serialize)]
pub struct CurrentJob {
    pub device_name: String,
    pub started_at: u64,
    pub status: JobStatus,
    pub latest: Option<Sample>,
}

struct JobRecord {
    owner_token_id: String,
    device_name: String,
    started_at: u64,
    status: JobStatus,
    dir: PathBuf,
    updated_at: u64,
}

struct ActiveWorker {
    key: String,
    child: Arc<Mutex<Child>>,
    stdin: Option<ChildStdin>,
    inhibitor: Option<Child>,
    samples: Arc<Mutex<Vec<Sample>>>,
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
    BadPreset,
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
    rooms: RoomStore,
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
    total_steps: Option<u32>,
    splats: Option<u32>,
    summary: Option<String>,
    error: Option<String>,
}

impl JobManager {
    pub fn new(
        storage_dir: &Path,
        worker_bin: PathBuf,
        worker_extra_args: Vec<String>,
        min_free_bytes: u64,
        job_timeout: Duration,
    ) -> Result<Self, String> {
        let jobs_root = storage_dir.join("jobs");
        fs::create_dir_all(&jobs_root).map_err(|e| e.to_string())?;
        // Clean up any orphaned directories left over from an earlier crash or old runs.
        if let Ok(entries) = fs::read_dir(&jobs_root) {
            for entry in entries.flatten() {
                let _ = fs::remove_dir_all(entry.path());
            }
        }
        let rooms = RoomStore::new(storage_dir).map_err(|e| e.to_string())?;
        Ok(Self {
            inner: Arc::new(JobManagerInner {
                jobs_root,
                rooms,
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

    pub fn rooms(&self) -> &RoomStore {
        &self.inner.rooms
    }

    pub fn current(&self) -> Option<CurrentJob> {
        let st = self.inner.state.lock().unwrap();
        let active = st.active.as_ref()?;
        let rec = st.jobs.get(&active.key)?;
        let latest = active.samples.lock().unwrap().last().copied();
        Some(CurrentJob {
            device_name: rec.device_name.clone(),
            started_at: rec.started_at,
            status: rec.status.clone(),
            latest,
        })
    }

    pub fn rename_room(&self, stamp: &str, name: &str) -> Result<(), JobError> {
        // A run that ends now writes the same file.
        let _state = self.inner.state.lock().unwrap();
        match self.inner.rooms.rename(stamp, name) {
            Ok(true) => Ok(()),
            Ok(false) => Err(JobError::NotFound),
            Err(e) => Err(JobError::Internal(e.to_string())),
        }
    }

    /// Deletes a kept room with its photos. A finished job for the same scan goes too, otherwise its result would
    /// keep occupying the disk and a new Develop would attach to it instead of bringing the room back.
    pub fn delete_room(&self, stamp: &str) -> Result<(), JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        let mut st = self.inner.state.lock().unwrap();
        let of_scan: Vec<String> = st
            .jobs
            .iter()
            .filter(|(_, r)| r.status.stamp == stamp)
            .map(|(k, _)| k.clone())
            .collect();
        if of_scan
            .iter()
            .any(|k| st.jobs[k].status.state == JobState::Running)
        {
            return Err(JobError::Busy);
        }
        match self.inner.rooms.delete(stamp) {
            Ok(true) => {}
            Ok(false) => return Err(JobError::NotFound),
            Err(e) => return Err(JobError::Internal(e.to_string())),
        }
        for key in of_scan {
            if let Some(rec) = st.jobs.remove(&key) {
                let _ = fs::remove_dir_all(&rec.dir);
            }
        }
        Ok(())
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
    /// attaches to it without starting a duplicate. A running job keeps its preset, a finished one of another preset
    /// makes way. If another job is running, returns `Busy`.
    pub fn start_or_attach(
        &self,
        owner_token_id: &str,
        device_name: &str,
        stamp: &str,
        preset: &str,
        zip_path: &Path,
    ) -> Result<StartOutcome, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        if !PRESETS.contains(&preset) {
            return Err(JobError::BadPreset);
        }
        self.cleanup_expired();
        let key = job_key(owner_token_id, stamp);

        // Fast check under lock before touching disk.
        {
            let mut st = self.inner.state.lock().unwrap();
            if let Some(existing) = st.jobs.get(&key) {
                if attaches(&existing.status, preset) {
                    return Ok(StartOutcome::Attached(existing.status.clone()));
                }
            }
            if st.active.is_some() {
                return Err(JobError::Busy);
            }
            // Clear any earlier record for this stamp that is of no use now.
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
            if attaches(&existing.status, preset) {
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
            .arg(preset)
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
        let samples = Arc::new(Mutex::new(Vec::new()));
        let inhibitor = spawn_standby_inhibitor(self.inner.job_timeout.as_secs().max(60));

        let initial = JobStatus {
            stamp: stamp.to_string(),
            preset: preset.to_string(),
            state: JobState::Running,
            stage: 1,
            step: 0,
            total_steps: 0,
            splats: 0,
            summary: None,
            error: None,
        };
        st.jobs.insert(
            key.clone(),
            JobRecord {
                owner_token_id: owner_token_id.to_string(),
                device_name: device_name.to_string(),
                started_at: now_unix(),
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
            samples: Arc::clone(&samples),
        });
        drop(st);

        let inner = Arc::clone(&self.inner);
        let key_bg = key;
        thread::spawn(move || {
            monitor_worker(
                inner, key_bg, child_arc, samples, stdout, job_dir, output_ply,
            );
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
        // Still locked: a restart of the same scan uses the same folder.
        let _ = fs::remove_dir_all(&rec.dir);
        Ok(rec.status.clone())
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

fn attaches(existing: &JobStatus, preset: &str) -> bool {
    match existing.state {
        JobState::Running => true,
        JobState::Done => existing.preset == preset,
        JobState::Failed | JobState::Cancelled => false,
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

/// True while `child` is the running worker. A cancelled run must not touch the files of its successor.
fn is_active(st: &ManagerState, child: &Arc<Mutex<Child>>) -> bool {
    st.active
        .as_ref()
        .is_some_and(|a| Arc::ptr_eq(&a.child, child))
}

fn monitor_worker(
    inner: Arc<JobManagerInner>,
    key: String,
    child_arc: Arc<Mutex<Child>>,
    samples: Arc<Mutex<Vec<Sample>>>,
    stdout: Option<std::process::ChildStdout>,
    job_dir: PathBuf,
    output_ply: PathBuf,
) {
    let started = Instant::now();
    let timeout = inner.job_timeout;
    let child_for_watchdog = Arc::clone(&child_arc);
    let samples_for_watchdog = Arc::clone(&samples);
    let inner_for_watchdog = Arc::clone(&inner);

    // Watchdog thread enforces max runtime so a hung GPU driver cannot hold the slot forever.
    // It ticks once a second, which is also the rate for load and temperature.
    thread::spawn(move || {
        let mut meter = Meter::new();
        loop {
            thread::sleep(Duration::from_secs(1));
            if !is_active(
                &inner_for_watchdog.state.lock().unwrap(),
                &child_for_watchdog,
            ) {
                return;
            }
            let sample = meter.sample(started.elapsed().as_secs() as u32);
            samples_for_watchdog.lock().unwrap().push(sample);
            if started.elapsed() >= timeout {
                if let Ok(mut c) = child_for_watchdog.lock() {
                    let _ = c.kill();
                }
                return;
            }
        }
    });

    let mut summary: Option<String> = None;
    let mut worker_error: Option<String> = None;
    let mut stage_secs = [0f32; 4];
    let mut stage = 1u32;
    let mut stage_since = Instant::now();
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
                if let Some(next) = msg.stage.filter(|s| (1..=4).contains(s) && *s != stage) {
                    stage_secs[stage as usize - 1] += stage_since.elapsed().as_secs_f32();
                    stage = next;
                    stage_since = Instant::now();
                }
                let mut st = inner.state.lock().unwrap();
                if !is_active(&st, &child_arc) {
                    continue;
                }
                if let Some(rec) = st.jobs.get_mut(&key) {
                    rec.status.stage = stage;
                    if let Some(step) = msg.step {
                        rec.status.step = step;
                    }
                    if let Some(total) = msg.total_steps {
                        rec.status.total_steps = total;
                    }
                    if let Some(splats) = msg.splats {
                        rec.status.splats = splats;
                    }
                    rec.updated_at = now_unix();
                }
            }
        }
    }
    stage_secs[stage as usize - 1] += stage_since.elapsed().as_secs_f32();

    let exit_ok = child_arc
        .lock()
        .ok()
        .and_then(|mut c| c.wait().ok())
        .is_some_and(|s| s.success());
    let timed_out = started.elapsed() >= timeout;

    let mut st = inner.state.lock().unwrap();
    if !is_active(&st, &child_arc) {
        return; // Cancelled or deleted, which already removed the files.
    }
    if let Some(mut inh) = st.active.take().and_then(|a| a.inhibitor) {
        let _ = inh.kill();
        let _ = inh.wait();
    }
    let work = job_dir.join("work");
    let Some(rec) = st.jobs.get_mut(&key) else {
        let _ = fs::remove_dir_all(&work);
        return;
    };
    let error = if timed_out {
        Some("job timed out".to_string())
    } else if exit_ok && output_ply.exists() {
        None
    } else {
        Some(worker_error.unwrap_or_else(|| "worker exited with error".to_string()))
    };
    let state = if error.is_none() {
        JobState::Done
    } else {
        let _ = fs::remove_file(&output_ply);
        JobState::Failed
    };
    // Keep before reporting the end: the phone deletes the job right after downloading it.
    let run = Run {
        started_at: rec.started_at,
        finished_at: now_unix(),
        state,
        preset: Some(rec.status.preset.clone()),
        stage_secs,
        splats: rec.status.splats,
        summary: summary.clone(),
        error: error.clone(),
        samples: std::mem::take(&mut *samples.lock().unwrap()),
    };
    let capture = job_dir.join("capture");
    if let Err(e) = inner.rooms.keep(
        &rec.status.stamp,
        &rec.device_name,
        run,
        &capture,
        &work.join("refined"),
        &output_ply,
    ) {
        eprintln!("Could not keep room {}: {e}", rec.status.stamp);
    }
    let _ = fs::remove_dir_all(&capture);
    let _ = fs::remove_dir_all(&work);
    rec.status.state = state;
    if state == JobState::Done {
        rec.status.stage = 4;
        rec.status.step = rec.status.total_steps;
        rec.status.summary = summary;
    }
    rec.status.error = error;
    rec.updated_at = now_unix();
    let stamp = rec.status.stamp.clone();
    drop(st);
    // After the phone has its result. The 3D page would make it as well, but then someone waits for it.
    if state == JobState::Done {
        thread::spawn(move || inner.rooms.mesh(&stamp));
    }
}
