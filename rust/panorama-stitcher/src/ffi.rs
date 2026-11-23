//! Panic-safe C-ABI FFI surface prepared for Android NDK (`:feature-panorama360`).
//!
//! All exported functions catch Rust panics before crossing the C ABI boundary and report errors
//! via [`PanoramaStatus`] plus per-session error strings retrievable with
//! [`panorama_session_last_error`].
//!
//! # Thread-Safe Cancellation
//!
//! [`PanoramaSessionHandle`] guards mutable session state behind an internal mutex while keeping
//! its atomic cancellation token outside the lock, and FFI functions only ever borrow
//! `&PanoramaSessionHandle` (never `&mut`). Thus [`panorama_session_cancel`] is lock-free and
//! free of Rust aliasing UB whether invoked from a progress callback or from another thread while
//! [`panorama_session_stitch_to_jpeg`] is running (as long as the session has not been destroyed).
//!
//! For Android/JNI UI threads that may outlive a worker thread's session teardown, callers can
//! additionally obtain an independently ref-counted [`PanoramaCancelToken`] via
//! [`panorama_session_create_cancel_token`] or create a standalone token via
//! [`panorama_cancel_token_create`] and pass it to [`panorama_session_stitch_to_jpeg_cancellable`].

use std::ffi::{c_char, c_void, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, TryLockError};

use crate::{
    BlendMode, CameraPose, CancellationToken, PanoramaMode, StitchConfig, StitchError,
    StitchSession,
};

static VERSION_CSTR: &[u8] = concat!(env!("CARGO_PKG_VERSION"), "\0").as_bytes();
static EMPTY_CSTR: &[u8] = b"\0";

struct SessionInner {
    session: StitchSession,
    last_error: CString,
}

/// Opaque session handle owned by the C/JNI caller and freed with [`panorama_session_destroy`].
pub struct PanoramaSessionHandle {
    cancel_token: CancellationToken,
    inner: Mutex<SessionInner>,
}

/// Independently owned, thread-safe cancellation token freed with [`panorama_cancel_token_destroy`].
pub struct PanoramaCancelToken {
    token: CancellationToken,
}

/// C-ABI status codes returned by FFI entry points.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PanoramaStatus {
    Ok = 0,
    InvalidArgument = 1,
    IoError = 2,
    DecodeError = 3,
    EncodeError = 4,
    InsufficientFrames = 5,
    InternalError = 6,
    Cancelled = 7,
}

/// C-ABI panorama mode enum.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PanoramaModeC {
    Horizontal = 0,
    Vertical = 1,
    PhotoSphere360 = 2,
}

/// C-ABI blending mode enum.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PanoramaBlendModeC {
    Feather = 0,
    MultiBand = 1,
}

/// C-ABI configuration struct passed to [`panorama_session_create`].
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct PanoramaConfigC {
    pub mode: PanoramaModeC,
    pub blend_mode: PanoramaBlendModeC,
    /// RAM budget in bytes (`0` selects default 64 MiB).
    pub memory_budget_bytes: u64,
    /// JPEG quality `1..=100` (`0` selects default `92`).
    pub jpeg_quality: u8,
    /// Output scale relative to native focal length (`<= 0.0` selects `1.0` = full resolution).
    pub output_scale: f32,
    /// Optional cap on output width/height (`0` = uncapped).
    pub max_output_width: u32,
    pub enable_alignment: bool,
    pub enable_gain_compensation: bool,
    pub enable_360_loop_closure: bool,
    /// `-1` = automatic by mode, `0` = disabled, `1` = forced enabled.
    pub write_gpano_xmp: i8,
    pub pose_heading_deg: f32,
}

impl Default for PanoramaConfigC {
    fn default() -> Self {
        Self {
            mode: PanoramaModeC::Horizontal,
            blend_mode: PanoramaBlendModeC::MultiBand,
            memory_budget_bytes: 0,
            jpeg_quality: 0,
            output_scale: 1.0,
            max_output_width: 0,
            enable_alignment: true,
            enable_gain_compensation: true,
            enable_360_loop_closure: true,
            write_gpano_xmp: -1,
            pose_heading_deg: 0.0,
        }
    }
}

