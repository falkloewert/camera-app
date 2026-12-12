package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.NightTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldStillTest {

    @Test
    fun holdingStillLastsUntilTheCameraReportsProcessing() {
        assertTrue(holdingStill(holdStill = true, captureProgress = null))
        assertFalse(holdingStill(holdStill = true, captureProgress = 0f))
        assertFalse(holdingStill(holdStill = false, captureProgress = null))
    }

    @Test
    fun theSecondsCountTheExposureDownToOne() {
        val times = NightTimes(captureMs = 3_000, processingMs = 2_000)
        assertEquals(3, holdStillSecondsLeft(times, 0))
        assertEquals(3, holdStillSecondsLeft(times, 1))
        assertEquals(2, holdStillSecondsLeft(times, 1_000))
        assertEquals(1, holdStillSecondsLeft(times, 2_999))
        // Over time or without an estimate: no number, the circle stays.
        assertNull(holdStillSecondsLeft(times, 3_000))
        assertNull(holdStillSecondsLeft(null, 0))
    }

    @Test
    fun theDotGoesWhereTheCameraPoints() {
        // Tilting the top away (camera up) turns negative around x, turning right negative around y.
        val up = holdStillDot(pitch = -0.0175f, yaw = 0f)
        assertEquals(-1f, up.y, 0.01f)
        assertEquals(0f, up.x, 0.01f)
        val right = holdStillDot(pitch = 0f, yaw = -0.0175f)
        assertEquals(1f, right.x, 0.01f)
        // Half a degree stays well inside the circle.
        assertTrue(holdStillDot(0.0087f, 0f).getDistance() < 0.6f)
    }
}
