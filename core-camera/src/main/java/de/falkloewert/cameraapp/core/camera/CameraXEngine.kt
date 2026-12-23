package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Trace
import android.provider.MediaStore
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.CompositionSettings
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageCaptureLatencyEstimate
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.core.processing.concurrent.DualEdgeAntialiasing
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.HighSpeedVideoSessionConfig
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraXCapabilityScanner
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedPlanner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.camera.capability.concurrentFrontBack
import de.falkloewert.cameraapp.core.camera.capability.toCameraXQuality
import de.falkloewert.cameraapp.core.camera.media.AstroPhoto
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import de.falkloewert.cameraapp.core.camera.media.NightPhoto
import de.falkloewert.cameraapp.core.camera.media.SnapshotPhoto
import de.falkloewert.cameraapp.core.camera.media.TimeLapseClip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val FOCUS_AUTO_CANCEL_SECONDS = 3L

/** Pixel 9 Pro: the start sound lasts until about 0.45 s into the clip, which starts about 0.3 s after start(). */
private const val START_CUE_MUTE_MS = 1000L

/**
 * CameraX implementation of [CameraEngine]. All calls and state changes happen on the main thread.
 * Which use cases get bound depends on the mode: photo = preview + image capture (in an extension NIGHT
 * session while night is active, see [CameraStateReducer.nightActive]), video = preview +
 * video capture, slow motion = high-speed session (preview + video capture, always with preview), time lapse =
 * preview + video capture behind an effect that passes only the frames the clip keeps. The dual camera (photo or
 * video) binds back and front camera to one shared preview + video capture, which CameraX composites with the
 * bubble; a dual photo is a snapshot of that preview.
 * Photo (4:3 or 16:9, see [CaptureSettings]) and video (16:9) bind their preview with the aspect of the
 * capture, so the viewfinder shows what the file contains.
 * A video recording is persistent: a lens switch rebinds the same video capture, so the clip goes on with
 * the other camera. Leaving the foreground (lifecycle stop) or a camera error ends it as interrupted, as
 * CameraX would end a normal recording.
 * Exposure compensation goes through CameraX, the warmth shift through Camera2 interop: auto white balance
 * off with the last auto gains shifted (see [WarmthGains]), only in photo and video sessions.
 * Flash and torch are set on the bound session without rebind, like exposure.
 * Captures are stored through MediaStore as configured by [mediaConfig]; [initialSettings] are the lasting
 * settings the host app restored.
 * The host app grants CAMERA (and RECORD_AUDIO for sound) before binding.
 * Call [release] when the engine is no longer needed.
 */