/// C-ABI telemetry struct optionally populated by [`panorama_session_stitch_to_jpeg`].
#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct PanoramaStatsC {
    pub output_width: u32,
    pub output_height: u32,
    pub input_frame_count: u32,
    pub strips_rendered: u32,
    pub peak_cached_frames: u32,
    pub peak_estimated_ram_bytes: u64,
    pub alignment_pairs_matched: u32,
    pub loop_closure_applied: bool,
    pub gpano_xmp_written: bool,
}

/// Progress callback invoked with normalized progress in `[0.0, 1.0]`.
pub type PanoramaProgressCallback = extern "C" fn(progress: f32, user_data: *mut c_void);

impl From<PanoramaConfigC> for StitchConfig {
    fn from(c: PanoramaConfigC) -> Self {
        let mut cfg = StitchConfig {
            mode: match c.mode {
                PanoramaModeC::Horizontal => PanoramaMode::Horizontal,
                PanoramaModeC::Vertical => PanoramaMode::Vertical,
                PanoramaModeC::PhotoSphere360 => PanoramaMode::PhotoSphere360,
            },
            blend_mode: match c.blend_mode {
                PanoramaBlendModeC::Feather => BlendMode::Feather,
                PanoramaBlendModeC::MultiBand => BlendMode::MultiBand,
            },
            enable_alignment: c.enable_alignment,
            enable_gain_compensation: c.enable_gain_compensation,
            enable_360_loop_closure: c.enable_360_loop_closure,
            write_gpano_xmp: match c.write_gpano_xmp {
                0 => Some(false),
                1 => Some(true),
                _ => None,
            },
            pose_heading_deg: c.pose_heading_deg,
            ..StitchConfig::default()
        };
        if c.memory_budget_bytes > 0 {
            cfg.memory_budget_bytes = c.memory_budget_bytes;
        }
        if c.jpeg_quality > 0 {
            cfg.jpeg_quality = c.jpeg_quality.clamp(1, 100);
        }
        if c.output_scale > 0.0 {
            cfg.output_scale = c.output_scale;
        }
        if c.max_output_width > 0 {
            cfg.max_output_width = Some(c.max_output_width);
        }
        cfg
    }
}

fn map_error(err: &StitchError) -> PanoramaStatus {
    match err {
        StitchError::InvalidConfig(_) => PanoramaStatus::InvalidArgument,
        StitchError::InsufficientFrames(_) => PanoramaStatus::InsufficientFrames,
        StitchError::Io(_) => PanoramaStatus::IoError,
        StitchError::Decode(_) => PanoramaStatus::DecodeError,
        StitchError::Encode(_) => PanoramaStatus::EncodeError,
        StitchError::Cancelled => PanoramaStatus::Cancelled,
    }
}

fn set_last_error(inner: &mut SessionInner, msg: &str) {
    let sanitized = msg.replace('\0', " ");
    inner.last_error = CString::new(sanitized).unwrap_or_default();
}

/// Returns the static null-terminated crate version string.
#[no_mangle]
pub extern "C" fn panorama_stitcher_version() -> *const c_char {
    VERSION_CSTR.as_ptr().cast::<c_char>()
}

/// Creates a new standalone thread-safe cancellation token.
/// Free with [`panorama_cancel_token_destroy`].
#[no_mangle]
pub extern "C" fn panorama_cancel_token_create() -> *mut PanoramaCancelToken {
    let result = catch_unwind(|| {
        Box::into_raw(Box::new(PanoramaCancelToken {
            token: CancellationToken::new(),
        }))
    });
    result.unwrap_or(std::ptr::null_mut())
}

/// Creates an independently owned [`PanoramaCancelToken`] bound to `session`.
///
/// The returned token remains memory-safe to cancel even after `session` has been destroyed,
/// and must be freed separately with [`panorama_cancel_token_destroy`]. Returns `NULL` if
/// `session` is `NULL`.
///
/// # Safety
/// `session` must be null or a valid live pointer returned by [`panorama_session_create`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_create_cancel_token(
    session: *const PanoramaSessionHandle,
) -> *mut PanoramaCancelToken {
    if session.is_null() {
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared reference only reads lock-free atomic `Arc`.
        let handle = unsafe { &*session };
        Box::into_raw(Box::new(PanoramaCancelToken {
            token: handle.cancel_token.clone(),
        }))
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// Signals cancellation on `token`. Thread-safe, lock-free, and safe to call with `NULL`.
///
/// # Safety
/// `token` must be null or a valid live pointer created by [`panorama_cancel_token_create`] or
/// [`panorama_session_create_cancel_token`].
#[no_mangle]
pub unsafe extern "C" fn panorama_cancel_token_cancel(token: *const PanoramaCancelToken) {
    if token.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared atomic write is thread-safe.
        let tok = unsafe { &*token };
        tok.token.cancel();
    }));
}

