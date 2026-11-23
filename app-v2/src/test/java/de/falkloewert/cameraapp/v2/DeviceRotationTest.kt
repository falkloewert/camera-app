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
    fun displayDegreesUseTheSensorConvention() {
        assertEquals(0f, DeviceRotation.displayDegrees(Surface.ROTATION_0))
        assertEquals(270f, DeviceRotation.displayDegrees(Surface.ROTATION_90))
        assertEquals(180f, DeviceRotation.displayDegrees(Surface.ROTATION_180))
        assertEquals(90f, DeviceRotation.displayDegrees(Surface.ROTATION_270))
    }

    @Test
    fun glyphsOnlyApplyTheDifferenceToAWindowTheSystemRotated() {
        // Window rotated 90 (phone lying with its top to the left, sensor 270): upright already.
        assertEquals(0f, DeviceRotation.glyphRotation(270f, Surface.ROTATION_90))
        // Same window, phone held upright again: the window content is turned 90 clockwise, glyphs turn back.
        assertEquals(270f, DeviceRotation.glyphRotation(0f, Surface.ROTATION_90))
        assertEquals(0f, DeviceRotation.glyphRotation(90f, Surface.ROTATION_270))
        assertEquals(0f, DeviceRotation.glyphRotation(180f, Surface.ROTATION_180))
        // Portrait window keeps the plain counter-rotation.
        assertEquals(270f, DeviceRotation.glyphRotation(90f, Surface.ROTATION_0))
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
