package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.camera.media.TimeLapseClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executor

/** Video, slow-motion and time-lapse clips: the running [Recording] and what becomes of its file. */
internal class ClipRecorder(
    private val context: Context,
    private val mainExecutor: Executor,
    private val scope: CoroutineScope,
    private val fileScope: CoroutineScope,
    private val state: StateFlow<CameraUiState>,
    private val useCases: BoundUseCases,
    /** Whether the preview gets frames, null while nothing can tell. */
    private val streaming: () -> Boolean?,
    private val lastBoundAt: () -> Long,
    private val contentValues: (CaptureMode, String, String?) -> ContentValues,
    private val emit: (CameraEvent) -> Unit,
) {
    var recording: Recording? = null

    /** Tracks CameraX's pause state and when a clip carried over a lens switch is ready for pause/resume/stop. */
    private val gate = CarriedRecordingGate()
    private var pauseSyncJob: Job? = null

    /** Read on [effectThread] for every camera frame, replaced (not changed) from the main thread. */
    @Volatile
    var frameSelector = FrameSelector(TimeLapse.frameIntervalNanos(TimeLapse.DEFAULT_FACTOR))
        private set

    /** Recording stopped by [interruptRecording]; its clip is reported as interrupted, not as a normal stop. */
    private var interrupted: Recording? = null

    fun interruptRecording() {
        cancelPauseSync()
        val running = recording ?: return
        interrupted = running
        running.stop()
    }

    /** Puts the clip a rebind carries over back in place; null when the rebind carries none. */
    fun carryOver(kept: Recording?) {
        recording = kept
        gate.onCarryOver(kept)
        if (kept == null) {
            cancelPauseSync()
        } else {
            // CameraX keeps an already paused persistent clip paused in Recorder.onConfigured(); only a pause or
            // resume requested while switching still needs to be applied once the new encoder runs (#333).
            syncPause()
        }
    }

    /**
     * Aligns CameraX's [recording] with [CameraUiState.isPaused]. On a clip carried over a lens switch this waits until
     * the new camera's encoder runs: CameraX 1.7.0 throws a NullPointerException in `Recorder.pauseInternal()` when
     * `pause()` arrives while the video encoder is torn down for the new lens (#333).
     */
    fun syncPause() {
        cancelPauseSync()
        val clip = recording ?: return
        if (gate.pendingPause(state.value.isPaused, state.value.isStopping) == null) return
        if (readyFor(clip)) {
            applyPause(clip)
            return
        }
        pauseSyncJob = scope.launch {
            val settled = withTimeoutOrNull(CARRIED_CLIP_TIMEOUT_MS) {
                while (recording === clip &&
                    gate.pendingPause(state.value.isPaused, state.value.isStopping) != null &&
                    !readyFor(clip)
                ) {
                    delay(FIRST_FRAME_POLL_MS)
                }
                true
            } != null
            if (recording !== clip) return@launch
            if (!settled) Log.w(TAG, "Carried clip did not go on, applying pause state anyway")
            applyPause(clip)
        }
    }

    /**
     * Stops the clip. One carried over a lens switch goes on until the recorder writes again: CameraX 1.7.0 crashes the
     * process when a stop arrives while it sets up the encoder for the new camera (`Recorder.onConfigured()` in
     * STOPPING, #299).
     * ponytail: leaving the app right after a switch still stops at once, there is no time to wait; guard it if that shows.
     */
    fun stopRecording() {
        cancelPauseSync()
        val clip = recording ?: return
        scope.launch {
            withTimeoutOrNull(CARRIED_CLIP_TIMEOUT_MS) {
                while (recording === clip && !readyFor(clip)) delay(FIRST_FRAME_POLL_MS)
            } ?: Log.w(TAG, "Carried clip did not go on, stopping anyway")
            if (recording === clip) clip.stop()
        }
    }

    private fun readyFor(clip: Recording): Boolean =
        gate.readyFor(clip, state.value.binding, streaming(), SystemClock.elapsedRealtime() - lastBoundAt())

    private fun applyPause(clip: Recording) {
        val action = gate.pendingPause(state.value.isPaused, state.value.isStopping) ?: return
        // An interrupted recording is stopped but kept until its finalize; CameraX throws on it then.
        val applied = runCatching {
            when (action) {
                RecorderPauseAction.PAUSE -> clip.pause()
                RecorderPauseAction.RESUME -> clip.resume()
            }
        }.isSuccess
        if (applied) {
            gate.onApplied(action)
            frameSelector.paused = action == RecorderPauseAction.PAUSE
        }
    }

    private fun cancelPauseSync() {
        pauseSyncJob?.cancel()
        pauseSyncJob = null
    }

    // RECORD_AUDIO is checked right here; without it the clip is recorded silent instead of failing.
    @SuppressLint("MissingPermission")
    @OptIn(ExperimentalPersistentRecording::class)
    fun startRecording() {
        val capture = useCases.videoCapture ?: return emit(failure(CameraErrorCode.NOT_READY, "no video capture bound"))
        val mode = state.value.mode
        val factor = state.value.timeLapseFactor
        val folder = state.value.captureFolder
        val values = contentValues(mode, Environment.DIRECTORY_MOVIES, folder)
        // A time lapse records into the cache first and lands in MediaStore once retimed.
        val timeLapseFile =
            if (mode == CaptureMode.TIME_LAPSE) File(context.cacheDir, "$TIME_LAPSE_FILE_PREFIX${System.nanoTime()}.mp4") else null
        val pending = if (timeLapseFile != null) {
            // Cache and MediaStore share the storage and the clip is copied once: the recording may take half of what
            // remains above COPY_RESERVE_BYTES. Below the minimum, fail cleanly before recording a clip we cannot save.
            val limit = timeLapseSizeLimitBytes(context.cacheDir.usableSpace)
                ?: return emit(failure(CameraErrorCode.RECORDING_FAILED, "not enough free storage for time-lapse"))
            capture.output.prepareRecording(context, FileOutputOptions.Builder(timeLapseFile).setFileSizeLimit(limit).build())
        } else {
            val options = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(values)
                .build()
            capture.output.prepareRecording(context, options)
                .let { if (mode == CaptureMode.VIDEO) it.asPersistentRecording() else it }
        }
        // High-speed and time-lapse clips carry no audio.
        val withAudio = mode == CaptureMode.VIDEO &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Reset the time-lapse frame selector synchronously BEFORE starting the recorder so the very first frame
        // uses the new factor (VideoRecordEvent.Start fires asynchronously only after the first encoded frame).
        if (timeLapseFile != null) {
            frameSelector = FrameSelector(TimeLapse.frameIntervalNanos(factor))
        }
        cancelPauseSync()
        gate.onStarted()
        // Callbacks arrive asynchronously, so `started` is assigned before the first one runs.
        lateinit var started: Recording
        started = try {
            (if (withAudio) pending.withAudioEnabled(initialMuted = true) else pending).start(mainExecutor) { event ->
                if (recording === started) gate.recordedNanos = event.recordingStats.recordedDurationNanos
                if (event is VideoRecordEvent.Finalize) {
                    // A late finalize of an old recording must neither drop nor end a newer one in the state.
                    val newerRunning = recording != null && recording !== started
                    if (recording === started) {
                        recording = null
                        gate.onCleared()
                        cancelPauseSync()
                    }
                    val uri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY }?.toString()
                    val error = if (interrupted === started && event.error == VideoRecordEvent.Finalize.ERROR_NONE) {
                        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                    } else {
                        event.error
                    }
                    if (interrupted === started) interrupted = null
                    val resolution = RecordingOutcome.resolve(error, uri, mode, event.cause?.message, folder)
                    if (timeLapseFile != null) return@start finishTimeLapse(timeLapseFile, resolution.result, values, factor)
                    if (resolution.deleteFile && uri != null) {
                        // CameraX leaves a failed recording's file to the app.
                        runCatching { context.contentResolver.delete(uri.toUri(), null, null) }
                    }
                    if (!newerRunning) emit(CameraEvent.Finished(resolution.result))
                }
            }
        } catch (e: RuntimeException) {
            // start()/withAudioEnabled() throw on an unusable recorder state instead of reporting.
            return emit(failure(CameraErrorCode.RECORDING_FAILED, e.message))
        }
        recording = started
        if (withAudio) {
            // The app's start sound and haptic play while the recorder already listens: the clip starts muted.
            // (mute(true) right after start() is ignored, the recording is still pending then.)
            scope.launch {
                delay(START_CUE_MUTE_MS)
                if (recording === started) runCatching { started.mute(false) }
            }
        }
    }

    /**
     * Saves the retimed clip of a time-lapse [recorded] into MediaStore. The recording stays running in the
     * state until then, so the stop cue comes with the finished file.
     */
    private fun finishTimeLapse(file: File, recorded: CameraResult, values: ContentValues, factor: Double) {
        if (recorded !is CameraResult.Saved) {
            file.delete()
            return emit(CameraEvent.Finished(recorded))
        }
        fileScope.launch {
            val kept = TimeLapseClip.keep(file, context.noBackupFilesDir)
            val result = try {
                val uri = TimeLapseClip.save(context, kept, values, factor)
                kept.delete()
                CameraResult.Saved(uri.toString(), CaptureMode.TIME_LAPSE, recorded.endReason, recorded.subfolder)
            } catch (t: Throwable) {
                // Also errors (out of memory): the recording must end in the state either way.
                Log.w(TAG, "Time-lapse clip could not be saved", t)
                CameraResult.Failed(CameraError(CameraErrorCode.RECORDING_FAILED, "${t::class.simpleName}: ${t.message}"))
            }
            withContext(Dispatchers.Main) { emit(CameraEvent.Finished(result)) }
        }
    }
}

