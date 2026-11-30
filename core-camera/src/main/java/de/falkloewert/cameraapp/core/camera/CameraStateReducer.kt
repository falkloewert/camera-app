package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange

/** Asynchronous outcomes reported by an engine back into the reducer. */
sealed interface CameraEvent {
    data class Bound(val zoomRange: ZoomRange) : CameraEvent
    data class BindFailed(val error: CameraError) : CameraEvent

    /** The bound camera reports an error, e.g. in use by another app. */
    data class CameraUnavailable(val error: CameraError) : CameraEvent

    /** The camera is open again without error. */
    data object CameraRecovered : CameraEvent

    /** Processing progress of a running photo capture in percent (extensions such as night report it). */
    data class CaptureProgress(val percent: Int) : CameraEvent

    /** A capture or recording ended; also ends a running recording. */
    data class Finished(val result: CameraResult) : CameraEvent
}

/** [accepted] false means the action was rejected: the state carries the reason, nothing must be done. */
data class Reduction(val state: CameraUiState, val accepted: Boolean)

/** Hardware-independent state logic shared by [CameraXEngine] and [FakeCameraEngine]. */
object CameraStateReducer {

    private val ROTATIONS = 0..3 // Surface.ROTATION_0..ROTATION_270

    /** The high-speed session runs on the main camera only, so there is nothing to zoom out to. */
    private const val SLOW_MOTION_MIN_ZOOM = 1f

    /** Zoom limits of [range] as usable in [mode]. */
    private fun limits(mode: CaptureMode, range: ZoomRange): ZoomRange =
        if (mode == CaptureMode.SLOW_MOTION) range.withFloor(SLOW_MOTION_MIN_ZOOM) else range

    /** Video sub-modes that need a lens capability; elsewhere they fall back to normal video. */
    private fun supports(mode: CaptureMode, lens: LensFacing, caps: CameraCapabilities): Boolean {
        val camera = caps.forFacing(lens)
        return when (mode) {
            CaptureMode.SLOW_MOTION -> camera?.supportsSlowMotion == true
            CaptureMode.TIME_LAPSE -> camera?.supportsTimeLapse == true
            CaptureMode.PHOTO, CaptureMode.VIDEO -> true
        }
    }

    /** Whether the photo binding of [state] runs the night extension. */
    fun nightActive(state: CameraUiState, caps: CameraCapabilities): Boolean =
        state.nightMode && state.mode == CaptureMode.PHOTO && caps.forFacing(state.lens)?.supportsNight == true

    fun reduce(state: CameraUiState, action: CameraAction, caps: CameraCapabilities): Reduction =
        when (action) {
            is CameraAction.BindPreview ->
                accept(state.copy(binding = BindingStatus.BINDING, cameraError = null))

            // Pending captures fail with the closed camera; resetting keeps a lost callback from sticking.
            CameraAction.UnbindPreview ->
                accept(state.copy(binding = BindingStatus.UNBOUND, cameraError = null).withoutPendingPhotos())

            is CameraAction.SelectLens -> when {
                action.facing == state.lens -> ignore(state)
                // A video recording survives the rebind (persistent recording); slow motion and time lapse
                // record on one lens only.
                state.isRecording && (state.mode != CaptureMode.VIDEO || state.isStopping) ->
                    reject(state, CameraErrorCode.NOT_READY, "${state.mode} recording running")
                !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                caps.forFacing(action.facing) == null ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.facing} camera")
                else -> accept(
                    rebinding(
                        state.copy(
                            lens = action.facing,
                            zoomRatio = state.zoomRange.clamp(1f),
                            // Slow motion and time lapse are not offered by every lens, fall back to normal video.
                            mode = if (supports(state.mode, action.facing, caps)) state.mode else CaptureMode.VIDEO,
                        ),
                    ),
                )
            }

