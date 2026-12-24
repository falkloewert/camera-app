package de.falkloewert.cameraapp.core.camera

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraState
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.lifecycle.Observer
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/**
 * A bound camera with the exposure index, zoom and torch it has, so [CameraControls.sync] only sends changes. Zoom starts
 * unknown: a camera may keep the ratio of an earlier session. [onState] hears every change of its camera state
 * while [watch] is active.
 */
internal class LiveCamera(camera: Camera, onState: (LiveCamera, CameraState) -> Unit) {
    val control: CameraControl = camera.cameraControl
    val info: CameraInfo = camera.cameraInfo
    var exposure = 0
    var zoom = Float.NaN
    var torch = false
    private val source = info.cameraState
    private val observer = Observer<CameraState> { onState(this, it) }

    fun isOpen() = source.value?.type == CameraState.Type.OPEN
    fun watch() = source.observeForever(observer)
    fun unwatch() = source.removeObserver(observer)
}

/** Zoom, focus, exposure, torch, flash and warmth of the bound cameras; no rebind for any of them. */
internal class CameraControls(
    private val context: Context,
    private val stateFlow: StateFlow<CameraUiState>,
    private val capabilities: StateFlow<CameraCapabilities>,
    private val useCases: BoundUseCases,
    private val readings: SessionReadings,
    scope: CoroutineScope,
) {
    private val nightZoom = LatestCall(scope, Dispatchers.Default)

    /** The bound camera; in dual the back one, then the front one, whichever fills the frame. */
    var live = emptyList<LiveCamera>()

    /** The camera in the frame, which zoom, focus and exposure are for. */
    fun frameCamera(): LiveCamera? =
        if (live.size == 2 && stateFlow.value.lens == LensFacing.FRONT) live[1] else live.firstOrNull()

    /** Lets go of the bound cameras before they are unbound. */
    fun release() {
        nightZoom.drop()
        live.forEach { it.unwatch() }
        live = emptyList()
    }

    /**
     * Neutral until the Bound event hands the wish (#112) to [sync]; a camera that kept values drops them.
     */
    fun neutralize() {
        for (it in live) {
            if (it.info.exposureState.exposureCompensationIndex != 0) it.control.setExposureCompensationIndex(0)
            it.exposure = 0
            it.torch = false
        }
        readings.forgetWarmth()
    }

    fun focusAt(tap: CameraAction.FocusAt) {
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
    fun sync(camera: Camera?) {
        val bound = camera ?: return
        val state = stateFlow.value
        val caps = capabilities.value
        useCases.imageCapture?.let { capture ->
            val flash = if (CameraStateReducer.flashActive(state, caps, useCases.boundNight)) {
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
                // Every zoom of a night session asks the vendor for its limits first, about 100 ms on the Pixel 9 Pro, so
                // not on the main thread. One that still runs at the unbind ends before the next session opens, which
                // waits longer for the night session to close.
                if (useCases.boundNight) {
                    nightZoom.submit { runCatching { it.control.setZoomRatio(zoom) } }
                } else {
                    it.control.setZoomRatio(zoom)
                }
                it.zoom = zoom
            }
            val exposure = if (it === frame) state.effectiveExposure else 0
            if (exposure != it.exposure) {
                it.control.setExposureCompensationIndex(exposure)
                it.exposure = exposure
            }
        }
        readings.syncWarmth(bound, state.effectiveWarmth)
    }
}

internal fun zoomRangeOf(info: CameraInfo): ZoomRange =
    info.zoomState.value?.let { ZoomRange(it.minZoomRatio, it.maxZoomRatio) } ?: ZoomRange.FIXED

/** The session decides (extensions and high speed may offer less), so ask the bound camera. */
internal fun exposureRangeOf(info: CameraInfo): ExposureRange? {
    val exposure = info.exposureState.takeIf { it.isExposureCompensationSupported } ?: return null
    val range = exposure.exposureCompensationRange
    val step = exposure.exposureCompensationStep.toFloat()
    return if (range.lower < 0 && range.upper > 0 && step.isFinite() && step > 0f) {
        ExposureRange(range.lower, range.upper, step)
    } else {
        null
    }
}

private const val FOCUS_AUTO_CANCEL_SECONDS = 3L