private const val TAG = ENGINE_TAG

/** Pixel 9 Pro: the start sound lasts until about 0.45 s into the clip, which starts about 0.3 s after start(). */
private const val START_CUE_MUTE_MS = 1000L

/** How long a stop waits for a clip carried over a lens switch to go on, see [carriedClipRuns]. */
private const val CARRIED_CLIP_TIMEOUT_MS = 3_000L

/** A paused clip writes nothing that tells: the new camera streams and the encoder had this long. */
private const val CARRIED_PAUSED_SETTLE_MS = 500L

/**
 * Whether the recorder took over the new camera after a lens switch. Its duration only grows with video frames
 * ([wroteNanos] since the rebind); the old encoder may still deliver some, so the new preview must run as well.
 */
internal fun carriedClipRuns(wroteNanos: Long, paused: Boolean, streaming: Boolean, sinceBindMs: Long): Boolean =
    streaming && !freshBind(sinceBindMs) && if (paused) sinceBindMs >= CARRIED_PAUSED_SETTLE_MS else wroteNanos > 0

internal enum class RecorderPauseAction { PAUSE, RESUME }

/**
 * Tracks whether CameraX's active recording is actually paused ([recorderPaused]) versus what [CameraUiState]
 * asks for, and decides when a pause, resume or stop may touch a clip carried over a lens switch (#299, #333).
 *
 * CameraX 1.7.0 crashes on `stop()` in `Recorder.onConfigured()` and throws a `NullPointerException` on `pause()`
 * in `Recorder.pauseInternal()` while the video encoder is being rebuilt for the new camera. An already paused
 * persistent recording is kept paused by `Recorder.onConfigured()` itself and needs no extra `pause()` call.
 */
