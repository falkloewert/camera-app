package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.CameraState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraHealthTest {

    @Test
    fun knownStateErrorsMapToOwnCodes() {
        val expected = mapOf(
            CameraState.ERROR_CAMERA_IN_USE to CameraErrorCode.CAMERA_IN_USE,
            CameraState.ERROR_MAX_CAMERAS_IN_USE to CameraErrorCode.MAX_CAMERAS_IN_USE,
            CameraState.ERROR_CAMERA_DISABLED to CameraErrorCode.CAMERA_DISABLED,
            CameraState.ERROR_CAMERA_FATAL_ERROR to CameraErrorCode.CAMERA_FATAL_ERROR,
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED to CameraErrorCode.DO_NOT_DISTURB,
        )
        for ((stateError, code) in expected) {
            assertEquals(code, CameraHealth.errorFor(stateError).code)
        }
    }

    @Test
    fun otherStateErrorsMapToGenericCode() {
        assertEquals(CameraErrorCode.CAMERA_ERROR, CameraHealth.errorFor(CameraState.ERROR_OTHER_RECOVERABLE_ERROR).code)
        assertEquals(CameraErrorCode.CAMERA_ERROR, CameraHealth.errorFor(CameraState.ERROR_STREAM_CONFIG).code)
        assertEquals(CameraErrorCode.CAMERA_ERROR, CameraHealth.errorFor(999).code)
    }

    @Test
    fun errorWinsOverOpenState() {
        val event = CameraHealth.evaluate(isOpen = true, errorCode = CameraState.ERROR_CAMERA_IN_USE)
        assertEquals(CameraErrorCode.CAMERA_IN_USE, (event as CameraEvent.CameraUnavailable).error.code)
    }

    @Test
    fun openWithoutErrorIsRecovered() {
        assertEquals(CameraEvent.CameraRecovered, CameraHealth.evaluate(isOpen = true, errorCode = null))
    }

    @Test
    fun openingOrClosedWithoutErrorIsNoNews() {
        assertNull(CameraHealth.evaluate(isOpen = false, errorCode = null))
    }
}
