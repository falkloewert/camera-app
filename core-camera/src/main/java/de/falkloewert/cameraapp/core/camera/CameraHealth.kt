package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.CameraState

/** Maps CameraX camera states (observed after a bind) to reducer events. */
object CameraHealth {

    /** Error means unavailable, open without error means recovered, anything else (opening, closed) no news. */
    fun evaluate(isOpen: Boolean, errorCode: Int?): CameraEvent? = when {
        errorCode != null -> CameraEvent.CameraUnavailable(errorFor(errorCode))
        isOpen -> CameraEvent.CameraRecovered
        else -> null
    }

    fun errorFor(stateErrorCode: Int): CameraError {
        val code = when (stateErrorCode) {
            CameraState.ERROR_CAMERA_IN_USE -> CameraErrorCode.CAMERA_IN_USE
            CameraState.ERROR_MAX_CAMERAS_IN_USE -> CameraErrorCode.MAX_CAMERAS_IN_USE
            CameraState.ERROR_CAMERA_DISABLED -> CameraErrorCode.CAMERA_DISABLED
            CameraState.ERROR_CAMERA_FATAL_ERROR -> CameraErrorCode.CAMERA_FATAL_ERROR
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> CameraErrorCode.DO_NOT_DISTURB
            else -> CameraErrorCode.CAMERA_ERROR
        }
        return CameraError(code, "camera state error $stateErrorCode")
    }
}
