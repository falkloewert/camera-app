package de.falkloewert.cameraapp.core.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executor

/**
 * What the bound session reports (physical camera, focus, readings, auto white balance) and the warmth shift
 * built on it. [wantsWarmth] and [onFirstWhiteBalance] let a warmth wish that waited for the first settled
 * white balance reach the camera.
 */
internal class SessionReadings(
    private val mainExecutor: Executor,
    private val wantsWarmth: () -> Boolean,
    private val onFirstWhiteBalance: () -> Unit,
) {
    /** Warmth the bound camera has, see [syncWarmth]; dual offers none. */
    private var appliedWarmth = 0f

    /** Gains and color transform of the auto white balance, the base of a warmth shift. */
    private class AutoWhiteBalance(val gains: RggbChannelVector, val transform: ColorSpaceTransform)

    /** Written on the camera thread by [watcher], read on the main thread. */
    @Volatile
    private var autoWhiteBalance: AutoWhiteBalance? = null

    /** Counts unbinds, so late results of a released session cannot set [autoWhiteBalance]. */
    @Volatile
    private var session = 0

    private val _activePhysicalCamera = MutableStateFlow<String?>(null)

    /** See [CameraXEngine.activePhysicalCamera]. */
    val activePhysicalCamera: StateFlow<String?> = _activePhysicalCamera

    private val readings = MutableStateFlow<PreviewReading?>(null)
    val previewReading: StateFlow<PreviewReading?> = readings

    private val _focus = MutableStateFlow<CameraXEngine.FocusReading?>(null)

    /** See [CameraXEngine.focus]. */
    val focus: StateFlow<CameraXEngine.FocusReading?> = _focus

    /** The capture callback for a preview of the session bound next. */
    fun watcher(whiteBalance: Boolean): CameraCaptureSession.CaptureCallback = sessionWatcher(session, whiteBalance)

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
            if (owner != this@SessionReadings.session) return
            // PROBE #380, remove before merge: what the overview's lens really delivers.
            if (result.frameNumber % 60 == 0L && android.os.Build.VERSION.SDK_INT >= 31) {
                val physical = result.physicalCameraTotalResults.entries.joinToString { (id, r) ->
                    "$id zoom=${r.get(CaptureResult.CONTROL_ZOOM_RATIO)} crop=${r.get(CaptureResult.SCALER_CROP_REGION)}"
                }
                android.util.Log.i("ZoomProbe", "logical zoom=${result.get(CaptureResult.CONTROL_ZOOM_RATIO)} active=" +
                    "${result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)} physical=[$physical]")
            }
            val physicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            if (physicalId != _activePhysicalCamera.value) _activePhysicalCamera.value = physicalId
            val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val diopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            if (afMode != lastAfMode || afState != lastAfState || diopters != lastDiopters || _focus.value == null) {
                lastAfMode = afMode
                lastAfState = afState
                lastDiopters = diopters
                _focus.value = CameraXEngine.FocusReading(afMode, afState, diopters)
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
                    if (owner == this@SessionReadings.session) readings.value = reading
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
                if (wantsWarmth()) {
                    mainExecutor.execute { if (owner == this@SessionReadings.session) onFirstWhiteBalance() }
                }
            }
        }
    }

    /** Also drops a warmth shift: the same camera may come back in the next session with its options. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun reset(camera: Camera?) {
        camera?.takeIf { appliedWarmth != 0f }?.let { Camera2CameraControl.from(it.cameraControl).clearCaptureRequestOptions() }
        appliedWarmth = 0f
        session++
        autoWhiteBalance = null
        _activePhysicalCamera.value = null
        _focus.value = null
        readings.value = null
    }

    /** The new session starts without a shift. */
    fun forgetWarmth() {
        appliedWarmth = 0f
    }

    /** Brings the bound camera to [warmth] where it differs from what it has. */
    fun syncWarmth(bound: Camera, warmth: Float) {
        if (warmth != appliedWarmth) {
            if (applyWarmth(bound, warmth)) appliedWarmth = warmth
        }
    }

    /**
     * A new tap means a new look at the scene: a held warmth shift gives the white balance back to the camera, so the
     * next settled auto frame (sessionWatcher) becomes the base again and [CameraControls.sync] puts the shift on it.
     * The picture is auto for a moment. ponytail: measured on the Pixel only, see docs/datenmodell.md.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun releaseWhiteBalance(camera: Camera?) {
        val bound = camera ?: return
        if (appliedWarmth == 0f) return
        Camera2CameraControl.from(bound.cameraControl).clearCaptureRequestOptions()
        appliedWarmth = 0f
        autoWhiteBalance = null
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
}

/** Steady-state auto white balance sampling interval in [SessionReadings.sessionWatcher] (4 Hz). */
private const val AWB_UPDATE_INTERVAL_MS = 250L