class CameraXEngine(
    context: Context,
    private val mediaConfig: MediaConfig,
    initialSettings: CaptureSettings = CaptureSettings(),
    initialExposureEv: Float = 0f,
    initialWarmth: Float = 0f,
) : CameraEngine {

    private val context = context.applicationContext
    private val mainExecutor = this.context.mainExecutor
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Writes finished time-lapse clips; outlives [release], so a stopped clip is still saved. */
    private val fileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _capabilities = MutableStateFlow(CameraCapabilities.NOT_SCANNED)
    private val _state = MutableStateFlow(
        CameraUiState(
            settings = initialSettings,
            exposureEv = initialExposureEv.takeIf { it.isFinite() }?.coerceIn(-MAX_EXPOSURE_EV, MAX_EXPOSURE_EV) ?: 0f,
            warmth = initialWarmth.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        ),
    )
    override val capabilities: StateFlow<CameraCapabilities> = _capabilities
    override val state: StateFlow<CameraUiState> = _state

    /**
     * Preview target plus owner; ends itself like an unbind when the owner is destroyed. A persistent
     * recording ignores the lifecycle, so the stop ends it here instead of letting it run on without frames.
     */
    private inner class Attachment(
        val id: Int,
        val surfaceProvider: Preview.SurfaceProvider,
        val lifecycleOwner: LifecycleOwner,
        val snapshot: (() -> PreviewSnapshot?)?,
        val streaming: (() -> Boolean)?,
        val preparePreview: ((Boolean) -> Unit)?,
        val beforeRebind: (suspend () -> Unit)?,
    ) {
        private val observer = LifecycleEventObserver { _, event ->
            if (attachment !== this) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    interruptRecording()
                    interruptAstro()
                    emit(CameraEvent.Stopped)
                }
                Lifecycle.Event.ON_DESTROY -> dispatch(CameraAction.UnbindPreview)
                else -> Unit
            }
        }

        init {
            lifecycleOwner.lifecycle.addObserver(observer)
        }

        fun close() = lifecycleOwner.lifecycle.removeObserver(observer)
    }

    private var attachment: Attachment? = null
    private var nextAttachmentId = 0
    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var slowScanJob: Job? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var released = false

    /** Lenses where Ultra HDR failed once (bind or capture); they stay on plain JPEG until the engine ends. */
    private val ultraHdrFailed = mutableSetOf<LensFacing>()

    /** Same for the night extension: such lenses take normal photos until the engine ends. */
    private val nightFailed = mutableSetOf<LensFacing>()

    /** Lenses whose video session would not take the image capture for a photo while recording (#195). */
    private val videoPhotoFailed = mutableSetOf<LensFacing>()

    /** Session that is bound right now, see [BindPlan] and [canSkipRebind]. */
    private var boundPlan: BindPlan? = null

    /** When the last bind finished; a fresh session needs one poll before PreviewView reports its frames honestly. */
    private var lastBoundAt = 0L

    /** The bound dual camera and the width to height of its upright frame, see [bindDual]. */
    private class DualBinding(
        val pair: ConcurrentCamera,
        val viewfinderAspect: Float,
        val cameras: List<LiveCamera>,
        val inputs: DualEdgeAntialiasing.Inputs,
    )

    private var dualBinding: DualBinding? = null
    private var dualStartTimedOut = false

    /** The bound photo session runs the night extension. */
    private var boundNight = false

    /** Asks the bound night session for its estimate while no shot runs, see [watchNightEstimate]. */
    private var nightEstimateJob: Job? = null

    /** The night photo in flight, from the shutter press until it is saved into MediaStore. */
    @Volatile
    private var activeNightShot: NightShot? = null

    /** One night capture and its temporary cache file; [canceled] stays readable from the saving coroutine. */
    private class NightShot(val file: File) {
        @Volatile
        var canceled = false
    }

    /** Frame dropping of the bound time-lapse session, closed on unbind. */
    private var timeLapseEffect: OverlayEffect? = null

    /** Running astro capture (#224) and the short settle job before it opens its own Camera2 session. */
    private var astroSession: AstroCameraSession? = null
    private var astroStartJob: Job? = null
    private var lastAstroShakeElapsedMs: Long? = null

    /** Read on [effectThread] for every camera frame, replaced (not changed) from the main thread. */
    @Volatile
    private var frameSelector = FrameSelector(TimeLapse.frameIntervalNanos(TimeLapse.DEFAULT_FACTOR))

    /**
     * A bound camera with the exposure index, zoom and torch it has, so [syncAdjustments] only sends changes. Zoom starts
     * unknown: a camera may keep the ratio of an earlier session.
     */
    private inner class LiveCamera(camera: Camera) {
        val control: CameraControl = camera.cameraControl
        val info: CameraInfo = camera.cameraInfo
        var exposure = 0
        var zoom = Float.NaN
        var torch = false
        private val source = info.cameraState
        private val observer = Observer<CameraState> { onCameraState(this, it) }

        fun isOpen() = source.value?.type == CameraState.Type.OPEN
        fun watch() = source.observeForever(observer)
        fun unwatch() = source.removeObserver(observer)
    }

    /** The bound camera; in dual the back one, then the front one, whichever fills the frame. */
    private var live = emptyList<LiveCamera>()

    /** The camera in the frame, which zoom, focus and exposure are for. */
    private fun frameCamera(): LiveCamera? =
        if (live.size == 2 && _state.value.lens == LensFacing.FRONT) live[1] else live.firstOrNull()

    private fun onCameraState(changed: LiveCamera, cameraState: CameraState) {
        cameraState.error?.let { Log.w(TAG, "Camera ${cameraState.type} error ${it.code}", it.cause) }
        // A closed camera (background, taken by another app) drops the exposure compensation, zoom and torch, while the
        // wish stays (#112): the reopened one gets all of them again.
        when (cameraState.type) {
            CameraState.Type.CLOSING, CameraState.Type.CLOSED -> {
                changed.exposure = 0
                changed.zoom = Float.NaN
                changed.torch = false
            }
            CameraState.Type.OPEN -> syncAdjustments()
            else -> Unit
        }
        CameraHealth.evaluate(cameraState.type == CameraState.Type.OPEN, cameraState.error?.code)?.let {
            // Dual has recovered only once both cameras run again.
            if (it is CameraEvent.CameraRecovered && live.any { camera -> !camera.isOpen() }) return
            // A persistent recording would run on without frames; the closed camera dropped the torch.
            if (it is CameraEvent.CameraUnavailable) {
                interruptRecording()
                changed.torch = false
            }
            // The vendor may reject a stream after bindToLifecycle returns. Attribute the error to the
            // bound lens even if the user already selected another one during the freeze.
            val lens = boundPlan?.lens
            if (lens != null && cameraState.error?.code == CameraState.ERROR_STREAM_CONFIG && boundNight) {
                Log.w(TAG, "Night session rejected for $lens, rebinding without")
                nightFailed += lens
            }
            emit(it)
        }
    }

    /** Warmth the bound camera has, see [syncAdjustments]; dual offers none. */
    private var appliedWarmth = 0f

    /** Gains and color transform of the auto white balance, the base of a warmth shift. */
    private class AutoWhiteBalance(val gains: RggbChannelVector, val transform: ColorSpaceTransform)

    /** Written on the camera thread by [sessionWatcher], read on the main thread. */
    @Volatile
    private var autoWhiteBalance: AutoWhiteBalance? = null

    /** Counts unbinds, so late results of a released session cannot set [autoWhiteBalance]. */
    @Volatile
    private var session = 0

    private val _activePhysicalCamera = MutableStateFlow<String?>(null)

    /**
     * Physical camera the bound logical camera streams from right now (e.g. main or tele sensor), null where
     * the camera does not report it or in a night session. Diagnostics for tests: digital zoom on the main
     * sensor and a real tele look alike in the state, not in the picture. Tests read value directly.
     */
    val activePhysicalCamera: StateFlow<String?> = _activePhysicalCamera

    /** Autofocus of the latest frame (CaptureResult AF mode and state, lens distance in diopters). */
    internal data class FocusReading(val afMode: Int?, val afState: Int?, val diopters: Float?)

    private val readings = MutableStateFlow<PreviewReading?>(null)
    override val previewReading: StateFlow<PreviewReading?> = readings

    private val _focus = MutableStateFlow<FocusReading?>(null)

    /** Diagnostics for the acceptance test like [activePhysicalCamera]: does the session focus at all. */
    internal val focus: StateFlow<FocusReading?> = _focus

    /**
     * Follows the session bound now: the active physical camera and focus diagnostics and,
     * with [whiteBalance], the latest settled auto white balance (frames under a manual shift or while the camera
     * still searches do not count; throttled to 4 Hz once initialized).
     */
    private fun sessionWatcher(owner: Int, whiteBalance: Boolean) = object : CameraCaptureSession.CaptureCallback() {
        private var nextReadingMs = 0L
        private var nextAwbMs = 0L
        private var lastAfMode: Int? = null
        private var lastAfState: Int? = null
        private var lastDiopters: Float? = null

        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (owner != this@CameraXEngine.session) return
            val physicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            if (physicalId != _activePhysicalCamera.value) _activePhysicalCamera.value = physicalId
            val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val diopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            if (afMode != lastAfMode || afState != lastAfState || diopters != lastDiopters || _focus.value == null) {
                lastAfMode = afMode
                lastAfState = afState
                lastDiopters = diopters
                _focus.value = FocusReading(afMode, afState, diopters)
            }
            // The panel alone subscribes. Keep per-frame traffic out of CameraUiState and the rest of the UI.
            var nowMs = -1L
            if (readings.subscriptionCount.value == 0) {
                // Reopening the panel must not replay a measurement from a previous scene.
                if (readings.value != null) readings.value = null
            } else {
                nowMs = SystemClock.elapsedRealtime()
                if (nowMs >= nextReadingMs) {
                    nextReadingMs = nowMs + 250L
                    val reading = PreviewReading(
                        focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH),
                        aperture = result.get(CaptureResult.LENS_APERTURE),
                        autofocus = afMode in
                            CaptureResult.CONTROL_AF_MODE_AUTO..CaptureResult.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                        focusDiopters = diopters,
                        exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                        iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                        autoExposure = result.get(CaptureResult.CONTROL_AE_MODE)?.let { it != CaptureResult.CONTROL_AE_MODE_OFF } == true,
                    )
                    if (owner == this@CameraXEngine.session) readings.value = reading
                }
            }
            if (!whiteBalance) return
            val existingAwb = autoWhiteBalance
            if (existingAwb != null) {
                val now = if (nowMs >= 0L) nowMs else SystemClock.elapsedRealtime()
                if (now < nextAwbMs) return
                nextAwbMs = now + AWB_UPDATE_INTERVAL_MS
            }
            if (result.get(CaptureResult.CONTROL_AWB_MODE) != CaptureResult.CONTROL_AWB_MODE_AUTO) return
            // Only a settled white balance is a base for the shift: not searching, not inactive, not missing.
            val awbState = result.get(CaptureResult.CONTROL_AWB_STATE)
            if (awbState != CaptureResult.CONTROL_AWB_STATE_CONVERGED && awbState != CaptureResult.CONTROL_AWB_STATE_LOCKED) return
            val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return
            if (!WarmthGains.isValid(gains.red, gains.greenEven, gains.greenOdd, gains.blue)) return
            val transform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: return
            val first = autoWhiteBalance == null
            autoWhiteBalance = AutoWhiteBalance(gains, transform)
            if (first) {
                nextAwbMs = (if (nowMs >= 0L) nowMs else SystemClock.elapsedRealtime()) + AWB_UPDATE_INTERVAL_MS
                // A warmth wish that came with the session (#112) waited for these gains: send it now.
                if (_state.value.effectiveWarmth != 0f) {
                    mainExecutor.execute { if (owner == this@CameraXEngine.session) syncAdjustments() }
                }
            }
        }
    }

    /** Recording stopped by [interruptRecording]; its clip is reported as interrupted, not as a normal stop. */
    private var interrupted: Recording? = null

    private fun interruptRecording() {
        val running = recording ?: return
        interrupted = running
        running.stop()
    }

    /** Conflated: several quick actions collapse into one rebind with the latest state. */
    private val bindRequests = Channel<Unit>(Channel.CONFLATED)

    init {
        // Left by a process that died while recording or saving; no clip of this process exists yet.
        if (staleClipsCleared.compareAndSet(false, true)) {
            fileScope.launch {
                context.cacheDir.listFiles { f -> f.name.startsWith(TIME_LAPSE_FILE_PREFIX) }?.forEach { it.delete() }
            }
        }
        scope.launch { scanCapabilities() }
        scope.launch { for (request in bindRequests) bind() }
    }

    /**
     * Two-phase capability discovery: publishes fast startup capabilities ASAP so the initial
     * preview binds without waiting for ExtensionsManager, high-speed probing or concurrent enumeration, then
     * enriches capabilities and caches [extensions] in the background.
     */
    private suspend fun scanCapabilities(): CameraCapabilities {
        val fast = CameraXCapabilityScanner.scanFast(context, _state.value.lens)
        if (released) return fast.capabilities
        if (fast.provider != null && provider == null) provider = fast.provider
        _capabilities.value = fast.capabilities
        startEnrichmentIfNeeded()
        return fast.capabilities
    }

    private fun startEnrichmentIfNeeded() {
        val activeProvider = provider ?: return
        val fast = _capabilities.value
        if (fast.isEnriched || fast.scanError != null || slowScanJob?.isActive == true) return
        slowScanJob = scope.launch {
            val slow = CameraXCapabilityScanner.scanSlow(context, activeProvider, fast)
            if (released || !slow.capabilities.isEnriched) return@launch
            extensions = slow.extensions
            _capabilities.value = slow.capabilities
            publishSessionState(reconcileSession(_state.value))
        }
    }

    private fun planFor(state: CameraUiState, caps: CameraCapabilities, target: Attachment) =
        bindPlan(state, caps, target.id, extensions != null, nightFailed, ultraHdrFailed, videoPhotoFailed)

    /** Always compare against the latest wishes, including when a capture delayed Auto Night. */
    private fun reconcileSession(state: CameraUiState): CameraUiState {
        val target = attachment ?: return state
        val bound = boundPlan ?: return state
        return CameraStateReducer.reconcileSession(state, bound, planFor(state, _capabilities.value, target))
    }

    @MainThread
    override fun dispatch(action: CameraAction) {
        Trace.beginSection("CameraXEngine.dispatch")
        try {
            dispatchInternal(action)
        } finally {
            Trace.endSection()
        }
    }

    private fun dispatchInternal(action: CameraAction) {
        if (released) {
            val s = _state.value
            _state.value = s.copy(
                lastRejection = CameraError(CameraErrorCode.NOT_READY, "engine released"),
                rejectionSeq = s.rejectionSeq + 1,
            )
            return
        }
        val before = _state.value
        val reduction = CameraStateReducer.reduce(before, action, _capabilities.value)
        _state.value = reduction.state
        logTransition(before, reduction.state)
        if (!reduction.accepted) {
            if (reduction.state.rejectionSeq != before.rejectionSeq) {
                Log.i(TAG, "Rejected ${action::class.simpleName}: ${reduction.state.lastRejection}")
            }
            return
        }

        when (action) {
            is CameraAction.BindPreview -> {
                // A new preview target or a retry starts fresh, only a lens switch carries the clip over.
                recording?.stop()
                detach()
                // A destroyed owner never sends ON_DESTROY again, so attaching it would leak it.
                if (action.lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                    return emit(CameraEvent.BindFailed(CameraError(CameraErrorCode.BIND_FAILED, "lifecycle owner already destroyed")))
                }
                attachment = Attachment(nextAttachmentId++, action.surfaceProvider, action.lifecycleOwner, action.snapshot, action.streaming, action.preparePreview, action.beforeRebind)
                bindRequests.trySend(Unit)
            }
            CameraAction.UnbindPreview -> {
                detach()
                recording?.stop()
                unbind()
            }
            // Bound dual cameras swap frame and bubble in the composition alone (#302).
            is CameraAction.SelectLens -> {
                if (_state.value.dual) dualBinding?.let { applyComposition(it, restingBubble(it)) }
                if (_state.value.binding == BindingStatus.BINDING) {
                    bindRequests.trySend(Unit)
                } else {
                    frameCamera()?.let { emit(CameraEvent.DualSwapped(zoomRangeOf(it.info), exposureRangeOf(it.info))) }
                }
            }
            is CameraAction.SelectMode, is CameraAction.SetSlowMotionRate,
            is CameraAction.SetLight, is CameraAction.SetSceneDark, is CameraAction.SetPhotoAspect,
            is CameraAction.SetVideoQuality, is CameraAction.SetDual, is CameraAction.SetNightMode,
            is CameraAction.SetAstroMode, is CameraAction.RestoreSettings,
            ->
                if (_state.value.binding == BindingStatus.BINDING) bindRequests.trySend(Unit)
            // The factor is read when the recording starts.
            is CameraAction.SetTimeLapseFactor -> Unit
            is CameraAction.SetBubbleCorner, is CameraAction.SetBubbleSize, is CameraAction.SetBubbleStyle,
            is CameraAction.SetBubbleLooks, is CameraAction.SetBubbleBorderColor,
            ->
                dualBinding?.let { applyComposition(it, restingBubble(it)) }
            is CameraAction.MoveBubble -> dualBinding?.let {
                applyComposition(it, DualLayout.bubbleAt(action.x, action.y, _state.value.bubbleSize, it.viewfinderAspect))
            }
            is CameraAction.SetTargetRotation -> applyRotation(_state.value.targetRotation)
            CameraAction.CapturePhoto -> takePhoto()
            CameraAction.CancelNight -> {
                cancelNightCapture()
                if (_state.value.binding == BindingStatus.BINDING) bindRequests.trySend(Unit)
            }
            CameraAction.StartAstro -> startAstroCapture()
            CameraAction.StopAstro -> stopAstroCapture()
            CameraAction.CancelAstro -> cancelAstroCapture()
            is CameraAction.AstroShake ->
                if (action.shaking) astroSession?.let { lastAstroShakeElapsedMs = it.elapsedMs() }
            is CameraAction.FocusAt -> {
                releaseWhiteBalance()
                focusAt(action)
            }
            is CameraAction.SetZoom, is CameraAction.SetExposure, is CameraAction.SetWarmth, is CameraAction.SetTorch, CameraAction.ResetAdjustments -> Unit
            // Read when the next recording starts.
            is CameraAction.SetCaptureFolder -> Unit
            CameraAction.StartRecording -> startRecording()
            CameraAction.StopRecording -> recording?.stop()
            // An interrupted recording is stopped but kept until its finalize; CameraX throws on it then.
            CameraAction.PauseRecording -> runCatching { recording?.pause() }
            CameraAction.ResumeRecording -> runCatching { recording?.resume() }
        }
        // Also before a rebind: a manual white balance must not reach the next session.
        syncAdjustments()
    }

    /**
     * Unbinds the camera, drops owner and surface references and cancels the engine's coroutines; the
     * engine is unusable afterwards. A running recording still reports its result on [state].
     */
    @MainThread
    fun release() {
        released = true
        bindRequests.close()
        activeNightShot?.let { it.canceled = true }
        activeNightShot = null
        clearNightCache()
        detach()
        recording?.stop()
        unbind()
        _state.value = CameraStateReducer.reduce(_state.value, CameraAction.UnbindPreview, _capabilities.value).state
        scope.cancel()
    }

    private fun detach() {
        attachment?.close()
        attachment = null
    }

    /**
     * Binds the use cases of the current mode. Everything that may suspend (waits, the old preview's frozen
     * frame) precedes the atomic bind. Dual also waits after binding, rechecking ownership before publishing.
     */
    private suspend fun bind() {
        Trace.beginSection("CameraXEngine.bind")
        try {
            bindInternal()
        } finally {
            Trace.endSection()
        }
    }

    private suspend fun bindInternal() {
        val bindStarted = SystemClock.elapsedRealtime()
        var waitMs = 0L
        var freezeMs = 0L
        var heavyMs = 0L
        var unbindMs = 0L
        var useCasesMs = 0L
        var caps = _capabilities.first { it.isScanned }
        if (caps.scanError != null) {
            // A failed scan is not kept forever: every bind tries again.
            caps = scanCapabilities()
        }
        startEnrichmentIfNeeded()
        // No back camera (front-only tablet): bind the one the device has, the screen follows the state.
        _state.value = CameraStateReducer.withExistingLens(_state.value, caps)
        val attachmentBefore = attachment
        if (attachmentBefore != null) {
            val plan = planFor(_state.value, caps, attachmentBefore)
            // Only a session that is already bound can make this request a duplicate; a pending bind must never
            // be skipped, or the state would stay BINDING.
            if (canSkipRebind(boundPlan, plan, camera != null, _state.value.binding)) {
                Log.d(TAG, "Rebind skipped: ${plan.mode} ${plan.lens} dual=${plan.dual} is already bound")
                return
            }
        }
        val cameraProvider = try {
            provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return fail(CameraErrorCode.BIND_FAILED, t)
        }
        // CameraX 1.7.0 crashes its camera thread when a night extension session closes before its first frame
        // (ExtensionSessionWrapper: no frame number yet), and sessions torn down while still opening broke the Pixel
        // camera service (Falk 2026-12-01: Foto/Dual switched fast, "Kamera nicht verfuegbar"; measured: dual cameras
        // closed 10 ms after opening). So a session that opens or runs gets its first frame before it goes; switches
        // made meanwhile collapse into the one bind after. The first look right after a bind comes after one poll,
        // so the preview has taken in a bind just made (it reports the old session's frames until then).
        // ponytail: leaving the app (unbind, lifecycle stop) closes without this wait; guard it too if that crash shows.
        // Right after a bind the camera state still reads CLOSED or PENDING_OPEN (posted later; measured), so only a
        // reported error skips the wait.
        // ponytail: a camera another app holds (PENDING_OPEN) costs each rebind the full timeout; skip it if that bites.
        if (camera != null) {
            val now = SystemClock.elapsedRealtime()
            val sinceBind = now - lastBoundAt
            val error = live.any { it.info.cameraState.value?.error != null }
            if (dualBinding != null && !dualStartTimedOut && !error) {
                delay(dualWarmupRemaining(sinceBind))
            }
            if (!dualStartTimedOut && needsFirstFrameWait(attachment?.streaming?.invoke(), error, sinceBind)) {
                Trace.beginSection("CameraXEngine.waitFirstFrame")
                val streamed = try {
                    withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
                        if (freshBind(sinceBind)) delay(FIRST_FRAME_POLL_MS)
                        while (camera != null && attachment?.streaming?.invoke() == false) delay(FIRST_FRAME_POLL_MS)
                    } != null
                } finally {
                    waitMs = SystemClock.elapsedRealtime() - now
                    Trace.endSection()
                }
                Log.d(TAG, "Rebind waited $waitMs ms for the first frame (streamed=$streamed)")
            }
        }
        val closingDual = dualBinding
        val closingNight = boundNight
        val boundInfo = camera?.cameraInfo
        var closedAt = 0L
        // Keep the old session's last frame before the next session takes the surface; the capture runs off the main
        // thread and is bounded, so a slow copy cannot hold the switch. The state is read again afterwards.
        if (camera != null) {
            val freezeStarted = SystemClock.elapsedRealtime()
            Trace.beginSection("CameraXEngine.freeze")
            try {
                try {
                    withTimeoutOrNull(FREEZE_TIMEOUT_MS) {
                        val frozen = async(start = CoroutineStart.UNDISPATCHED) { attachment?.beforeRebind?.invoke() }
                        // The copy is requested and the surface keeps its last picture, so the old session closes
                        // meanwhile (#302). A clip films on until the last moment instead.
                        if (recording == null) {
                            unbind()
                            closedAt = SystemClock.elapsedRealtime()
                        }
                        frozen.await()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "beforeRebind failed", t)
                }
            } finally {
                freezeMs = SystemClock.elapsedRealtime() - freezeStarted
                Trace.endSection()
            }
        }
        // An independent guided session may now own the provider. A stale queued bind must not unbind it.
        if (attachment == null) return
        val switchingDual = closingDual != null || _state.value.dual
        if (switchingDual || closingNight) {
            val heavyStarted = SystemClock.elapsedRealtime()
            Trace.beginSection("CameraXEngine.closeHeavy")
            try {
                // The cameras open again in other roles; opened before the old binding let go, CameraX finds them busy
                // and retries for seconds (Pixel 9 Pro). Leaving night alone only needs the bound camera.
                recording?.stop()
                if (closedAt == 0L) {
                    unbind()
                    closedAt = SystemClock.elapsedRealtime()
                }
                val cameras = if (switchingDual) concurrentFrontBack(cameraProvider)?.toList().orEmpty() else listOfNotNull(boundInfo)
                withTimeoutOrNull(DUAL_CLOSE_TIMEOUT_MS) { awaitClosed(cameras) }
                // CLOSED precedes the physical teardown of a dual or night session (#185). The dual one says when it is
                // done: about 80 ms on the Pixel 9 Pro (#302).
                if (closingDual != null) {
                    withTimeoutOrNull(HEAVY_SESSION_SETTLE_MS) { closingDual.inputs.awaitReleased() }
                        ?: Log.w(TAG, "Dual session did not report its end")
                } else if (closingNight) {
                    delay(HEAVY_SESSION_SETTLE_MS - (SystemClock.elapsedRealtime() - closedAt))
                }
            } finally {
                heavyMs = SystemClock.elapsedRealtime() - heavyStarted
                Trace.endSection()
            }
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return bindFailed(CameraError(CameraErrorCode.PERMISSION_MISSING, "CAMERA not granted"))
        }
        // Enrichment publishes the extensions manager before its capabilities. Read both after all
        // suspension points so a dark scene discovered during freeze or teardown binds night directly.
        caps = _capabilities.value
        caps.scanError?.let { return bindFailed(CameraError(CameraErrorCode.BIND_FAILED, it)) }
        val current = _state.value
        val target = attachment ?: return
        val plan = planFor(current, caps, target)

        // A running video recording moves on to the new binding (lens switch), anything else ends here.
        val kept = recording.takeIf { current.isRecording && current.mode == CaptureMode.VIDEO && !current.dual }
        val keptCapture = videoCapture.takeIf { kept != null }
        // The running session closes here (the frozen frame was taken above), the preview turns black until the next one streams.
        if (kept == null) recording?.stop()
        val unbindStarted = SystemClock.elapsedRealtime()
        unbind()
        unbindMs = SystemClock.elapsedRealtime() - unbindStarted
        recording = kept
        // A paused clip stays paused on the new lens, as the state says.
        if (current.isPaused) runCatching { kept?.pause() }
        val selector = CameraSelector.Builder().requireLensFacing(current.lens.toCameraX()).build()
        val watchWhiteBalance = plan.watchWhiteBalance
        val useCasesStarted = SystemClock.elapsedRealtime()
        Trace.beginSection("CameraXEngine.bindUseCases")
        try {
            target.preparePreview?.invoke(current.dual)
            camera = if (current.dual) bindDual(cameraProvider, target, current) else when (current.mode) {
                CaptureMode.PHOTO -> bindPhoto(cameraProvider, target, selector, current, caps, plan)
                CaptureMode.VIDEO -> {
                    // ponytail: the kept recorder keeps its first resolution; check other lenses with a
                    // different HIGHEST quality if a device ever stalls after a switch.
                    val quality = plan.videoQuality
                    val capture = (keptCapture ?: VideoCapture.withOutput(recorder(quality))).also { videoCapture = it }
                    capture.targetRotation = current.targetRotation
                    bindVideo(
                        cameraProvider,
                        target,
                        selector,
                        capture,
                        watchWhiteBalance,
                        photo = if (plan.videoPhoto) videoSnapshotCapture(quality, current.targetRotation) else null,
                        lens = current.lens,
                    )
                }
                CaptureMode.SLOW_MOTION ->
                    bindSlowMotion(cameraProvider, target, selector, caps, current.lens, current.targetRotation, plan.slowMotionFps)
                CaptureMode.TIME_LAPSE ->
                    bindTimeLapse(
                        cameraProvider,
                        target,
                        selector,
                        current.targetRotation,
                        plan.videoQuality,
                        watchWhiteBalance,
                    )
            }
            live = dualBinding?.cameras ?: listOfNotNull(camera).map { LiveCamera(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            recording?.stop()
            unbind()
            return fail(CameraErrorCode.BIND_FAILED, t)
        } finally {
            useCasesMs = SystemClock.elapsedRealtime() - useCasesStarted
            Trace.endSection()
        }

        val bound = camera ?: return
        // bindToLifecycle returns well before the first composited frame. Until then keep BINDING:
        // a second tap changes only the wish, it must not tear down the pair while it opens (#185, #283). On the way out,
        // the secondary camera can still be closing when CameraX returns the single binding.
        // Dual can also have been wished while a night session closed above, so ask the bound state too.
        if ((switchingDual || current.dual) && target.streaming != null) {
            val start = SystemClock.elapsedRealtime()
            val gate = DualPreviewStart()
            while (attachment === target && camera === bound) {
                val foreground = target.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                when (gate.check(SystemClock.elapsedRealtime(), foreground, target.streaming())) {
                    DualPreviewStart.Status.WAIT -> delay(if (foreground) DUAL_START_POLL_MS else 250L)
                    DualPreviewStart.Status.READY -> break
                    DualPreviewStart.Status.TIMEOUT -> {
                        if (!current.dual) {
                            // Do not loop if even the single session cannot recover.
                            unbind()
                            return bindFailed(CameraError(CameraErrorCode.BIND_FAILED, "no preview after leaving dual"))
                        }
                        Log.w(TAG, "Dual preview did not start, returning to single camera")
                        dualStartTimedOut = true
                        emit(CameraEvent.DualStartTimedOut)
                        // Already BINDING. Use the normal teardown including CLOSED and settling, but
                        // do not wait a second time for the missing frame.
                        bindRequests.trySend(Unit)
                        return
                    }
                }
            }
            if (attachment !== target || camera !== bound) return
            // Also for the rebind below (astro tapped while dual opened): its warm-up counts from this first frame.
            lastBoundAt = SystemClock.elapsedRealtime()
            if (planFor(current, caps, target) != planFor(_state.value, _capabilities.value, target)) {
                bindRequests.trySend(Unit)
                return
            }
            Log.d(TAG, "Dual first frame after ${SystemClock.elapsedRealtime() - start} ms (dual=${current.dual})")
        }
        // Neutral until the Bound event below hands the wish (#112) to syncAdjustments; a camera that kept values drops them.
        for (it in live) {
            if (it.info.exposureState.exposureCompensationIndex != 0) it.control.setExposureCompensationIndex(0)
            it.exposure = 0
            it.torch = false
        }
        appliedWarmth = 0f
        // Dual may have been swapped while it opened, so ask the camera that is in the frame now.
        val frame = frameCamera() ?: return
        // Failure flags may have changed during bind. Record the actual session before publishing BOUND.
        boundPlan = planFor(current, caps, target)
        emit(
            CameraEvent.Bound(
                zoomRange = CameraStateReducer.zoomLimits(
                    zoomRangeOf(frame.info),
                    current.mode,
                    if (current.dual) _state.value.lens else current.lens,
                ),
                exposureRange = exposureRangeOf(frame.info),
                warmthAvailable = watchWhiteBalance &&
                    CameraStateReducer.warmthSupported(current.mode, boundNight || plan.astro, caps.forFacing(current.lens)),
                photoAspect = (imageCapture?.resolutionInfo?.resolution ?: videoCapture?.resolutionInfo?.resolution)
                    ?.takeIf { current.mode == CaptureMode.PHOTO }
                    ?.let(::aspectOf),
                night = boundNight,
                nightRefused = current.mode == CaptureMode.PHOTO && CameraStateReducer.nightActive(current, caps) && !boundNight,
                videoPhoto = current.mode == CaptureMode.VIDEO && !current.dual && imageCapture != null,
            ),
        )
        if (boundNight) imageCapture?.let(::watchNightEstimate)
        lastBoundAt = SystemClock.elapsedRealtime()
        Log.d(
            TAG,
            "Rebind ${plan.mode} ${plan.lens} dual=${plan.dual} took ${lastBoundAt - bindStarted} ms " +
                "(wait=$waitMs freeze=$freezeMs heavy=$heavyMs unbind=$unbindMs use=$useCasesMs)",
        )
        // A bind can succeed and still end with a dead preview (camera in use, disabled, ...).
        live.forEach { it.watch() }
    }

    private fun zoomRangeOf(info: CameraInfo): ZoomRange =
        info.zoomState.value?.let { ZoomRange(it.minZoomRatio, it.maxZoomRatio) } ?: ZoomRange.FIXED

    /** The session decides (extensions and high speed may offer less), so ask the bound camera. */
    private fun exposureRangeOf(info: CameraInfo): ExposureRange? {
        val exposure = info.exposureState.takeIf { it.isExposureCompensationSupported } ?: return null
        val range = exposure.exposureCompensationRange
        val step = exposure.exposureCompensationStep.toFloat()
        return if (range.lower < 0 && range.upper > 0 && step.isFinite() && step > 0f) {
            ExposureRange(range.lower, range.upper, step)
        } else {
            null
        }
    }

    /**
     * Suspends reactively until every camera in [cameras] reports [CameraState.Type.CLOSED], resuming on the
     * exact callback instead of polling. Observer cleanup is always dispatched to the main thread even when a
     * timeout cancels from a background thread.
     */
    @MainThread
    private suspend fun awaitClosed(cameras: List<CameraInfo>) {
        if (cameras.isEmpty() || cameras.all { it.cameraState.value?.type == CameraState.Type.CLOSED }) return
        suspendCancellableCoroutine { cont ->
            val registered = mutableListOf<Pair<LiveData<CameraState>, Observer<CameraState>>>()
            val finished = AtomicBoolean(false)
            fun cleanup() {
                val remove = {
                    registered.forEach { (source, observer) -> source.removeObserver(observer) }
                    registered.clear()
                }
                if (Looper.myLooper() == Looper.getMainLooper()) remove() else mainExecutor.execute(remove)
            }
            fun check() {
                if (finished.get()) return
                if (cameras.all { it.cameraState.value?.type == CameraState.Type.CLOSED } &&
                    finished.compareAndSet(false, true)
                ) {
                    cleanup()
                    cont.resume(Unit)
                }
            }
            cont.invokeOnCancellation {
                if (finished.compareAndSet(false, true)) cleanup()
            }
            for (info in cameras) {
                if (finished.get()) break
                val source = info.cameraState
                val observer = Observer<CameraState> { check() }
                registered += source to observer
                source.observeForever(observer)
            }
            check()
        }
    }

    /**
     * Preview and image capture share the photo aspect. With Ultra HDR the capture is a JPEG_R (a JPEG
     * container, so MediaStore keeps image/jpeg). Not every stream combination takes it, so a rejected bind
     * falls back to a plain JPEG instead of a dead viewfinder. With night enabled the session runs
     * the NIGHT extension, as plain JPEG; a rejected night bind falls back to the normal photo session.
     * Normal photos use [ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY] with JPEG quality 100 for fast shutter
     * response without experimental ZSL; night and astro keep [ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY].
     * CameraX fixes the extension mode per binding (ExtensionSessionConfig), so turning the night extension on
     * or off (Max <-> Auto in a bright scene, Aus <-> Auto in the dark) cannot switch a running session; it needs
     * this rebind, covered by the frozen frame (`ViewfinderTransition`, #238). Auto <-> Max in a dark scene stays
     * on one session because nightActive is true for both.
     */
    private fun bindPhoto(
        cameraProvider: ProcessCameraProvider,
        target: Attachment,
        selector: CameraSelector,
        current: CameraUiState,
        caps: CameraCapabilities,
        plan: BindPlan,
    ): Camera {
        val lens = plan.lens
        val night = extensions.takeIf { plan.night }
        // ponytail: a session without the wanted ratio falls back to another (reported in Bound, the viewfinder
        // follows); the preview may then keep the wanted ratio and show more than the file, check if it shows up.
        val ratio = when (current.settings.photoAspect) {
            PhotoAspect.RATIO_4_3 -> AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            PhotoAspect.RATIO_16_9 -> AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
        fun newCapture(ultraHdr: Boolean, captureMode: Int) = ImageCapture.Builder()
            .setTargetRotation(current.targetRotation)
            .setCaptureMode(captureMode)
            .setJpegQuality(100)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .apply { if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
            .build()
        if (night != null) {
            try {
                val capture = newCapture(ultraHdr = false, captureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                val session = ExtensionSessionConfig(ExtensionMode.NIGHT, night, newPreview(target, ratio, watchSession = false), capture)
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, session).also {
                    imageCapture = capture
                    boundNight = true
                }
            } catch (e: RuntimeException) {
                // Reported in Bound (nightRefused), so the state stops asking for night on this lens.
                Log.w(TAG, "Night bind failed for $lens, using the normal photo session", e)
                nightFailed += lens
                cameraProvider.unbindAll()
            }
        }
        // A refused night session falls back to the same plan as an ordinary photo.
        val photo = if (night != null) planFor(current, caps, target) else plan
        val captureMode = if (photo.astro) {
            ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        } else {
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        }
        fun bindWith(ultraHdr: Boolean): Camera {
            val capture = newCapture(ultraHdr, captureMode)
            val preview = newPreview(target, ratio, photo.watchWhiteBalance, astro = photo.astro)
            return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, preview, capture)
                .also { imageCapture = capture }
        }
        return try {
            bindWith(photo.ultraHdr)
        } catch (e: RuntimeException) {
            if (!photo.ultraHdr) throw e
            Log.w(TAG, "Ultra HDR bind failed for $lens, using JPEG", e)
            ultraHdrFailed += lens
            cameraProvider.unbindAll()
            bindWith(false)
        }
    }

    /**
     * Preview and video, plus [photo] for a photo while recording (#195) where the lens guarantees the three streams.
     * A session that still refuses it binds without, and the lens stays without for this engine: inside this branch,
     * so a clip carried over a lens switch goes on (the general catch in [bind] would end it).
     */
    private fun bindVideo(
        cameraProvider: ProcessCameraProvider,
        target: Attachment,
        selector: CameraSelector,
        capture: VideoCapture<Recorder>,
        watchWhiteBalance: Boolean,
        photo: ImageCapture?,
        lens: LensFacing,
    ): Camera {
        fun preview() = newPreview(
            target,
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY,
            watchWhiteBalance,
        )
        if (photo != null) {
            try {
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, preview(), capture, photo).also {
                    imageCapture = photo
                    // ponytail: logged to measure that the video keeps its quality next to the photo (#195); a lens
                    // that lowers it despite its hardware level needs a check here.
                    Log.i(TAG, "Video photo bound for $lens: video ${capture.resolutionInfo?.resolution}, photo ${photo.resolutionInfo?.resolution}")
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Video photo bind failed for $lens, recording without", e)
                videoPhotoFailed += lens
                cameraProvider.unbindAll()
            }
        }
        return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, preview(), capture)
    }

    /**
     * A JPEG at most the size of the video [quality] (null: the highest, up to UHD): that size is what the guaranteed
     * stream combination holds next to preview and video. Latency first, so the shot does not disturb the clip.
     */
    private fun videoSnapshotCapture(quality: VideoQuality?, rotation: Int): ImageCapture {
        val bound = when (quality) {
            VideoQuality.SD -> Size(720, 480)
            VideoQuality.HD -> Size(1280, 720)
            VideoQuality.FHD -> Size(1920, 1080)
            VideoQuality.UHD, null -> Size(3840, 2160)
        }
        return ImageCapture.Builder()
            .setTargetRotation(rotation)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(bound, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
    }

    /**
     * The night pill's seconds (#142): the extension's estimate follows the scene, so it is read once a second while
     * [capture] is bound and no shot runs (a running shot keeps its own [CameraUiState.nightTimes]). Not in
     * the background: the stopped app keeps its binding, but the extension session may be closed and throw.
     */
    private fun watchNightEstimate(capture: ImageCapture) {
        nightEstimateJob?.cancel()
        nightEstimateJob = scope.launch(Dispatchers.Main) {
            // Let bindInternal() finish and yield the frame to Compose before the first synchronous
            // vendor IPC call to realtimeCaptureLatencyEstimate.
            yield()
            while (isActive) {
                val started = attachment?.lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
                val current = _state.value
                if (started && current.binding == BindingStatus.BOUND && !current.nightCaptureRunning) {
                    val millis = runCatching { capture.realtimeCaptureLatencyEstimate }
                        .onFailure { Log.w(TAG, "Night estimate failed", it) }
                        .getOrNull()
                        ?.takeIf { it != ImageCaptureLatencyEstimate.UNDEFINED_IMAGE_CAPTURE_LATENCY }
                        ?.let { it.captureLatencyMillis + it.processingLatencyMillis }
                    if (millis != current.nightEstimateMs) emit(CameraEvent.NightEstimate(millis))
                }
                delay(NIGHT_ESTIMATE_INTERVAL_MS)
            }
        }
    }

    /**
     * Dual camera: [CameraUiState.lens] fills the frame, the other camera of the device's concurrent back + front
     * pair sits in the bubble. The back camera is always CameraX' primary one, so a swap is a new composition of the
     * running pair and never a rebind (#302). Both share one preview and one video capture in the frame of the photo aspect (or
     * 16:9 for video), the only combination CameraX composites (no image capture, hence the snapshot photo).
     * The bubble camera stays at 1x and neutral exposure, see [syncAdjustments].
     */
    private fun bindDual(cameraProvider: ProcessCameraProvider, target: Attachment, current: CameraUiState): Camera {
        val (back, front) = concurrentFrontBack(cameraProvider) ?: error("no concurrent back and front camera")
        val aspect = if (current.mode == CaptureMode.PHOTO) current.settings.photoAspect else PhotoAspect.RATIO_16_9
        val (ratio, strategy) = when (aspect) {
            PhotoAspect.RATIO_4_3 -> AspectRatio.RATIO_4_3 to AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            PhotoAspect.RATIO_16_9 -> AspectRatio.RATIO_16_9 to AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
        // Concurrent cameras guarantee streams up to 1440p only.
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
            .setAspectRatio(ratio)
            .setTargetAudioChannelCount(STEREO)
            .build()
        val capture = VideoCapture.withOutput(recorder).also {
            it.targetRotation = current.targetRotation
            videoCapture = it
        }
        val group = UseCaseGroup.Builder()
            .addUseCase(newPreview(target, strategy, watchSession = false))
            .addUseCase(capture)
            .build()
        val viewfinderAspect = aspect.short.toFloat() / aspect.long
        val bubbleFrame = DualLayout.bubble(current.bubbleCorner, current.bubbleSize, viewfinderAspect)
        val (backSettings, frontSettings) =
            composition(bubbleFrame, current.bubbleStyle, current.settings.bubbleBorderColor, current.lens)
        // CameraX hands out only the primary camera's control; the compositor sees the other camera while it binds.
        val inputs = DualEdgeAntialiasing.Inputs()
        DualEdgeAntialiasing.install(inputs)
        val cameras = cameraProvider.bindToLifecycle(
            listOf(
                ConcurrentCamera.SingleCameraConfig(back.cameraSelector, group, backSettings, target.lifecycleOwner),
                ConcurrentCamera.SingleCameraConfig(front.cameraSelector, group, frontSettings, target.lifecycleOwner),
            ),
        )
        // A recorder that fell back to the other ratio frames the photo (and the viewfinder, see Bound) differently.
        val boundAspect = capture.resolutionInfo?.resolution?.let(::aspectOf)?.takeIf { current.mode == CaptureMode.PHOTO }
        val primary = cameras.cameras.first()
        val secondary = checkNotNull(inputs.secondary) { "no control for the front camera" }
        val binding = DualBinding(
            cameras,
            boundAspect?.let { it.short.toFloat() / it.long } ?: viewfinderAspect,
            listOf(LiveCamera(primary), LiveCamera(secondary)),
            inputs,
        )
        dualBinding = binding
        // Also catches a bubble moved, resized or restyled while this bound from the older snapshot.
        applyComposition(binding, restingBubble(binding))
        return primary
    }

    /** Frame of a capture [size] in sensor orientation, either way round; between 4:3 (1.33) and 16:9 (1.78). */
    private fun aspectOf(size: Size): PhotoAspect {
        val ratio = maxOf(size.width, size.height).toFloat() / minOf(size.width, size.height)
        return if (ratio > 1.55f) PhotoAspect.RATIO_16_9 else PhotoAspect.RATIO_4_3
    }

    /**
     * Settings for the back and the front camera of the binding: the camera of [frameLens] full below, the other on
     * top in [bubble] in [style].
     */
    private fun composition(
        bubble: BubbleRect,
        style: BubbleStyle,
        borderColor: BubbleBorderColor,
        frameLens: LensFacing,
    ): Pair<CompositionSettings, CompositionSettings> {
        val placement = DualLayout.placement(bubble)
        val frame = CompositionSettings.Builder().setZOrder(0).build()
        val inBubble = CompositionSettings.Builder()
            .setOffset(placement.offsetX, placement.offsetY)
            .setScale(placement.scaleX, placement.scaleY)
            .setRoundedCornerRatio(style.cornerRatio)
            .setBorderWidthRatio(if (style.border) DualLayout.BORDER_RATIO else 0f)
            .setBorderColor(borderColor.argb)
            .setZOrder(1)
            .build()
        return if (frameLens == LensFacing.FRONT) inBubble to frame else frame to inBubble
    }

    /** The bubble in the state's corner and size. */
    private fun restingBubble(binding: DualBinding): BubbleRect =
        DualLayout.bubble(_state.value.bubbleCorner, _state.value.bubbleSize, binding.viewfinderAspect)

    /** Moves the bubble of the bound dual camera to [bubble], without rebind (also while recording). */
    private fun applyComposition(binding: DualBinding, bubble: BubbleRect) {
        val state = _state.value
        val (backSettings, frontSettings) = composition(bubble, state.bubbleStyle, state.settings.bubbleBorderColor, state.lens)
        binding.pair.setCompositionSettings(listOf(backSettings, frontSettings))
    }

    /**
     * High-speed session, tried per planned quality. Always with preview and without a ResolutionSelector
     * (measured on the Pixel 9 Pro: video-only records nothing, a selector throws).
     */
    private fun bindSlowMotion(
        cameraProvider: ProcessCameraProvider,
        target: Attachment,
        selector: CameraSelector,
        caps: CameraCapabilities,
        lens: LensFacing,
        rotation: Int,
        targetFps: Int?,
    ): Camera {
        val profiles = caps.forFacing(lens)?.highSpeed.orEmpty()
        // ponytail: a rate that does not bind falls back to the best one while the button still shows the
        // choice; report it in the state if a device ever lists a rate it cannot bind with a preview.
        val plans = (HighSpeedPlanner.plan(profiles, targetFps) + HighSpeedPlanner.plan(profiles)).distinct()
        require(plans.isNotEmpty()) { "no high-speed quality reported for $lens" }
        val failures = mutableListOf<String>()
        for (plan in plans) {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(plan.quality.toCameraXQuality()))
                .build()
            val capture = VideoCapture.withOutput(recorder).also { it.targetRotation = rotation }
            val preview = newPreview(target)
            val config = if (plan.fps != null) {
                HighSpeedVideoSessionConfig(
                    videoCapture = capture,
                    preview = preview,
                    frameRateRange = Range(plan.fps.lower, plan.fps.upper),
                    isSlowMotionEnabled = true,
                )
            } else {
                HighSpeedVideoSessionConfig(videoCapture = capture, preview = preview, isSlowMotionEnabled = true)
            }
            try {
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, config).also {
                    videoCapture = capture
                }
            } catch (t: Throwable) {
                cameraProvider.unbindAll()
                failures += "${plan.quality}: ${t::class.simpleName}: ${t.message}"
            }
        }
        error("high-speed binding failed (${failures.joinToString(" | ")})")
    }

    /**
     * Video binding whose recording gets only the frames [frameSelector] keeps, with their real timestamps;
     * the preview stays live. The effect's queue depth 0 decides per frame as it arrives.
     */
    private fun bindTimeLapse(
        cameraProvider: ProcessCameraProvider,
        target: Attachment,
        selector: CameraSelector,
        rotation: Int,
        quality: VideoQuality?,
        watchWhiteBalance: Boolean,
    ): Camera {
        // ponytail: an effect error only logs, the clip then misses frames; report it if a device ever fails.
        val effect = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, effectHandler) {
            Log.e(TAG, "Time-lapse effect failed", it)
        }
        timeLapseEffect = effect
        effect.setOnDrawListener { frame -> frameSelector.keep(frame.timestampNanos) }
        val capture = VideoCapture.withOutput(recorder(quality)).also {
            it.targetRotation = rotation
            videoCapture = it
        }
        val group = UseCaseGroup.Builder()
            .addUseCase(
                newPreview(
                    target,
                    AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY,
                    watchWhiteBalance,
                ),
            )
            .addUseCase(capture)
            .addEffect(effect)
            .build()
        return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, group)
    }

    /** [quality] from [CameraStateReducer.videoQuality]; null (a lens without quality data) takes the highest. */
    private fun recorder(quality: VideoQuality?) = Recorder.Builder()
        .setQualitySelector(
            if (quality == null) {
                QualitySelector.from(Quality.HIGHEST)
            } else {
                // The capability list says the lens has it; the fallback only guards against a session that disagrees.
                QualitySelector.from(quality.toCameraXQuality(), FallbackStrategy.lowerQualityOrHigherThan(quality.toCameraXQuality()))
            },
        )
        // The camcorder profile asks for mono on the Pixel; a device without stereo falls back on its own.
        .setTargetAudioChannelCount(STEREO)
        .build()

    /**
     * [aspect] null leaves the choice to CameraX, which the high-speed session needs (a selector throws there).
     * [watchWhiteBalance] keeps [autoWhiteBalance] current, the base of a warmth shift; [watchSession] false
     * (extensions) attaches no session callback at all, see [sessionWatcher].
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun newPreview(
        target: Attachment,
        aspect: AspectRatioStrategy? = null,
        watchWhiteBalance: Boolean = false,
        watchSession: Boolean = true,
        astro: Boolean = false,
    ) =
        Preview.Builder()
            .apply {
                if (aspect != null) setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                // Extensions take no Camera2 interop callback.
                if (watchSession || astro) {
                    val extender = Camera2Interop.Extender(this)
                    if (watchSession) extender.setSessionCaptureCallback(sessionWatcher(session, watchWhiteBalance))
                    if (astro) {
                        // Astro (#224): focus at infinity by default, no autofocus hunting in the dark.
                        extender.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        extender.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                    }
                }
            }
            .build()
            .also { it.surfaceProvider = target.surfaceProvider }

    private fun applyRotation(rotation: Int) {
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    /** Also drops a warmth shift: the same camera may come back in the next session with its options. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun unbind() {
        Trace.beginSection("CameraXEngine.unbind")
        try {
            unbindInternal()
        } finally {
            Trace.endSection()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun unbindInternal() {
        activeNightShot?.let { it.canceled = true }
        activeNightShot = null
        camera?.takeIf { appliedWarmth != 0f }?.let { Camera2CameraControl.from(it.cameraControl).clearCaptureRequestOptions() }
        appliedWarmth = 0f
        session++
        autoWhiteBalance = null
        _activePhysicalCamera.value = null
        _focus.value = null
        readings.value = null
        live.forEach { it.unwatch() }
        live = emptyList()
        provider?.unbindAll()
        nightEstimateJob?.cancel()
        nightEstimateJob = null
        timeLapseEffect?.close()
        timeLapseEffect = null
        astroStartJob?.cancel()
        astroStartJob = null
        astroSession?.cancel()
        astroSession = null
        lastAstroShakeElapsedMs = null
        dualBinding = null
        dualStartTimedOut = false
        camera = null
        boundNight = false
        imageCapture = null
        videoCapture = null
        recording = null
        boundPlan = null
        lastBoundAt = 0L
    }

    /**
     * Starts the astro capture (#224): closes the CameraX preview and opens the own Camera2 session after a short
     * settle (the camera service needs the old session closed, as with dual and night sessions).
     */
    private fun startAstroCapture() {
        if (astroSession != null || astroStartJob?.isActive == true) return
        val current = _state.value
        val cameraCaps = _capabilities.value.forFacing(current.lens)
            ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no camera for astro"))
        val cameraId = cameraCaps.cameraId
        val lens = current.lens
        val rotation = current.targetRotation
        val aspect = current.settings.photoAspect
        val folder = current.captureFolder
        lastAstroShakeElapsedMs = null
        val boundInfo = camera?.cameraInfo
        recording?.stop()
        unbind()
        var sessionRef: AstroCameraSession? = null
        astroStartJob = scope.launch {
            if (boundInfo != null) {
                withTimeoutOrNull(ASTRO_CLOSE_TIMEOUT_MS) { awaitClosed(listOf(boundInfo)) }
            }
            delay(ASTRO_SESSION_SETTLE_MS)
            if (_state.value.astroCapture == null) return@launch
            val created = AstroCameraSession(
                context = context,
                cameraId = cameraId,
                lensFacing = lens,
                targetRotation = rotation,
                aspect = aspect,
                subfolder = folder,
                mainExecutor = mainExecutor,
                save = { frame, degrees ->
                    AstroPhoto.save(context, frame, degrees, contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder))
                },
                shakeWarning = { manual, elapsed -> astroShakeWarning(lastAstroShakeElapsedMs, elapsed, manual) },
                onProgress = { elapsedMs, totalMs, frames, preview, saving ->
                    if (astroSession === sessionRef) emit(CameraEvent.AstroProgress(elapsedMs, totalMs, frames, preview, saving))
                },
                onFinished = { result ->
                    if (astroSession === sessionRef) {
                        astroSession = null
                        lastAstroShakeElapsedMs = null
                        emit(CameraEvent.Finished(result))
                        if (attachment != null &&
                            (_state.value.binding == BindingStatus.BOUND || _state.value.binding == BindingStatus.BINDING)
                        ) {
                            bindRequests.trySend(Unit)
                        }
                    }
                },
            )
            sessionRef = created
            astroSession = created
            created.start()
        }
    }

    private fun stopAstroCapture() {
        val session = astroSession
        if (_state.value.astroCapture == null) {
            // The reducer already aborted the state (X before the first frame): drop the frames without saving.
            astroStartJob?.cancel()
            astroStartJob = null
            astroSession = null
            session?.cancel()
            lastAstroShakeElapsedMs = null
            if (_state.value.binding == BindingStatus.BOUND) bindRequests.trySend(Unit)
        } else if (session != null && session.hasFrames()) {
            session.stop(manual = true)
        } else {
            astroStartJob?.cancel()
            astroStartJob = null
            astroSession = null
            session?.cancel()
            lastAstroShakeElapsedMs = null
            emit(failure(CameraErrorCode.CAPTURE_FAILED, "no astro frames"))
            if (_state.value.binding == BindingStatus.BOUND) bindRequests.trySend(Unit)
        }
    }

    private fun cancelAstroCapture() {
        astroStartJob?.cancel()
        astroStartJob = null
        val session = astroSession
        astroSession = null
        session?.cancel()
        lastAstroShakeElapsedMs = null
        if (attachment != null && _state.value.binding == BindingStatus.BOUND) bindRequests.trySend(Unit)
    }

    /** The app left the foreground with an astro capture pending: drop it and clear the pending photo. */
    private fun interruptAstro() {
        if (astroSession == null && astroStartJob?.isActive != true && _state.value.astroCapture == null) return
        astroStartJob?.cancel()
        astroStartJob = null
        val session = astroSession
        astroSession = null
        session?.cancel()
        lastAstroShakeElapsedMs = null
        if (_state.value.astroCapture != null) {
            emit(failure(CameraErrorCode.CAPTURE_FAILED, "astro interrupted"))
        }
    }

    private fun takePhoto() {
        if (_state.value.dual) return takeDualPhoto()
        // CAPTURE_FAILED marks it a photo result: while recording any other failure would read as the end of the clip.
        val capture = imageCapture ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no image capture bound"))
        if (boundNight) return takeNightPhoto(capture)
        val folder = _state.value.captureFolder
        val options = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder),
        ).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureProcessProgressed(progress: Int) {
                    emit(CameraEvent.CaptureProgress(progress))
                }

                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val uri = outputFileResults.savedUri
                    emit(
                        if (uri != null) {
                            CameraEvent.Finished(CameraResult.Saved(uri.toString(), CaptureMode.PHOTO, subfolder = folder))
                        } else {
                            failure(CameraErrorCode.CAPTURE_FAILED, "no URI returned")
                        },
                    )
                }

                override fun onError(exception: ImageCaptureException) {
                    // Attribute a failed shot to its original pipeline before Finished reconciles the plan.
                    // A closed camera (home, lens switch) or full storage says nothing about that pipeline.
                    if (exception.imageCaptureError == ImageCapture.ERROR_CAPTURE_FAILED ||
                        exception.imageCaptureError == ImageCapture.ERROR_UNKNOWN
                    ) {
                        if (capture.outputFormat == ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) {
                            Log.w(TAG, "Ultra HDR capture failed for ${_state.value.lens}, rebinding with JPEG", exception)
                            ultraHdrFailed += _state.value.lens
                        }
                    }
                    emit(failure(CameraErrorCode.CAPTURE_FAILED, exception.message))
                }
            },
        )
    }

    /**
     * A night shot writes into a cache file instead of MediaStore: CameraX can finish or drop an aborted extension
     * request without a callback, and a canceled photo must never appear in the gallery. Only a still-active shot
     * moves its file into MediaStore.
     */
    private fun takeNightPhoto(capture: ImageCapture) {
        val lens = _state.value.lens
        val folder = _state.value.captureFolder
        val values = contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder)
        val pressedAt = SystemClock.elapsedRealtime()
        // A closing extension session throws here (see watchNightEstimate); the shot goes on without an estimate.
        val estimate = runCatching { capture.realtimeCaptureLatencyEstimate }
            .onFailure { Log.w(TAG, "Night estimate failed", it) }
            .getOrNull()
        if (estimate != null) {
            Log.i(TAG, "Night shot: estimate capture ${estimate.captureLatencyMillis} ms + processing ${estimate.processingLatencyMillis} ms")
            if (estimate != ImageCaptureLatencyEstimate.UNDEFINED_IMAGE_CAPTURE_LATENCY) {
                emit(CameraEvent.CaptureEstimate(NightTimes(estimate.captureLatencyMillis, estimate.processingLatencyMillis)))
            }
        }
        clearNightCache()
        val dir = File(context.cacheDir, NIGHT_CACHE_DIR).apply { mkdirs() }
        val shot = NightShot(File(dir, "night-${SystemClock.elapsedRealtime()}-${System.nanoTime()}.jpg"))
        activeNightShot = shot
        val options = ImageCapture.OutputFileOptions.Builder(shot.file).build()
        try {
            capture.takePicture(
                options,
                mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onCaptureProcessProgressed(progress: Int) {
                        if (activeNightShot !== shot || shot.canceled) return
                        Log.i(TAG, "Night shot: progress $progress % after ${SystemClock.elapsedRealtime() - pressedAt} ms")
                        emit(CameraEvent.CaptureProgress(progress))
                    }

                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        if (activeNightShot !== shot || shot.canceled) {
                            shot.file.delete()
                            return
                        }
                        Log.i(TAG, "Night shot: captured after ${SystemClock.elapsedRealtime() - pressedAt} ms, saving")
                        fileScope.launch { finishNightShot(shot, values, folder, pressedAt) }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (activeNightShot !== shot || shot.canceled) {
                            Log.i(TAG, "Night shot: canceled, callback ignored (${exception.message})")
                            shot.file.delete()
                            return
                        }
                        activeNightShot = null
                        shot.file.delete()
                        if (exception.imageCaptureError == ImageCapture.ERROR_CAPTURE_FAILED ||
                            exception.imageCaptureError == ImageCapture.ERROR_UNKNOWN
                        ) {
                            Log.w(TAG, "Night capture failed for $lens, rebinding without", exception)
                            nightFailed += lens
                        }
                        emit(failure(CameraErrorCode.CAPTURE_FAILED, exception.message))
                    }
                },
            )
        } catch (t: Throwable) {
            if (activeNightShot === shot) activeNightShot = null
            shot.file.delete()
            Log.w(TAG, "Night capture could not start", t)
            emit(failure(CameraErrorCode.CAPTURE_FAILED, t.message))
        }
    }

    private suspend fun finishNightShot(shot: NightShot, values: ContentValues, folder: String?, pressedAt: Long) {
        fun active() = activeNightShot === shot && !shot.canceled
        val result = try {
            val uri = NightPhoto.save(context, shot.file, values, ::active)
            if (uri == null) {
                Log.i(TAG, "Night shot: canceled, temp file dropped")
                null
            } else {
                Log.i(TAG, "Night shot: saved after ${SystemClock.elapsedRealtime() - pressedAt} ms")
                CameraResult.Saved(uri, CaptureMode.PHOTO, subfolder = folder)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Night shot could not be saved", t)
            CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}"))
        } finally {
            shot.file.delete()
        }
        withContext(Dispatchers.Main) {
            if (!active()) {
                if (result is CameraResult.Saved) {
                    fileScope.launch { runCatching { context.contentResolver.delete(result.uri.toUri(), null, null) } }
                }
                if (activeNightShot === shot) activeNightShot = null
                return@withContext
            }
            activeNightShot = null
            if (result != null) emit(CameraEvent.Finished(result))
        }
    }

    private fun cancelNightCapture() {
        val shot = activeNightShot
        shot?.canceled = true
        activeNightShot = null
        shot?.file?.delete()
        clearNightCache()
        Log.i(TAG, "Night shot: canceled")
    }

    private fun clearNightCache() {
        File(context.cacheDir, NIGHT_CACHE_DIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * The composited preview as it is on screen right now, saved as photo, upright for the way the phone is held.
     * ponytail: screen resolution and no EXIF; capture the composited frame if CameraX ever composites an image
     * capture.
     */
    private fun takeDualPhoto() {
        val snapshot = attachment?.snapshot?.invoke()
            ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no preview snapshot"))
        val clockwise = DualLayout.snapshotTurn(snapshot.displayRotation, _state.value.targetRotation)
        val folder = _state.value.captureFolder
        val values = contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder)
        fileScope.launch {
            val result = try {
                CameraResult.Saved(SnapshotPhoto.save(context, snapshot.bitmap, clockwise, values).toString(), CaptureMode.PHOTO, subfolder = folder)
            } catch (t: Throwable) {
                Log.w(TAG, "Dual photo could not be saved", t)
                CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}"))
            }
            withContext(Dispatchers.Main) { emit(CameraEvent.Finished(result)) }
        }
    }

    /**
     * A new tap means a new look at the scene: a held warmth shift gives the white balance back to the camera, so the
     * next settled auto frame (sessionWatcher) becomes the base again and [syncAdjustments] puts the shift on it.
     * The picture is auto for a moment. ponytail: measured on the Pixel only, see docs/datenmodell.md.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun releaseWhiteBalance() {
        val bound = camera ?: return
        if (appliedWarmth == 0f) return
        Camera2CameraControl.from(bound.cameraControl).clearCaptureRequestOptions()
        appliedWarmth = 0f
        autoWhiteBalance = null
    }

    private fun focusAt(tap: CameraAction.FocusAt) {
        val bound = frameCamera() ?: return
        // PreviewView computes its point for the primary camera, in dual the back one.
        val point = if (live.size == 2 && bound === live[1]) {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            DisplayOrientedMeteringPointFactory(display, bound.info, 1f, 1f).createPoint(tap.x, tap.y)
        } else {
            tap.point
        }
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(FOCUS_AUTO_CANCEL_SECONDS, TimeUnit.SECONDS)
            .build()
        // Without any region the camera supports (fixed focus, some high-speed sessions) the call would fail.
        if (!bound.info.isFocusMeteringSupported(action)) return
        // The result future is not observed: a newer tap cancels the older one, which is meant.
        bound.control.startFocusAndMetering(action)
    }

    /**
     * Sends exposure, warmth, flash and torch of the state to the bound camera where they differ from what it
     * has. The result futures are not observed: a newer value cancels an older one, which is meant.
     * ponytail: a torch the camera refuses (overheated, used elsewhere) still shows as on; observe TorchState
     * if that shows up.
     */
    private fun syncAdjustments() {
        val bound = camera ?: return
        val state = _state.value
        val caps = _capabilities.value
        imageCapture?.let { capture ->
            val flash = if (CameraStateReducer.flashActive(state, caps, boundNight)) {
                ImageCapture.FLASH_MODE_ON
            } else {
                ImageCapture.FLASH_MODE_OFF
            }
            if (capture.flashMode != flash) capture.flashMode = flash
        }
        val torch = CameraStateReducer.torchActive(state, caps)
        // The first camera has the flash unit: the only one, or the back one of the dual pair.
        live.firstOrNull()?.takeIf { it.torch != torch }?.let {
            it.control.enableTorch(torch)
            it.torch = torch
        }
        val frame = frameCamera()
        for (it in live) {
            val zoom = if (it === frame) state.zoomRatio else 1f
            if (zoom != it.zoom) {
                it.control.setZoomRatio(zoom)
                it.zoom = zoom
            }
            val exposure = if (it === frame) state.effectiveExposure else 0
            if (exposure != it.exposure) {
                it.control.setExposureCompensationIndex(exposure)
                it.exposure = exposure
            }
        }
        if (state.effectiveWarmth != appliedWarmth) {
            if (applyWarmth(bound, state.effectiveWarmth)) appliedWarmth = state.effectiveWarmth
        }
    }

    /**
     * 0 hands the white balance back to the camera. Otherwise auto white balance goes off and the last auto
     * gains, shifted by [WarmthGains], stay fixed with the auto color transform.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyWarmth(bound: Camera, warmth: Float): Boolean {
        val control = Camera2CameraControl.from(bound.cameraControl)
        if (warmth == 0f) {
            control.clearCaptureRequestOptions()
            return true
        }
        // ponytail: no settled auto frame yet (first frames of a session) means no shift, the next slider move
        // tries again; apply a cached wish on the first result if that ever shows as a dead first move.
        val base = autoWhiteBalance ?: return false
        val g = base.gains
        val raw = floatArrayOf(g.red, g.greenEven, g.greenOdd, g.blue)
        if (!WarmthGains.isValid(raw)) return false
        val shifted = WarmthGains.shift(raw, warmth)
        control.setCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
                .setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
                )
                .setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_GAINS,
                    RggbChannelVector(shifted[0], shifted[1], shifted[2], shifted[3]),
                )
                .setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_TRANSFORM, base.transform)
                .build(),
        )
        return true
    }

    // RECORD_AUDIO is checked right here; without it the clip is recorded silent instead of failing.
    @SuppressLint("MissingPermission")
    @OptIn(ExperimentalPersistentRecording::class)
    private fun startRecording() {
        val capture = videoCapture ?: return emit(failure(CameraErrorCode.NOT_READY, "no video capture bound"))
        val mode = _state.value.mode
        val factor = _state.value.timeLapseFactor
        val folder = _state.value.captureFolder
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
        // Callbacks arrive asynchronously, so `started` is assigned before the first one runs.
        lateinit var started: Recording
        started = try {
            (if (withAudio) pending.withAudioEnabled(initialMuted = true) else pending).start(mainExecutor) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    // A late finalize of an old recording must neither drop nor end a newer one in the state.
                    val newerRunning = recording != null && recording !== started
                    if (recording === started) recording = null
                    val uri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY }?.toString()
                    val error = if (interrupted === started && event.error == VideoRecordEvent.Finalize.ERROR_NONE) {
                        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                    } else {
                        event.error
                    }
                    if (interrupted === started) interrupted = null
                    val resolution = RecordingOutcome.resolve(error, uri, mode, event.cause?.message, folder)
                    if (timeLapseFile != null) return@start finishTimeLapse(timeLapseFile, resolution.result, values)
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
    private fun finishTimeLapse(file: File, recorded: CameraResult, values: ContentValues) {
        if (recorded !is CameraResult.Saved) {
            file.delete()
            return emit(CameraEvent.Finished(recorded))
        }
        fileScope.launch {
            val result = try {
                val uri = TimeLapseClip.save(context, file, values)
                CameraResult.Saved(uri.toString(), CaptureMode.TIME_LAPSE, recorded.endReason, recorded.subfolder)
            } catch (t: Throwable) {
                // Also errors (out of memory): the recording must end in the state either way.
                Log.w(TAG, "Time-lapse clip could not be saved", t)
                CameraResult.Failed(CameraError(CameraErrorCode.RECORDING_FAILED, "${t::class.simpleName}: ${t.message}"))
            } finally {
                file.delete()
            }
            withContext(Dispatchers.Main) { emit(CameraEvent.Finished(result)) }
        }
    }

    private fun contentValues(mode: CaptureMode, rootDir: String, subfolder: String? = null) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, MediaNaming.fileName(mediaConfig, mode, Instant.now()))
        put(MediaStore.MediaColumns.MIME_TYPE, MediaNaming.mimeType(mode))
        put(MediaStore.MediaColumns.RELATIVE_PATH, MediaNaming.relativePath(rootDir, mediaConfig, subfolder))
    }

    private fun emit(event: CameraEvent) {
        if (event !is CameraEvent.CaptureProgress && event !is CameraEvent.NightEstimate) Log.i(TAG, "Event $event")
        val next = CameraStateReducer.reduce(_state.value, event)
        publishSessionState(
            when (event) {
                is CameraEvent.Finished, is CameraEvent.CameraUnavailable, CameraEvent.CameraRecovered -> reconcileSession(next)
                else -> next
            },
        )
    }

    /** Publish BINDING before queuing the bind, so the first-frame and freeze waits cannot accept a new shot. */
    private fun publishSessionState(next: CameraUiState) {
        val before = _state.value
        _state.value = next
        logTransition(before, next)
        if (before.binding != BindingStatus.BINDING && next.binding == BindingStatus.BINDING) bindRequests.trySend(Unit)
        // A new session takes the exposure and warmth wish again, a closed one lets go of it.
        syncAdjustments()
    }

    private fun failure(code: CameraErrorCode, message: String?) =
        CameraEvent.Finished(CameraResult.Failed(CameraError(code, message)))

    /** Also ends a recording a lens switch wanted to carry over; its Finished follows the failed bind. */
    private fun bindFailed(error: CameraError) {
        boundPlan = null
        lastBoundAt = 0L
        recording?.stop()
        emit(CameraEvent.BindFailed(error))
    }

    private fun fail(code: CameraErrorCode, t: Throwable) {
        boundPlan = null
        lastBoundAt = 0L
        Log.w(TAG, "Bind failed ($code)", t)
        bindFailed(CameraError(code, "${t::class.simpleName}: ${t.message}"))
    }

    /** One log line per change of what the camera is set to, so a device log shows the way to a fault. */
    private fun logTransition(before: CameraUiState, after: CameraUiState) {
        if (before.binding != after.binding || before.lens != after.lens || before.mode != after.mode || before.dual != after.dual) {
            Log.i(TAG, "State ${after.binding} lens=${after.lens} mode=${after.mode} dual=${after.dual}")
        }
    }

    private fun LensFacing.toCameraX(): Int = when (this) {
        LensFacing.BACK -> CameraSelector.LENS_FACING_BACK
        LensFacing.FRONT -> CameraSelector.LENS_FACING_FRONT
    }
}

