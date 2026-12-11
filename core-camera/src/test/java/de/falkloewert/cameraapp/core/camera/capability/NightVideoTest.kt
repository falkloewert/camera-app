package de.falkloewert.cameraapp.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NightVideoTest {

    @Test
    fun takesTheFixedNightRateOnly() {
        // AE target ranges of the Pixel 9 Pro back camera (dumpsys media.camera, 2026-12-11).
        val pixel = listOf(FpsRange(15, 15), FpsRange(24, 24), FpsRange(15, 30), FpsRange(24, 30), FpsRange(30, 30), FpsRange(60, 60))
        assertEquals(FpsRange(NightVideo.FPS, NightVideo.FPS), NightVideo.fps(pixel))
        // A variable range would let the auto exposure pick 30 fps again.
        assertNull(NightVideo.fps(listOf(FpsRange(15, 30), FpsRange(30, 30))))
        assertNull(NightVideo.fps(emptyList()))
    }
}
