package de.falkloewert.cameraapp.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomRangeTest {

    private val range = ZoomRange(0.5f, 30f)

    @Test
    fun clampKeepsValuesInsideRange() {
        assertEquals(2f, range.clamp(2f), 0f)
    }

    @Test
    fun clampCutsBothEnds() {
        assertEquals(0.5f, range.clamp(0.1f), 0f)
        assertEquals(30f, range.clamp(100f), 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invertedRangeIsRejected() {
        ZoomRange(2f, 1f)
    }
}