/// Resets `token` back to non-cancelled state. Thread-safe, lock-free, and safe with `NULL`.
///
/// # Safety
/// `token` must be null or a valid live pointer created by [`panorama_cancel_token_create`] or
/// [`panorama_session_create_cancel_token`].
#[no_mangle]
pub unsafe extern "C" fn panorama_cancel_token_reset(token: *const PanoramaCancelToken) {
    if token.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared atomic write is thread-safe.
        let tok = unsafe { &*token };
        tok.token.reset();
    }));
}

/// Returns `true` if `token` has been cancelled (or `false` if `token` is `NULL`).
///
/// # Safety
/// `token` must be null or a valid live pointer created by [`panorama_cancel_token_create`] or
/// [`panorama_session_create_cancel_token`].
#[no_mangle]
pub unsafe extern "C" fn panorama_cancel_token_is_cancelled(
    token: *const PanoramaCancelToken,
) -> bool {
    if token.is_null() {
        return false;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared atomic load is thread-safe.
        let tok = unsafe { &*token };
        tok.token.is_cancelled()
    }));
    result.unwrap_or(false)
}

/// Destroys a [`PanoramaCancelToken`]. Safe to call with `NULL`.
///
/// # Safety
/// `token` must be null or a live pointer previously created by [`panorama_cancel_token_create`]
/// or [`panorama_session_create_cancel_token`], and must not be freed more than once or accessed
/// concurrently during destruction.
#[no_mangle]
pub unsafe extern "C" fn panorama_cancel_token_destroy(token: *mut PanoramaCancelToken) {
    if token.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Reclaiming ownership of pointer created via `Box::into_raw`.
        unsafe {
            drop(Box::from_raw(token));
        }
    }));
}

/// Creates a new stitching session. Passing `NULL` uses [`PanoramaConfigC::default()`].
///
/// # Safety
/// If `config` is non-null, it must point to a valid, properly aligned [`PanoramaConfigC`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_create(
    config: *const PanoramaConfigC,
) -> *mut PanoramaSessionHandle {
    let result = catch_unwind(|| {
        let cfg_c = if config.is_null() {
            PanoramaConfigC::default()
        } else {
            // SAFETY: Caller guarantees `config` is valid when non-null.
            unsafe { *config }
        };
        let cancel_token = CancellationToken::new();
        let session =
            StitchSession::with_cancel_token(StitchConfig::from(cfg_c), cancel_token.clone());
        let handle = PanoramaSessionHandle {
            cancel_token,
            inner: Mutex::new(SessionInner {
                session,
                last_error: CString::default(),
            }),
        };
        Box::into_raw(Box::new(handle))
    });
    result.unwrap_or(std::ptr::null_mut())
}

/// Requests cancellation of an in-flight or upcoming stitch on `session`.
///
/// Lock-free and safe to call from a progress callback or another thread while
/// [`panorama_session_stitch_to_jpeg`] is running, provided `session` stays alive until this call
/// returns. For cancel handles that may outlive `session`, use
/// [`panorama_session_create_cancel_token`]. Safe to call with `NULL`.
///
/// # Safety
/// `session` must be null or a valid live pointer returned by [`panorama_session_create`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_cancel(session: *const PanoramaSessionHandle) {
    if session.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; all FFI entry points access `session` via shared `&T`, and
        // `cancel_token` uses lock-free atomic operations, avoiding aliasing UB and mutex blocking.
        let handle = unsafe { &*session };
        handle.cancel_token.cancel();
    }));
}

/// Resets `session`'s built-in cancellation flag so it can run a new stitch. Safe with `NULL`.
///
/// # Safety
/// `session` must be null or a valid live pointer returned by [`panorama_session_create`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_reset_cancel(session: *const PanoramaSessionHandle) {
    if session.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared lock-free atomic reset.
        let handle = unsafe { &*session };
        handle.cancel_token.reset();
    }));
}