            is CameraAction.SelectMode -> when {
                action.mode == state.mode -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                !supports(action.mode, state.lens, caps) && !caps.isScanned ->
                    reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                !supports(action.mode, state.lens, caps) ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.mode} on ${state.lens}")
                else -> {
                    // A zoom-out from the previous mode must not carry into slow motion.
                    val range = limits(action.mode, state.zoomRange)
                    accept(
                        rebinding(
                            state.copy(mode = action.mode, zoomRange = range, zoomRatio = range.clamp(state.zoomRatio)),
                        ),
                    )
                }
            }

            is CameraAction.SetZoom -> {
                val zoom = state.zoomRange.clamp(action.ratio)
                if (zoom == state.zoomRatio) ignore(state) else accept(state.copy(zoomRatio = zoom))
            }

            is CameraAction.SetNightMode -> when {
                action.enabled == state.nightMode -> ignore(state)
                action.enabled && !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                action.enabled && caps.forFacing(state.lens)?.supportsNight != true ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no night mode on ${state.lens}")
                else -> state.copy(nightMode = action.enabled).let {
                    // Only the photo binding changes; elsewhere the wish waits for photo mode.
                    accept(if (nightActive(it, caps) != nightActive(state, caps)) rebinding(it) else it)
                }
            }

            is CameraAction.SetSlowMotionRate -> when {
                action.fps == state.slowMotionFps -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                action.fps !in caps.forFacing(state.lens)?.slowMotionRates.orEmpty() ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.fps} fps slow motion on ${state.lens}")
                else -> state.copy(slowMotionFps = action.fps).let {
                    accept(if (state.mode == CaptureMode.SLOW_MOTION) rebinding(it) else it)
                }
            }

            is CameraAction.SetTimeLapseFactor -> when {
                action.factor == state.timeLapseFactor -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                action.factor !in TimeLapse.FACTORS ->
                    reject(state, CameraErrorCode.INVALID_ARGUMENT, "no ${action.factor}x time lapse")
                else -> accept(state.copy(timeLapseFactor = action.factor))
            }

            is CameraAction.SetTargetRotation -> when {
                action.rotation !in ROTATIONS ->
                    reject(state, CameraErrorCode.INVALID_ARGUMENT, "invalid rotation ${action.rotation}")
                action.rotation == state.targetRotation -> ignore(state)
                else -> accept(state.copy(targetRotation = action.rotation))
            }

            CameraAction.CapturePhoto -> when {
                state.mode != CaptureMode.PHOTO || state.binding != BindingStatus.BOUND || state.isRecording ->
                    reject(state, CameraErrorCode.NOT_READY, "photo needs bound photo mode")
                nightActive(state, caps) -> accept(
                    state.copy(photosInProgress = state.photosInProgress + 1, nightCaptureRunning = true, captureProgress = null),
                )
                else -> accept(triggered(state, ShutterTrigger.PHOTO).copy(photosInProgress = state.photosInProgress + 1))
            }

            // A tap on a dead or not yet bound viewfinder is no error, there is just nothing to focus.
            is CameraAction.FocusAt -> if (state.binding == BindingStatus.BOUND) accept(state) else ignore(state)

            CameraAction.StartRecording -> when {
                state.mode == CaptureMode.PHOTO || state.binding != BindingStatus.BOUND || state.isRecording ->
                    reject(state, CameraErrorCode.NOT_READY, "recording needs bound video mode")
                else -> accept(triggered(state, ShutterTrigger.RECORDING_START).copy(isRecording = true))
            }

            // Stays "recording" until the engine reports Finished (stopping is asynchronous).
            // Unbind and rebind end a running recording the same way, see [BindPreview]/[UnbindPreview].
            CameraAction.StopRecording ->
                if (state.isRecording && !state.isStopping) accept(state.copy(isStopping = true)) else ignore(state)
        }

    fun reduce(state: CameraUiState, event: CameraEvent): CameraUiState = when (event) {
        is CameraEvent.Bound -> {
            val range = limits(state.mode, event.zoomRange)
            state.copy(
                binding = BindingStatus.BOUND,
                cameraError = null,
                zoomRange = range,
                zoomRatio = range.clamp(state.zoomRatio),
            )
        }
        // A running recording stays until its Finished: the engine stops it, the clip is still saved.
        is CameraEvent.BindFailed -> state.copy(
            binding = BindingStatus.FAILED,
            cameraError = null,
            lastResult = CameraResult.Failed(event.error),
            resultSeq = state.resultSeq + 1,
        )
        // Late camera state callbacks of an already released binding must not change anything.
        is CameraEvent.CameraUnavailable ->
            if (state.binding == BindingStatus.BOUND || state.binding == BindingStatus.UNAVAILABLE) {
                state.copy(binding = BindingStatus.UNAVAILABLE, cameraError = event.error)
            } else {
                state
            }
        CameraEvent.CameraRecovered ->
            if (state.binding == BindingStatus.UNAVAILABLE) {
                state.copy(binding = BindingStatus.BOUND, cameraError = null)
            } else {
                state
            }
        is CameraEvent.CaptureProgress ->
            if (state.nightCaptureRunning) state.copy(captureProgress = event.percent.coerceIn(0, 100)) else state
        is CameraEvent.Finished -> {
            // No photo is accepted while recording, so a result outside a recording that is no clip is a photo.
            val photo = !state.isRecording && !isClip(event.result)
            val pending = if (photo) (state.photosInProgress - 1).coerceAtLeast(0) else state.photosInProgress
            val next = state.copy(
                isRecording = false,
                isStopping = false,
                photosInProgress = pending,
                lastResult = event.result,
                resultSeq = state.resultSeq + 1,
            ).let { if (pending == 0) it.withoutPendingPhotos() else it }
            when {
                state.isRecording -> triggered(next, ShutterTrigger.RECORDING_STOP)
                // The night shot's sound and flash say "done".
                photo && state.nightCaptureRunning && event.result is CameraResult.Saved ->
                    triggered(next, ShutterTrigger.PHOTO)
                else -> next
            }
        }
    }

    private fun CameraUiState.withoutPendingPhotos() =
        copy(photosInProgress = 0, nightCaptureRunning = false, captureProgress = null)

    private fun isClip(result: CameraResult) = result is CameraResult.Saved && result.mode != CaptureMode.PHOTO

    private fun triggered(state: CameraUiState, trigger: ShutterTrigger) =
        state.copy(lastTrigger = trigger, triggerSeq = state.triggerSeq + 1)

    /** Only an attached preview has a binding to redo. */
    private fun rebinding(state: CameraUiState): CameraUiState =
        if (state.binding == BindingStatus.UNBOUND) {
            state
        } else {
            state.copy(binding = BindingStatus.BINDING, cameraError = null)
        }

    private fun accept(state: CameraUiState) = Reduction(state, accepted = true)

    private fun ignore(state: CameraUiState) = Reduction(state, accepted = false)

    private fun reject(state: CameraUiState, code: CameraErrorCode, message: String) =
        Reduction(
            state.copy(
                lastRejection = CameraError(code, message),
                rejectionSeq = state.rejectionSeq + 1,
            ),
            accepted = false,
        )
}
