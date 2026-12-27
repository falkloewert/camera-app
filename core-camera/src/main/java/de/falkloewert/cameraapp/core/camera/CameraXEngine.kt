package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.os.SystemClock
import android.os.Trace
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.MainThread
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraXCapabilityScanner
import de.falkloewert.cameraapp.core.camera.capability.concurrentFrontBack
import de.falkloewert.cameraapp.core.camera.capability.toCameraX
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import de.falkloewert.cameraapp.core.camera.media.TimeLapseClip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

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
    private val _zoomOverview = MutableStateFlow<ZoomOverview?>(null)
    override val zoomOverview: StateFlow<ZoomOverview?> = _zoomOverview

    private var attachment: PreviewAttachment? = null
    private var nextAttachmentId = 0
    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var slowScanJob: Job? = null
    private var camera: Camera? = null
    private var released = false

    /** Session that is bound right now, see [BindPlan] and [canSkipRebind]. */
    private var boundPlan: BindPlan? = null

    /** When the last bind finished; a fresh session needs one poll before PreviewView reports its frames honestly. */
    private var lastBoundAt = 0L

    private val sessionReadings: SessionReadings = SessionReadings(
        mainExecutor,
        wantsWarmth = { _state.value.effectiveWarmth != 0f },
        onFirstWhiteBalance = ::syncAdjustments,
    )
    private val useCases: BoundUseCases = BoundUseCases(
        extensions = { extensions },
        frameSelector = { clips.frameSelector },
        sessionWatcher = sessionReadings::watcher,
        planFor = ::planFor,
        overview = ZoomOverviewFeed(
            wanted = { _state.value.zoomRatio >= ZOOM_OVERVIEW_UNTIL },
            publish = { _zoomOverview.value = it },
        ),
    )
    private val dual: DualCameras = DualCameras(_state, useCases, ::onCameraState)
    private val controls: CameraControls =
        CameraControls(this.context, _state, _capabilities, useCases, sessionReadings, scope)
    private val photo: PhotoCapture = PhotoCapture(
        context = this.context,
        mainExecutor = mainExecutor,
        scope = scope,
        fileScope = fileScope,
        state = _state,
        useCases = useCases,
        attachment = { attachment },
        contentValues = ::contentValues,
        emit = ::emit,
    )
    private val clips: ClipRecorder = ClipRecorder(
        context = this.context,
        mainExecutor = mainExecutor,
        scope = scope,
        fileScope = fileScope,
        state = _state,
        useCases = useCases,
        streaming = { attachment?.streaming?.invoke() },
        lastBoundAt = { lastBoundAt },
        contentValues = ::contentValues,
        emit = ::emit,
    )
    private val astro: AstroControl = AstroControl(
        context = this.context,
        mainExecutor = mainExecutor,
        scope = scope,
        state = _state,
        capabilities = _capabilities,
        boundCameraInfo = { camera?.cameraInfo },
        attached = { attachment != null },
        stopRecording = { clips.recording?.stop() },
        unbind = ::unbind,
        requestBind = { bindRequests.trySend(Unit) },
        contentValues = ::contentValues,
        emit = ::emit,
    )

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
            if (it is CameraEvent.CameraRecovered && controls.live.any { camera -> !camera.isOpen() }) return
            // A persistent recording would run on without frames; the closed camera dropped the torch.
            if (it is CameraEvent.CameraUnavailable) {
                clips.interruptRecording()
                changed.torch = false
            }
            // The vendor may reject a stream after bindToLifecycle returns. Attribute the error to the
            // bound lens even if the user already selected another one during the freeze.
            val lens = boundPlan?.lens
            if (lens != null && cameraState.error?.code == CameraState.ERROR_STREAM_CONFIG && useCases.boundNight) {
                Log.w(TAG, "Night session rejected for $lens, rebinding without")
                useCases.nightFailed += lens
            }
            emit(it)
        }
    }

    /** Time lapses an earlier run could not save ([TimeLapseClip.keep]): once more, into the gallery. */
    private fun saveLeftTimeLapses() {
        TimeLapseClip.unsaved(context.noBackupFilesDir).forEach { file ->
            try {
                TimeLapseClip.save(context, file, contentValues(CaptureMode.TIME_LAPSE, Environment.DIRECTORY_MOVIES, null))
                file.delete()
            } catch (t: Throwable) {
                Log.w(TAG, "Time-lapse clip still cannot be saved", t)
            }
        }
    }

    /** The attached preview's lifecycle owner changed, see [PreviewAttachment]. */
    private fun onLifecycle(source: PreviewAttachment, event: Lifecycle.Event) {
        if (attachment !== source) return
        when (event) {
            Lifecycle.Event.ON_STOP -> {
                clips.interruptRecording()
                astro.interruptAstro()
                emit(CameraEvent.Stopped)
            }
            Lifecycle.Event.ON_DESTROY -> dispatch(CameraAction.UnbindPreview)
            else -> Unit
        }
    }

    /**
     * Physical camera the bound logical camera streams from right now (e.g. main or tele sensor), null where
     * the camera does not report it or in a night session. Diagnostics for tests: digital zoom on the main
     * sensor and a real tele look alike in the state, not in the picture. Tests read value directly.
     */
    val activePhysicalCamera: StateFlow<String?> = sessionReadings.activePhysicalCamera

    /** Autofocus of the latest frame (CaptureResult AF mode and state, lens distance in diopters). */
    internal data class FocusReading(val afMode: Int?, val afState: Int?, val diopters: Float?)

    override val previewReading: StateFlow<PreviewReading?> = sessionReadings.previewReading

    /** Diagnostics for the acceptance test like [activePhysicalCamera]: does the session focus at all. */
    internal val focus: StateFlow<FocusReading?> = sessionReadings.focus

    /** Conflated: several quick actions collapse into one rebind with the latest state. */
    private val bindRequests = Channel<Unit>(Channel.CONFLATED)

    init {
        // Left by a process that died while recording or saving; no clip of this process exists yet.
        if (staleClipsCleared.compareAndSet(false, true)) {
            fileScope.launch {
                context.cacheDir.listFiles { f -> f.name.startsWith(TIME_LAPSE_FILE_PREFIX) }?.forEach { it.delete() }
                saveLeftTimeLapses()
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

    private fun planFor(state: CameraUiState, caps: CameraCapabilities, target: PreviewAttachment): BindPlan =
        bindPlan(state, caps, target.id, extensions != null, useCases.nightFailed, useCases.ultraHdrFailed, useCases.videoPhotoFailed, useCases.overviewFailed)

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
                clips.recording?.stop()
                detach()
                // A destroyed owner never sends ON_DESTROY again, so attaching it would leak it.
                if (action.lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                    return emit(CameraEvent.BindFailed(CameraError(CameraErrorCode.BIND_FAILED, "lifecycle owner already destroyed")))
                }
                attachment = PreviewAttachment(nextAttachmentId++, action.surfaceProvider, action.lifecycleOwner, action.snapshot, action.streaming, action.preparePreview, action.beforeRebind, ::onLifecycle)
                bindRequests.trySend(Unit)
            }
            CameraAction.UnbindPreview -> {
                detach()
                clips.recording?.stop()
                unbind()
            }
            // Bound dual cameras swap frame and bubble in the composition alone (#302).
            is CameraAction.SelectLens -> {
                if (_state.value.dual) dual.restBubble()
                if (_state.value.binding == BindingStatus.BINDING) {
                    bindRequests.trySend(Unit)
                } else {
                    controls.frameCamera()?.let { emit(CameraEvent.DualSwapped(zoomRangeOf(it.info), exposureRangeOf(it.info))) }
                }
            }
            is CameraAction.SelectMode, is CameraAction.SetSlowMotionRate,
            is CameraAction.SetLight, is CameraAction.SetSceneDark, is CameraAction.SetPhotoAspect, is CameraAction.SetPhotoResolution,
            is CameraAction.SetVideoQuality, is CameraAction.SetDual, is CameraAction.SetNightMode,
            is CameraAction.SetAstroMode, is CameraAction.RestoreSettings,
            ->
                if (_state.value.binding == BindingStatus.BINDING) bindRequests.trySend(Unit)
            // The factor is read when the recording starts.
            is CameraAction.SetTimeLapseFactor -> Unit
            is CameraAction.SetBubbleCorner, is CameraAction.SetBubbleSize, is CameraAction.SetBubbleStyle,
            is CameraAction.SetBubbleLooks, is CameraAction.SetBubbleBorderColor,
            ->
                dual.restBubble()
            is CameraAction.MoveBubble -> dual.moveBubble(action.x, action.y)
            is CameraAction.SetTargetRotation -> useCases.applyRotation(_state.value.targetRotation)
            CameraAction.CapturePhoto -> photo.takePhoto()
            CameraAction.CancelNight -> {
                photo.cancelNightCapture()
                if (_state.value.binding == BindingStatus.BINDING) bindRequests.trySend(Unit)
            }
            CameraAction.StartAstro -> astro.startAstroCapture()
            CameraAction.StopAstro -> astro.stopAstroCapture()
            CameraAction.CancelAstro -> astro.cancelAstroCapture()
            is CameraAction.AstroShake ->
                if (action.shaking) astro.shake()
            is CameraAction.FocusAt -> {
                sessionReadings.releaseWhiteBalance(camera)
                controls.focusAt(action)
            }
            is CameraAction.SetZoom, is CameraAction.SetExposure, is CameraAction.SetWarmth, is CameraAction.SetTorch, CameraAction.ResetAdjustments -> Unit
            // Read when the next recording starts.
            is CameraAction.SetCaptureFolder -> Unit
            CameraAction.StartRecording -> clips.startRecording()
            CameraAction.StopRecording -> clips.stopRecording()
            CameraAction.PauseRecording, CameraAction.ResumeRecording -> clips.syncPause()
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
        photo.abandonNightShot()
        photo.clearNightCache()
        detach()
        clips.recording?.stop()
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
        if (camera != null) {
            waitMs = awaitRunningSession(
                lastBoundAt = lastBoundAt,
                error = controls.live.any { it.info.cameraState.value?.error != null },
                dualOpen = dual.dualBinding != null,
                dualStartTimedOut = { dual.dualStartTimedOut },
                cameraBound = { camera != null },
                streaming = { attachment?.streaming?.invoke() },
            )
        }
        val closingDual = dual.dualBinding
        val closingNight = useCases.boundNight
        val boundInfo = camera?.cameraInfo
        var closed = false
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
                        if (clips.recording == null) {
                            unbind()
                            closed = true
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
                clips.recording?.stop()
                if (!closed) unbind()
                val cameras = if (switchingDual) concurrentFrontBack(cameraProvider)?.toList().orEmpty() else listOfNotNull(boundInfo)
                awaitHeavySessionGone(cameras, closingDual, closingNight, mainExecutor)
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
        val kept = clips.recording.takeIf { current.isRecording && current.mode == CaptureMode.VIDEO && !current.dual }
        val keptCapture = useCases.videoCapture.takeIf { kept != null }
        // The running session closes here (the frozen frame was taken above), the preview turns black until the next one streams.
        if (kept == null) clips.recording?.stop()
        val unbindStarted = SystemClock.elapsedRealtime()
        unbind()
        unbindMs = SystemClock.elapsedRealtime() - unbindStarted
        clips.carryOver(kept)
        val selector = CameraSelector.Builder().requireLensFacing(current.lens.toCameraX()).build()
        val watchWhiteBalance = plan.watchWhiteBalance
        val useCasesStarted = SystemClock.elapsedRealtime()
        Trace.beginSection("CameraXEngine.bindUseCases")
        try {
            target.preparePreview?.invoke(current.dual)
            camera = if (current.dual) dual.bindDual(cameraProvider, target, current) else when (current.mode) {
                CaptureMode.PHOTO -> useCases.bindPhoto(cameraProvider, target, selector, current, caps, plan)
                CaptureMode.VIDEO -> {
                    // ponytail: the kept recorder keeps its first resolution; check other lenses with a
                    // different HIGHEST quality if a device ever stalls after a switch.
                    val quality = plan.videoQuality
                    val capture = (keptCapture ?: VideoCapture.withOutput(useCases.recorder(quality))).also { useCases.videoCapture = it }
                    capture.targetRotation = current.targetRotation
                    useCases.bindVideo(
                        cameraProvider,
                        target,
                        selector,
                        capture,
                        watchWhiteBalance,
                        photo = if (plan.videoPhoto) useCases.videoSnapshotCapture(quality, current.targetRotation) else null,
                        lens = current.lens,
                    )
                }
                CaptureMode.SLOW_MOTION ->
                    useCases.bindSlowMotion(cameraProvider, target, selector, caps, current.lens, current.targetRotation, plan.slowMotionFps)
                CaptureMode.TIME_LAPSE ->
                    useCases.bindTimeLapse(
                        cameraProvider,
                        target,
                        selector,
                        current.targetRotation,
                        plan.videoQuality,
                        watchWhiteBalance,
                    )
            }
            controls.live = dual.dualBinding?.cameras ?: listOfNotNull(camera).map { LiveCamera(it, ::onCameraState) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            clips.recording?.stop()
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
            if (dualPreviewTimedOut(target, target.streaming) { attachment === target && camera === bound }) {
                if (!current.dual) {
                    // Do not loop if even the single session cannot recover.
                    unbind()
                    return bindFailed(CameraError(CameraErrorCode.BIND_FAILED, "no preview after leaving dual"))
                }
                Log.w(TAG, "Dual preview did not start, returning to single camera")
                dual.dualStartTimedOut = true
                emit(CameraEvent.DualStartTimedOut)
                // Already BINDING. Use the normal teardown including CLOSED and settling, but
                // do not wait a second time for the missing frame.
                bindRequests.trySend(Unit)
                return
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
        controls.neutralize()
        // Dual may have been swapped while it opened, so ask the camera that is in the frame now.
        val frame = controls.frameCamera() ?: return
        // Failure flags may have changed during bind. Record the actual session before publishing BOUND.
        boundPlan = planFor(current, caps, target)
        emit(
            CameraEvent.Bound(
                zoomRange = CameraStateReducer.zoomLimits(
                    caps.forFacing(current.lens)?.nightZoomRange?.takeIf { useCases.boundNight } ?: zoomRangeOf(frame.info),
                    current.mode,
                    if (current.dual) _state.value.lens else current.lens,
                ),
                exposureRange = exposureRangeOf(frame.info),
                warmthAvailable = watchWhiteBalance &&
                    CameraStateReducer.warmthSupported(current.mode, useCases.boundNight || plan.astro, caps.forFacing(current.lens)),
                photoAspect = (useCases.imageCapture?.resolutionInfo?.resolution ?: useCases.videoCapture?.resolutionInfo?.resolution)
                    ?.takeIf { current.mode == CaptureMode.PHOTO }
                    ?.let(::aspectOf),
                night = useCases.boundNight,
                nightRefused = current.mode == CaptureMode.PHOTO && CameraStateReducer.nightActive(current, caps) && !useCases.boundNight,
                videoPhoto = current.mode == CaptureMode.VIDEO && !current.dual && useCases.imageCapture != null,
            ),
        )
        if (useCases.boundNight) useCases.imageCapture?.let(photo::watchNightEstimate)
        lastBoundAt = SystemClock.elapsedRealtime()
        Log.d(
            TAG,
            "Rebind ${plan.mode} ${plan.lens} dual=${plan.dual} took ${lastBoundAt - bindStarted} ms " +
                "(wait=$waitMs freeze=$freezeMs heavy=$heavyMs unbind=$unbindMs use=$useCasesMs)",
        )
        // A bind can succeed and still end with a dead preview (camera in use, disabled, ...).
        controls.live.forEach { it.watch() }
    }

    private fun syncAdjustments() {
        controls.sync(camera)
    }

    /** Also drops a warmth shift: the same camera may come back in the next session with its options. */
    private fun unbind() {
        Trace.beginSection("CameraXEngine.unbind")
        try {
            unbindInternal()
        } finally {
            Trace.endSection()
        }
    }

    private fun unbindInternal() {
        photo.abandonNightShot()
        sessionReadings.reset(camera)
        controls.release()
        provider?.unbindAll()
        photo.stopNightEstimate()
        useCases.closeTimeLapseEffect()
        astro.release()
        dual.reset()
        camera = null
        useCases.forget()
        _zoomOverview.value = null
        clips.recording = null
        boundPlan = null
        lastBoundAt = 0L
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

    /** Also ends a recording a lens switch wanted to carry over; its Finished follows the failed bind. */
    private fun bindFailed(error: CameraError) {
        boundPlan = null
        lastBoundAt = 0L
        clips.recording?.stop()
        emit(CameraEvent.BindFailed(error))
    }

    private fun fail(code: CameraErrorCode, t: Throwable) {
        Log.w(TAG, "Bind failed ($code)", t)
        bindFailed(CameraError(code, "${t::class.simpleName}: ${t.message}"))
    }

    /** One log line per change of what the camera is set to, so a device log shows the way to a fault. */
    private fun logTransition(before: CameraUiState, after: CameraUiState) {
        if (before.binding != after.binding || before.lens != after.lens || before.mode != after.mode || before.dual != after.dual) {
            Log.i(TAG, "State ${after.binding} lens=${after.lens} mode=${after.mode} dual=${after.dual}")
        }
    }
}

internal const val ENGINE_TAG = "CameraXEngine"

private const val TAG = ENGINE_TAG

internal fun failure(code: CameraErrorCode, message: String?) =
    CameraEvent.Finished(CameraResult.Failed(CameraError(code, message)))

/**
 * How long a rebind waits for the frozen preview frame. The old session keeps streaming meanwhile, so waiting
 * longer costs no black frame; a too short limit (150 ms until #238) dropped the frame under load and made the
 * switch black instead. Bounded so a hung copy cannot hold the switch forever.
 */
private const val FREEZE_TIMEOUT_MS = 2500L

private val staleClipsCleared = AtomicBoolean(false)
