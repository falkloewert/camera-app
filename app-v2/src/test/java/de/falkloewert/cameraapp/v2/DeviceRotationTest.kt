package de.falkloewert.cameraapp.v2

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceRotationTest {

    @Test
    fun surfaceRotationFollowsTheCameraXMapping() {
        assertEquals(Surface.ROTATION_0, DeviceRotation.surfaceRotation(0f))
        assertEquals(Surface.ROTATION_270, DeviceRotation.surfaceRotation(90f))
        assertEquals(Surface.ROTATION_180, DeviceRotation.surfaceRotation(180f))
        assertEquals(Surface.ROTATION_90, DeviceRotation.surfaceRotation(270f))
    }

    @Test
    fun glyphsCounterRotateAgainstTheDevice() {
        assertEquals(0f, DeviceRotation.glyphRotation(0f))
        assertEquals(270f, DeviceRotation.glyphRotation(90f))
        assertEquals(180f, DeviceRotation.glyphRotation(180f))
        assertEquals(90f, DeviceRotation.glyphRotation(270f))
    }

    @Test
    fun snapKeepsTheCurrentQuarterTurnInsideTheHysteresisBand() {
        assertEquals(0f, DeviceRotation.snap(50, currentSnapped = 0f))
        assertEquals(90f, DeviceRotation.snap(70, currentSnapped = 0f))
        assertEquals(90f, DeviceRotation.snap(40, currentSnapped = 90f))
    }

    @Test
    fun flatDeviceKeepsTheLastAngle() {
        assertEquals(180f, DeviceRotation.snap(-1, currentSnapped = 180f))
    }
}