private const val TAG = "CameraXEngine"

private const val NIGHT_ESTIMATE_INTERVAL_MS = 1_000L

/** Cache folder for night captures until they are saved or canceled; never visible in the gallery. */
private const val NIGHT_CACHE_DIR = "night-capture"

private const val TIME_LAPSE_FILE_PREFIX = "time-lapse-"

/** Audio channels of every recording with sound (video and dual). */
private const val STEREO = 2

/** Free space kept beside a time-lapse recording and its copy (the recorder itself stops below 50 MB). */
private const val COPY_RESERVE_BYTES = 100L * 1024 * 1024

/** Minimum free budget for a time-lapse file before remuxing; below this we refuse upfront instead of losing the clip. */
private const val MIN_TIME_LAPSE_BYTES = 1L * 1024 * 1024

/** Maximum bytes a time-lapse cache file may occupy given [usableBytes], leaving room for the MediaStore copy. */
internal fun timeLapseSizeLimitBytes(usableBytes: Long): Long? {
    val budget = (usableBytes - COPY_RESERVE_BYTES) / 2
    return budget.takeIf { it >= MIN_TIME_LAPSE_BYTES }
}

/** How long a dual/night rebind waits for the old cameras to close. */
private const val DUAL_CLOSE_TIMEOUT_MS = 1500L

