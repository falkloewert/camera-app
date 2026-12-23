package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class PillSelectionTest {
    @Test
    fun circlePassesBetweenTheFixedCellsInEitherDirection() {
        for (count in 2..4) {
            val width = count * 48f
            for (step in 0..(2 * (count - 1))) {
                val x = 24f + step * 24f
                assertEquals(x, pillCircleCenter(step / 2f, count, width, 22f, false), 0.001f)
                assertEquals(width - x, pillCircleCenter(step / 2f, count, width, 22f, true), 0.001f)
            }
        }
    }

    @Test
    fun overshootCannotClipTheCircle() {
        assertEquals(22f, pillCircleCenter(-0.2f, 4, 192f, 22f, false), 0f)
        assertEquals(170f, pillCircleCenter(3.2f, 4, 192f, 22f, false), 0f)
        assertEquals(0f, pillCircleCenter(1f, 2, 0f, 22f, true), 0f)
        assertEquals(0f, pillCircleCenter(1f, 0, 192f, 22f, false), 0f)
    }
}