internal class CarriedRecordingGate {
    private var carried: Any? = null
    private var carriedFromNanos = 0L
    var recordedNanos = 0L
    var recorderPaused = false
        private set

    fun onStarted() {
        carried = null
        carriedFromNanos = 0L
        recordedNanos = 0L
        recorderPaused = false
    }

    fun onCarryOver(kept: Any?) {
        carried = kept
        carriedFromNanos = recordedNanos
        if (kept == null) recorderPaused = false
    }

    fun onCleared() {
        carried = null
        recorderPaused = false
    }

    fun onApplied(action: RecorderPauseAction) {
        recorderPaused = action == RecorderPauseAction.PAUSE
    }

    /** Whether [clip] may receive `pause()`, `resume()` or `stop()` without racing `Recorder.onConfigured()`. */
    fun readyFor(clip: Any, binding: BindingStatus, streaming: Boolean?, sinceBindMs: Long): Boolean {
        if (binding == BindingStatus.BINDING) return false
        return carried !== clip || carriedClipRuns(
            wroteNanos = recordedNanos - carriedFromNanos,
            paused = recorderPaused,
            streaming = streaming != false,
            sinceBindMs = sinceBindMs,
        )
    }

    /** Next pause/resume call CameraX needs so it matches [wantPaused], or null when already aligned or stopping. */
    fun pendingPause(wantPaused: Boolean, stopping: Boolean): RecorderPauseAction? = when {
        stopping || wantPaused == recorderPaused -> null
        wantPaused -> RecorderPauseAction.PAUSE
        else -> RecorderPauseAction.RESUME
    }
}

internal const val TIME_LAPSE_FILE_PREFIX = "time-lapse-"

/** Free space kept beside a time-lapse recording and its copy (the recorder itself stops below 50 MB). */
private const val COPY_RESERVE_BYTES = 100L * 1024 * 1024

/** Minimum free budget for a time-lapse file before remuxing; below this we refuse upfront instead of losing the clip. */
private const val MIN_TIME_LAPSE_BYTES = 1L * 1024 * 1024

/** Maximum bytes a time-lapse cache file may occupy given [usableBytes], leaving room for the MediaStore copy. */
internal fun timeLapseSizeLimitBytes(usableBytes: Long): Long? {
    val budget = (usableBytes - COPY_RESERVE_BYTES) / 2
    return budget.takeIf { it >= MIN_TIME_LAPSE_BYTES }
}