/// Registers an image file on disk with its sensor pose and horizontal FOV (degrees).
///
/// # Safety
/// - `session` must be a valid pointer returned by [`panorama_session_create`].
/// - `path_utf8` must be a valid null-terminated UTF-8 C string.
#[no_mangle]
pub unsafe extern "C" fn panorama_session_add_frame_file(
    session: *mut PanoramaSessionHandle,
    path_utf8: *const c_char,
    yaw_deg: f32,
    pitch_deg: f32,
    roll_deg: f32,
    hfov_deg: f32,
) -> PanoramaStatus {
    if session.is_null() || path_utf8.is_null() {
        return PanoramaStatus::InvalidArgument;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared reference synchronizes mutation via internal Mutex.
        let handle = unsafe { &*session };
        let mut inner = handle.inner.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: Caller guarantees valid null-terminated C string.
        let c_str = unsafe { CStr::from_ptr(path_utf8) };
        let Ok(path_str) = c_str.to_str() else {
            set_last_error(&mut inner, "Frame path is not valid UTF-8");
            return PanoramaStatus::InvalidArgument;
        };
        if path_str.is_empty() || !hfov_deg.is_finite() {
            set_last_error(&mut inner, "Frame path is empty or hfov_deg is non-finite");
            return PanoramaStatus::InvalidArgument;
        }
        inner.session.add_frame_file(
            path_str,
            CameraPose::new(
                f64::from(yaw_deg),
                f64::from(pitch_deg),
                f64::from(roll_deg),
            ),
            f64::from(hfov_deg),
        );
        inner.last_error = CString::default();
        PanoramaStatus::Ok
    }));
    result.unwrap_or(PanoramaStatus::InternalError)
}

/// Executes full-resolution streaming stitching and writes a JPEG (with GPano XMP APP1 when
/// configured) directly to `output_path_utf8`.
///
/// Can be cancelled safely via [`panorama_session_cancel`] or a token returned by
/// [`panorama_session_create_cancel_token`].
///
/// # Safety
/// - `session` must be a valid pointer returned by [`panorama_session_create`].
/// - `output_path_utf8` must be a valid null-terminated UTF-8 C string.
/// - `out_stats`, if non-null, must point to writable memory for [`PanoramaStatsC`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_stitch_to_jpeg(
    session: *mut PanoramaSessionHandle,
    output_path_utf8: *const c_char,
    progress_cb: Option<PanoramaProgressCallback>,
    user_data: *mut c_void,
    out_stats: *mut PanoramaStatsC,
) -> PanoramaStatus {
    // SAFETY: Caller satisfies all pointer validity requirements; null cancel_token is allowed.
    unsafe {
        stitch_to_jpeg_impl(
            session,
            output_path_utf8,
            std::ptr::null(),
            progress_cb,
            user_data,
            out_stats,
        )
    }
}

/// Executes full-resolution streaming stitching observing both `session`'s built-in cancellation
/// flag and an optional external [`PanoramaCancelToken`] (`NULL` to ignore).
///
/// # Safety
/// - `session` must be a valid pointer returned by [`panorama_session_create`].
/// - `output_path_utf8` must be a valid null-terminated UTF-8 C string.
/// - `cancel_token`, if non-null, must remain valid for the duration of this call.
/// - `out_stats`, if non-null, must point to writable memory for [`PanoramaStatsC`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_stitch_to_jpeg_cancellable(
    session: *mut PanoramaSessionHandle,
    output_path_utf8: *const c_char,
    cancel_token: *const PanoramaCancelToken,
    progress_cb: Option<PanoramaProgressCallback>,
    user_data: *mut c_void,
    out_stats: *mut PanoramaStatsC,
) -> PanoramaStatus {
    // SAFETY: Caller satisfies all pointer validity requirements.
    unsafe {
        stitch_to_jpeg_impl(
            session,
            output_path_utf8,
            cancel_token,
            progress_cb,
            user_data,
            out_stats,
        )
    }
}

