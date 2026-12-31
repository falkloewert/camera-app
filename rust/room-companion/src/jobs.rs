use crate::archive::{check_free_disk_space, extract_capture_zip};
use crate::auth::{now_unix, random_hex, write_private_file};
use crate::estimate::{History, Pace};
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
const BROWSER: &str = "browser";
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
    Queued,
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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub eta_seconds: Option<u64>,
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

#[derive(Serialize, Deserialize)]
struct JobRecord {
    order: u64,
    previous_runs: usize,
    photos: u32,
    #[serde(skip)]
    pace: Pace,
    #[serde(skip)]
    stage_since: Option<Instant>,
    #[serde(skip)]
    dir: PathBuf,
    owner_token_id: String,
    device_name: String,
    started_at: u64,
    status: JobStatus,
    updated_at: u64,
}

impl JobRecord {
    fn persist(&self) -> Result<(), JobError> {
        write_private_file(
            &self.dir.join("job.json"),
            &serde_json::to_vec(self).map_err(|e| JobError::Internal(e.to_string()))?,
        )
        .map_err(JobError::Internal)
    }
    fn pending(&self) -> bool {
        matches!(self.status.state, JobState::Queued | JobState::Running)
    }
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
        let rooms = RoomStore::new(storage_dir).map_err(|e| e.to_string())?;
        let mut jobs = HashMap::new();
        for entry in fs::read_dir(&jobs_root)
            .map_err(|e| e.to_string())?
            .flatten()
        {
            let dir = entry.path();
            let Some(mut rec) = fs::read(dir.join("job.json"))
                .ok()
                .and_then(|b| serde_json::from_slice::<JobRecord>(&b).ok())
            else {
                continue;
            };
            let key = job_key(&rec.owner_token_id, &rec.status.stamp);
            if !is_valid_stamp(&rec.status.stamp)
                || !PRESETS.contains(&rec.status.preset.as_str())
                || dir != jobs_root.join(&key)
            {
                continue;
            }
            rec.dir = dir;
            if rec.pending() {
                rec.status.state = JobState::Queued;
                // keep() may already have published this run before the process stopped.
                if let Some(run) = rooms
                    .get(&rec.status.stamp)
                    .and_then(|r| r.runs.into_iter().nth(rec.previous_runs))
                    .filter(|r| {
                        r.started_at == rec.started_at
                            && rec.started_at != 0
                            && r.preset.as_ref() == Some(&rec.status.preset)
                            && rec.dir.join("result.ply").exists()
                    })
                {
                    rec.status.state = run.state;
                    rec.status.summary = run.summary;
                    rec.status.splats = run.splats;
                }
            }
            jobs.insert(key, rec);
        }
        let manager = Self {
            inner: Arc::new(JobManagerInner {
                jobs_root,
                rooms,
                worker_bin,
                worker_extra_args,
                min_free_bytes,
                job_timeout,
                state: Mutex::new(ManagerState { jobs, active: None }),
            }),
        };
        manager.advance(&mut manager.inner.state.lock().unwrap());
        Ok(manager)
    }

    #[cfg(test)]
    pub(crate) fn stop_for_test(&self) {
        if let Some(mut worker) = self.inner.state.lock().unwrap().active.take() {
            worker.terminate()
        }
    }

    pub fn rooms(&self) -> &RoomStore {
        &self.inner.rooms
    }

    pub fn current(&self) -> Option<CurrentJob> {
        self.queue()
            .into_iter()
            .find(|j| j.status.state == JobState::Running)
    }

    pub fn queue(&self) -> Vec<CurrentJob> {
        self.snapshot(None).0
    }

    pub fn list(&self, owner: &str) -> Vec<JobStatus> {
        self.snapshot(Some(owner))
            .0
            .into_iter()
            .map(|j| j.status)
            .collect()
    }

    pub fn estimates(&self, photos: u32) -> HashMap<String, u64> {
        let (.., history, wait) = self.snapshot(None);
        PRESETS
            .iter()
            .filter_map(|p| {
                Some((
                    p.to_string(),
                    (wait + history.duration(p, photos)?.iter().sum::<f32>()).ceil() as u64,
                ))
            })
            .collect()
    }

    fn snapshot(&self, owner: Option<&str>) -> (Vec<CurrentJob>, History, f32) {
        let history = History::from_rooms(&self.rooms().list());
        let st = self.inner.state.lock().unwrap();
        let mut rows: Vec<_> = st.jobs.values().collect();
        rows.sort_by_key(|r| r.order);
        let mut wait = 0.;
        let mut jobs = vec![];
        for r in rows {
            let mut status = r.status.clone();
            if r.pending() {
                if let Some(times) = history.duration(&status.preset, r.photos) {
                    wait += r.pace.remaining(
                        &status,
                        times,
                        r.stage_since.map_or(0., |t| t.elapsed().as_secs_f32()),
                    );
                    status.eta_seconds = Some(wait.ceil() as u64);
                }
            }
            if owner.map_or(!r.pending(), |o| o != r.owner_token_id) {
                continue;
            }
            let latest = st
                .active
                .as_ref()
                .filter(|_| status.state == JobState::Running)
                .and_then(|a| a.samples.lock().unwrap().last().copied());
            jobs.push(CurrentJob {
                device_name: r.device_name.clone(),
                started_at: r.started_at,
                status,
                latest,
            });
        }
        (jobs, history, wait)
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
        if of_scan.iter().any(|k| st.jobs[k].pending()) {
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
        self.list(owner_token_id)
            .into_iter()
            .find(|j| j.stamp == stamp)
            .ok_or(JobError::NotFound)
    }

    pub fn start_or_attach(
        &self,
        owner: &str,
        device: &str,
        stamp: &str,
        preset: &str,
        zip: &Path,
    ) -> Result<StartOutcome, JobError> {
        self.submit(owner, device, stamp, preset, zip, false)
    }

    pub fn submit(
        &self,
        owner: &str,
        device: &str,
        stamp: &str,
        preset: &str,
        zip: &Path,
        queue: bool,
    ) -> Result<StartOutcome, JobError> {
        self.enqueue(owner, device, stamp, preset, Some(zip), queue)
    }

    pub fn develop_variant(&self, stamp: &str, preset: &str) -> Result<StartOutcome, JobError> {
        self.enqueue(BROWSER, "Browser", stamp, preset, None, true)
    }

    pub fn delete_variant(&self, stamp: &str, preset: &str) -> Result<(), JobError> {
        let mut st = self.inner.state.lock().unwrap();
        if st
            .jobs
            .values()
            .any(|r| r.status.stamp == stamp && r.pending())
        {
            return Err(JobError::Busy);
        }
        if !self
            .rooms()
            .delete_variant(stamp, preset)
            .map_err(internal)?
        {
            return Err(JobError::NotFound);
        }
        st.jobs.retain(|_, r| {
            if r.status.stamp != stamp || r.status.preset != preset {
                return true;
            }
            let _ = fs::remove_dir_all(&r.dir);
            false
        });
        Ok(())
    }

    fn enqueue(
        &self,
        owner: &str,
        device: &str,
        stamp: &str,
        preset: &str,
        zip: Option<&Path>,
        queue: bool,
    ) -> Result<StartOutcome, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        if !PRESETS.contains(&preset) {
            return Err(JobError::BadPreset);
        }
        self.cleanup_expired();
        let key = job_key(owner, stamp);
        let check = |st: &ManagerState| {
            if let Some(r) = st.jobs.get(&key).filter(|r| attaches(&r.status, preset)) {
                if !queue && r.status.state == JobState::Queued {
                    return Err(JobError::Busy);
                }
                return Ok(Some(StartOutcome::Attached(r.status.clone())));
            }
            if (!queue && st.active.is_some())
                || st
                    .jobs
                    .values()
                    .any(|r| r.pending() && r.status.stamp == stamp)
            {
                return Err(JobError::Busy);
            }
            Ok(None)
        };
        if let Some(result) = check(&self.inner.state.lock().unwrap())? {
            return Ok(result);
        }
        check_free_disk_space(&self.inner.jobs_root, self.inner.min_free_bytes)
            .map_err(|e| JobError::NoSpace(e.to_string()))?;
        // Never unpack concurrent retries into a shared directory.
        let temp = self
            .inner
            .jobs_root
            .join(random_hex(16).map_err(JobError::Internal)?);
        let capture = temp.join("capture");
        let result = (|| {
            if let Some(zip) = zip {
                extract_capture_zip(zip, &capture).map_err(JobError::BadArchive)?;
            }
            let mut st = self.inner.state.lock().unwrap();
            if let Some(result) = check(&st)? {
                return Ok(result);
            }
            let stored = self.rooms().root().join(stamp).join("capture");
            let photos = if zip.is_some() {
                if stored.is_dir()
                    && fs::read(stored.join("transforms.json")).map_err(internal)?
                        != fs::read(capture.join("transforms.json")).map_err(internal)?
                {
                    return Err(JobError::Busy);
                }
                fs::read_dir(capture.join("images"))
                    .map_err(internal)?
                    .count() as u32
            } else {
                if self.rooms().variant(stamp, preset).is_some() {
                    return Err(JobError::Busy);
                }
                if !stored.join("transforms.json").is_file() {
                    return Err(JobError::NotFound);
                }
                self.rooms().get(stamp).ok_or(JobError::NotFound)?.photos
            };
            let mut rec = JobRecord {
                previous_runs: 0,
                order: st.jobs.values().map(|r| r.order).max().unwrap_or(0) + 1,
                owner_token_id: owner.into(),
                device_name: device.into(),
                started_at: 0,
                updated_at: now_unix(),
                dir: temp.clone(),
                photos,
                pace: Pace::default(),
                stage_since: None,
                status: JobStatus {
                    stamp: stamp.into(),
                    preset: preset.into(),
                    state: JobState::Queued,
                    stage: 1,
                    step: 0,
                    total_steps: 0,
                    splats: 0,
                    summary: None,
                    error: None,
                    eta_seconds: None,
                },
            };
            rec.persist()?;
            let dir = self.inner.jobs_root.join(&key);
            if dir.exists() {
                fs::remove_dir_all(&dir).map_err(internal)?
            }
            fs::rename(&temp, &dir).map_err(internal)?;
            rec.dir = dir;
            st.jobs.insert(key.clone(), rec);
            self.advance(&mut st);
            Ok(StartOutcome::Started(st.jobs[&key].status.clone()))
        })();
        let _ = fs::remove_dir_all(temp);
        result
    }

    // All transitions that free the GPU go through here, under the same lock as submission.
    fn advance(&self, st: &mut ManagerState) {
        while st.active.is_none() {
            let Some((key, rec)) = st
                .jobs
                .iter_mut()
                .filter(|(_, r)| r.status.state == JobState::Queued)
                .min_by_key(|(_, r)| r.order)
            else {
                return;
            };
            match self.launch(key.clone(), rec) {
                Ok(worker) => st.active = Some(worker),
                Err(e) => {
                    rec.status.state = JobState::Failed;
                    rec.status.error = Some(format!("Could not start worker: {e:?}"));
                    let _ = rec.persist();
                }
            }
        }
    }

    fn launch(&self, key: String, rec: &mut JobRecord) -> Result<ActiveWorker, JobError> {
        let job_dir = rec.dir.clone();
        let mut capture_dir = job_dir.join("capture");
        if !capture_dir.exists() {
            capture_dir = self.rooms().root().join(&rec.status.stamp).join("capture")
        }
        let work_dir = job_dir.join("work");
        let output_ply = job_dir.join("result.ply");
        if work_dir.exists() {
            fs::remove_dir_all(&work_dir).map_err(internal)?
        }
        fs::create_dir(&work_dir).map_err(internal)?;
        if output_ply.exists() {
            fs::remove_file(&output_ply).map_err(internal)?
        }
        rec.previous_runs = self
            .rooms()
            .get(&rec.status.stamp)
            .map_or(0, |r| r.runs.len());
        rec.started_at = now_unix();
        rec.stage_since = Some(Instant::now());
        rec.status.state = JobState::Running;
        rec.persist()?;
        let preset = &rec.status.preset;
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

        let active = ActiveWorker {
            key: key.clone(),
            child: Arc::clone(&child_arc),
            stdin,
            inhibitor,
            samples: Arc::clone(&samples),
        };

        let inner = Arc::clone(&self.inner);
        let key_bg = key;
        thread::spawn(move || {
            monitor_worker(
                inner, key_bg, child_arc, samples, stdout, job_dir, output_ply,
            );
        });

        Ok(active)
    }

    pub fn cancel_scan(&self, stamp: &str) -> Result<JobStatus, JobError> {
        let mut st = self.inner.state.lock().unwrap();
        let key = st
            .jobs
            .iter()
            .find(|(_, r)| r.status.stamp == stamp && r.pending())
            .map(|(k, _)| k.clone())
            .ok_or(JobError::NotFound)?;
        self.cancel_locked(&mut st, key)
    }

    pub fn forget(&self, owner: &str) {
        let mut st = self.inner.state.lock().unwrap();
        let keys: Vec<_> = st
            .jobs
            .iter()
            .filter(|(_, r)| r.owner_token_id == owner && r.status.state == JobState::Queued)
            .map(|(k, _)| k.clone())
            .collect();
        for key in keys {
            let _ = self.cancel_locked(&mut st, key);
        }
    }

    pub fn cancel(&self, owner_token_id: &str, stamp: &str) -> Result<JobStatus, JobError> {
        if !is_valid_stamp(stamp) {
            return Err(JobError::BadStamp);
        }
        let key = job_key(owner_token_id, stamp);
        let mut st = self.inner.state.lock().unwrap();
        self.cancel_locked(&mut st, key)
    }
    fn cancel_locked(&self, st: &mut ManagerState, key: String) -> Result<JobStatus, JobError> {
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
        let status = rec.status.clone();
        self.advance(st);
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
        let _ = fs::remove_dir_all(&rec.dir);
        self.advance(&mut st);
        Ok(())
    }

    pub fn cleanup_expired(&self) {
        let now = now_unix();
        let mut st = self.inner.state.lock().unwrap();
        let expired: Vec<String> = st
            .jobs
            .iter()
            .filter(|(_, r)| {
                matches!(r.status.state, JobState::Failed | JobState::Cancelled)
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

fn internal(e: std::io::Error) -> JobError {
    JobError::Internal(e.to_string())
}

fn attaches(existing: &JobStatus, preset: &str) -> bool {
    match existing.state {
        JobState::Running | JobState::Queued => true,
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
                    if rec.status.stage != stage {
                        rec.stage_since = Some(stage_since)
                    }
                    if let (3, Some(step)) = (stage, msg.step) {
                        rec.pace.record(Instant::now(), step)
                    }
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
    let browser = rec.owner_token_id == BROWSER;
    let device = inner
        .rooms
        .get(&rec.status.stamp)
        .map_or_else(|| rec.device_name.clone(), |r| r.device_name);
    let kept = inner.rooms.keep(
        &rec.status.stamp,
        &device,
        run,
        &capture,
        &work.join("refined"),
        &output_ply,
    );
    if let Err(e) = &kept {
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
    if let Err(e) = rec.persist() {
        eprintln!("Could not persist job: {e:?}")
    }
    let stamp = rec.status.stamp.clone();
    let preset = rec.status.preset.clone();
    if browser && kept.is_ok() {
        let _ = fs::remove_dir_all(&rec.dir);
        st.jobs.remove(&key);
    }
    JobManager {
        inner: inner.clone(),
    }
    .advance(&mut st);
    drop(st);
    // After the phone has its result. The 3D page would make it as well, but then someone waits for it.
    if state == JobState::Done {
        thread::spawn(move || inner.rooms.variant_mesh(&stamp, &preset));
    }
}