/** How long a rebind waits for the first frame of the bound session, and how often it looks. */
private const val FIRST_FRAME_TIMEOUT_MS = 1500L
internal const val FIRST_FRAME_POLL_MS = 30L

/** How often a dual start looks for its first frame. Unlike [FIRST_FRAME_POLL_MS] nothing relies on the pause. */
private const val DUAL_START_POLL_MS = 10L

/** Pause after a night session closed, and the longest one after a dual session, before the next opens (see `bind`, #185). */
private const val HEAVY_SESSION_SETTLE_MS = 300L

/** Allow physical CameraX teardown to finish after CLOSED before opening Camera2 directly. */
private const val ASTRO_SESSION_SETTLE_MS = 150L

/** Max time astro waits reactively for the CameraX preview camera to reach CLOSED (#224). */
private const val ASTRO_CLOSE_TIMEOUT_MS = 300L

/** Steady-state auto white balance sampling interval in [CameraXEngine.sessionWatcher] (4 Hz). */
private const val AWB_UPDATE_INTERVAL_MS = 250L

/**
 * How long a rebind waits for the frozen preview frame. The old session keeps streaming meanwhile, so waiting
 * longer costs no black frame; a too short limit (150 ms until #238) dropped the frame under load and made the
 * switch black instead. Bounded so a hung copy cannot hold the switch forever.
 */
private const val FREEZE_TIMEOUT_MS = 2500L

private val staleClipsCleared = AtomicBoolean(false)

/**
 * GL thread of the time-lapse effects, one per process and never quit: CameraX releases an effect's input
 * surface on it after the camera let go, which can be after the engine is released.
 */
private val effectHandler: Handler by lazy { Handler(HandlerThread("TimeLapseEffect").apply { start() }.looper) }
