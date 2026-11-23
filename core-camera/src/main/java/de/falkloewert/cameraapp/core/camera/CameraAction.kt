package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing

sealed interface CameraAction {
    /** Starts the camera for the current lens and mode; also the retry after a failed bind. */
    data class BindPreview(
        val surfaceProvider: Preview.SurfaceProvider,
        val lifecycleOwner: LifecycleOwner,
    ) : CameraAction

    /** Releases the camera; a running recording is stopped. */
    data object UnbindPreview : CameraAction

    data class SelectLens(val facing: LensFacing) : CameraAction
    data class SelectMode(val mode: CaptureMode) : CameraAction
    data class SetZoom(val ratio: Float) : CameraAction

    /**
     * Rotation for captures and recordings (`Surface.ROTATION_*`), applied without rebind. The host app
     * sets it from its orientation listener.
     */
    data class SetTargetRotation(val rotation: Int) : CameraAction
    data object CapturePhoto : CameraAction
    data object StartRecording : CameraAction
    data object StopRecording : CameraAction
}
