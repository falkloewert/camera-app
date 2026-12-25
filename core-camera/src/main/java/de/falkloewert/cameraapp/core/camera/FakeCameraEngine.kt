package de.falkloewert.cameraapp.core.camera

import androidx.camera.video.VideoRecordEvent.Finalize
import de.falkloewert.cameraapp.core.camera.capability.PhotoSize
import de.falkloewert.cameraapp.core.camera.capability.PhotoSizes
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.FpsRange
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedProfile
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Deterministic [CameraEngine] without hardware for JVM tests of `:feature-*` and `:core-ui`.
 * Runs the same [CameraStateReducer] as the real engine; every accepted action completes synchronously.
 * Lives in main (not testFixtures) so Compose previews can use it too.
 * ponytail: move to testFixtures once it grows beyond this scripted behaviour.
 */
class FakeCameraEngine(
    caps: CameraCapabilities = DEFAULT_CAPABILITIES,
    initialState: CameraUiState = CameraUiState(),
) : CameraEngine {

    private val _capabilities = MutableStateFlow(caps)
    private val _state = MutableStateFlow(initialState)
    private val _actions = mutableListOf<CameraAction>()
    private var photoCount = 0
    private var videoCount = 0
    private var recordingFolder: String? = null

    override val capabilities: StateFlow<CameraCapabilities> = _capabilities
    override val state: StateFlow<CameraUiState> = _state

    /** Every dispatched action in order, accepted or not. */
    val actions: List<CameraAction> get() = _actions

    /** Makes the next bind, photo or recording stop fail with this error (consumed once). */
    var nextFailure: CameraError? = null

    /** A photo stays on its way until [finishPhoto], like a real one for a moment. */
    var holdPhotos = false

    override fun dispatch(action: CameraAction) {
        _actions += action
        val wasRecording = _state.value.isRecording
        val astroBefore = _state.value.astroCapture
        val reduction = CameraStateReducer.reduce(_state.value, action, _capabilities.value)
        _state.value = reduction.state
        if (!reduction.accepted) return

        // Like the real engine, which stops the recording before it unbinds: the clip ends cleanly.
        if (wasRecording && (action is CameraAction.UnbindPreview || action is CameraAction.BindPreview)) {
            finish(_state.value.mode, "content://fake/video/${++videoCount}", scripted = false)
        }

        // Like the real engine: a recording goes into the folder set when it started.
        if (action == CameraAction.StartRecording) recordingFolder = _state.value.captureFolder
        if (_state.value.binding == BindingStatus.BINDING) return completeBind()
        when (action) {
            is CameraAction.SelectLens -> if (_state.value.dual && _state.value.binding == BindingStatus.BOUND) {
                _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.DualSwapped(scannedZoom(), EXPOSURE_RANGE))
            }
            CameraAction.CapturePhoto -> if (!holdPhotos) finishPhoto()
            CameraAction.StopRecording ->
                finish(_state.value.mode, "content://fake/video/${++videoCount}")
            CameraAction.StopAstro ->
                if (astroBefore?.framesDone == 0) {
                    // X before the first frame: aborted without a result (the reducer already cleared it).
                } else {
                    finishAstro(shakeWarning = false)
                }
            else -> Unit
        }
    }

    private fun scannedZoom() = _capabilities.value.forFacing(_state.value.lens)?.zoomRange ?: ZoomRange.FIXED

    /** Finishes the pending bind synchronously, like a real bind that succeeded (or failed with [nextFailure]). */
    private fun completeBind() {
        val failure = takeFailure()
        if (failure != null) {
            _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.BindFailed(failure))
            // Like the real engine: a recording carried into a failed lens switch ends, the clip is saved.
            if (_state.value.isRecording) finish(_state.value.mode, "content://fake/video/${++videoCount}", scripted = false)
        } else {
            val caps = _capabilities.value
            val camera = caps.forFacing(_state.value.lens)
            val bound = CameraEvent.Bound(
                zoomRange = CameraStateReducer.zoomLimits(scannedZoom(), _state.value.mode, _state.value.lens),
                exposureRange = EXPOSURE_RANGE,
                warmthAvailable = !_state.value.dual && CameraStateReducer.warmthSupported(
                    _state.value.mode,
                    CameraStateReducer.nightActive(_state.value, caps),
                    camera,
                ),
                photoAspect = _state.value.settings.photoAspect.takeIf { _state.value.mode == CaptureMode.PHOTO },
                night = CameraStateReducer.nightActive(_state.value, caps),
                videoPhoto = _state.value.mode == CaptureMode.VIDEO && !_state.value.dual && camera?.supportsVideoSnapshot == true,
            )
            _state.value = CameraStateReducer.reduce(_state.value, bound)
        }
    }

    fun finishPhoto() = finish(CaptureMode.PHOTO, "content://fake/photo/${++photoCount}")

    /** [scripted] false keeps [nextFailure] for the action that follows (a rebind). */
    private fun finish(mode: CaptureMode, uri: String, scripted: Boolean = true) {
        val failure = if (scripted) takeFailure() else null
        val folder = if (mode == CaptureMode.PHOTO) _state.value.captureFolder else recordingFolder
        val result = if (failure != null) CameraResult.Failed(failure) else CameraResult.Saved(uri, mode, subfolder = folder)
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Finished(result))
    }

    /** Lifecycle stop without an explicit stop (home button, screen off): the clip survives as interrupted. */
    fun simulateLifecycleStop() {
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Stopped)
        if (!_state.value.isRecording) return
        val saved = CameraResult.Saved(
            "content://fake/video/${++videoCount}",
            _state.value.mode,
            CameraError(CameraErrorCode.RECORDING_INTERRUPTED, "error ${Finalize.ERROR_SOURCE_INACTIVE}"),
            recordingFolder,
        )
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Finished(saved))
    }

    /** Simulates an astro capture frame/progress update (#224). */
    fun simulateAstroProgress(elapsedMs: Long, totalMs: Long, framesDone: Int, preview: android.graphics.Bitmap? = null) {
        if (_state.value.astroCapture == null) return
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.AstroProgress(elapsedMs, totalMs, framesDone, preview))
    }

    /** Simulates the end of the astro capture that is running: saved, with the shake flag if given. */
    fun simulateAstroFinish(shakeWarning: Boolean = false) = finishAstro(shakeWarning)

    /** Simulates an astro capture that fails while starting or stacking. */
    fun simulateAstroFailure(error: CameraError = CameraError(CameraErrorCode.CAPTURE_FAILED, "astro failed")) {
        if (_state.value.astroCapture == null) return
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Finished(CameraResult.Failed(error)))
    }

    private fun finishAstro(shakeWarning: Boolean) {
        if (_state.value.astroCapture == null) return
        val folder = _state.value.captureFolder
        val result = CameraResult.Saved("content://fake/photo/${++photoCount}", CaptureMode.PHOTO, subfolder = folder, shakeWarning = shakeWarning)
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Finished(result))
    }

    /** The bound camera reports an error, e.g. [CameraErrorCode.CAMERA_IN_USE]. */
    fun simulateCameraUnavailable(code: CameraErrorCode) {
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.CameraUnavailable(CameraError(code)))
    }

    fun simulateCameraRecovered() {
        _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.CameraRecovered)
    }

    private fun takeFailure(): CameraError? = nextFailure.also { nextFailure = null }

    companion object {
        /** Every bind offers -2 to +2 EV in 1/6 steps. Test data only. */
        val EXPOSURE_RANGE = ExposureRange(-12, 12, 1f / 6)

        /**
         * Back 0.5x to 30x with 120 and 240 fps slow motion, manual white balance, a flash unit and video up to
         * UHD, front 1x to 4x without any of these and video up to FHD; both with time lapse and a photo while
         * recording. Values are test data only.
         */
        val DEFAULT_CAPABILITIES = CameraCapabilities(
            cameras = listOf(
                CameraCapability(
                    cameraId = "0",
                    facing = LensFacing.BACK,
                    zoomRange = ZoomRange(0.5f, 30f),
                    supportsNight = true,
                    supportsAstro = true,
                    photoSizes = mapOf(
                        PhotoAspect.RATIO_4_3 to PhotoSizes(PhotoSize(4080, 3072), saving = PhotoSize(3264, 2448)),
                        PhotoAspect.RATIO_16_9 to PhotoSizes(PhotoSize(4032, 2268)),
                    ),
                    supportsManualWhiteBalance = true,
                    supportsTimeLapse = true,
                    hasFlashUnit = true,
                    videoQualities = listOf(VideoQuality.HD, VideoQuality.FHD, VideoQuality.UHD),
                    supportsVideoSnapshot = true,
                    highSpeed = listOf(
                        HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(120, 120), FpsRange(120, 240), FpsRange(240, 240))),
                    ),
                ),
                CameraCapability(
                    cameraId = "1",
                    facing = LensFacing.FRONT,
                    zoomRange = ZoomRange(1f, 4f),
                    supportsTimeLapse = true,
                    videoQualities = listOf(VideoQuality.HD, VideoQuality.FHD),
                    supportsVideoSnapshot = true,
                ),
            ),
            isScanned = true,
        )
    }
}
