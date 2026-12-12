package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.NightTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldStillTest {

    @Test
    fun theSecondsCountDownToTheSavedPhoto() {
        // 1 s exposing + 2 s processing + the ring's saving time.
        val times = NightTimes(captureMs = 1_000, processingMs = 2_000)
        val total = 3_000 + NIGHT_SAVE_MS
        assertEquals(total, nightTotalMs(times))
        assertEquals(5, holdStillSecondsLeft(times, 0))
        assertEquals(5, holdStillSecondsLeft(times, 1))
        assertEquals(4, holdStillSecondsLeft(times, 1_000))
        assertEquals(1, holdStillSecondsLeft(times, total - 1))
        // Over time or without an estimate: no number, the circle stays until saved.
        assertNull(holdStillSecondsLeft(times, total))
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
