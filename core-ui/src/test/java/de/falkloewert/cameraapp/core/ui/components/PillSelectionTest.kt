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
                assertEquals(x, pillCircleCenter(step / 2f, count, width, false), 0.001f)
                assertEquals(width - x, pillCircleCenter(step / 2f, count, width, true), 0.001f)
            }
        }
    }

    @Test
    fun overshootCannotClipTheCircle() {
        assertEquals(-1.5f, withinPill(-1.7f, 4), 0f)
        assertEquals(1.5f, withinPill(1.7f, 4), 0f)
        assertEquals(0f, withinPill(0.2f, 1), 0f)
        assertEquals(0f, pillCircleCenter(1f, 2, 0f, true), 0f)
        assertEquals(0f, pillCircleCenter(1f, 0, 192f, false), 0f)
    }
}