unsafe fn stitch_to_jpeg_impl(
    session: *mut PanoramaSessionHandle,
    output_path_utf8: *const c_char,
    cancel_token: *const PanoramaCancelToken,
    progress_cb: Option<PanoramaProgressCallback>,
    user_data: *mut c_void,
    out_stats: *mut PanoramaStatsC,
) -> PanoramaStatus {
    if session.is_null() || output_path_utf8.is_null() {
        return PanoramaStatus::InvalidArgument;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Checked non-null; shared reference avoids aliasing UB with concurrent
        // `panorama_session_cancel` while `Mutex` serializes mutable session access.
        let handle = unsafe { &*session };
        let mut inner = handle.inner.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: Caller guarantees valid null-terminated C string.
        let c_str = unsafe { CStr::from_ptr(output_path_utf8) };
        let Ok(out_path) = c_str.to_str() else {
            set_last_error(&mut inner, "Output path is not valid UTF-8");
            return PanoramaStatus::InvalidArgument;
        };
        if out_path.is_empty() {
            set_last_error(&mut inner, "Output path is empty");
            return PanoramaStatus::InvalidArgument;
        }

        let external_token: Option<CancellationToken> = if cancel_token.is_null() {
            None
        } else {
            // SAFETY: Checked non-null; caller guarantees valid `PanoramaCancelToken` for call.
            let tok_ref = unsafe { &*cancel_token };
            Some(tok_ref.token.clone())
        };

        let mut rust_cb = |p: f32| {
            if let Some(cb) = progress_cb {
                cb(p, user_data);
            }
        };
        let cb_opt: Option<&mut dyn FnMut(f32)> = if progress_cb.is_some() {
            Some(&mut rust_cb)
        } else {
            None
        };

        match inner.session.stitch_to_jpeg_file_cancellable(
            out_path,
            external_token.as_ref(),
            cb_opt,
        ) {
            Ok(stats) => {
                if !out_stats.is_null() {
                    // SAFETY: Caller guarantees writable `PanoramaStatsC` when non-null.
                    unsafe {
                        *out_stats = PanoramaStatsC {
                            output_width: stats.output_width,
                            output_height: stats.output_height,
                            input_frame_count: stats.input_frame_count as u32,
                            strips_rendered: stats.strips_rendered,
                            peak_cached_frames: stats.peak_cached_frames as u32,
                            peak_estimated_ram_bytes: stats.peak_estimated_ram_bytes,
                            alignment_pairs_matched: stats.alignment_pairs_matched as u32,
                            loop_closure_applied: stats.loop_closure_applied,
                            gpano_xmp_written: stats.gpano_metadata.is_some(),
                        };
                    }
                }
                inner.last_error = CString::default();
                PanoramaStatus::Ok
            }
            Err(err) => {
                let status = map_error(&err);
                set_last_error(&mut inner, &err.to_string());
                status
            }
        }
    }));
    result.unwrap_or(PanoramaStatus::InternalError)
}

/// Returns the last error string for `session` (empty string if last call succeeded).
/// The returned pointer remains valid until the next mutating call on `session` or its destruction.
///
/// # Safety
/// `session` must be null or a valid pointer returned by [`panorama_session_create`].
#[no_mangle]
pub unsafe extern "C" fn panorama_session_last_error(
    session: *const PanoramaSessionHandle,
) -> *const c_char {
    if session.is_null() {
        return EMPTY_CSTR.as_ptr().cast::<c_char>();
    }
    // SAFETY: Checked non-null; caller guarantees live handle.
    let handle = unsafe { &*session };
    match handle.inner.try_lock() {
        Ok(inner) => inner.last_error.as_ptr(),
        Err(TryLockError::Poisoned(poisoned)) => poisoned.into_inner().last_error.as_ptr(),
        Err(TryLockError::WouldBlock) => EMPTY_CSTR.as_ptr().cast::<c_char>(),
    }
}

/// Destroys a session handle created by [`panorama_session_create`]. Safe to call with `NULL`.
///
/// # Safety
/// `session` must be null or a live pointer previously returned by [`panorama_session_create`],
/// must not be freed more than once, and must have no concurrent calls in flight.
#[no_mangle]
pub unsafe extern "C" fn panorama_session_destroy(session: *mut PanoramaSessionHandle) {
    if session.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: Reclaiming ownership of pointer created via `Box::into_raw`.
        unsafe {
            drop(Box::from_raw(session));
        }
    }));
}
