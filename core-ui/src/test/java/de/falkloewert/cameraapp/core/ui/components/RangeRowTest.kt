package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeRowTest {
    @Test fun draggingAHandleNeverMovesADotOrLeavesAHole() {
        val grid = rangeDots(270f, 0f, 0f, 7f).map { it.x }
        assertEquals(0f, grid.first())
        assertEquals(270f, grid.last())
        for (left in 0..200) {
            val dots = rangeDots(270f, left.toFloat(), 210f, 7f)
            assertTrue(grid.containsAll(dots.map { it.x }))
            // Same dots right of the left handle, wherever it stands.
            assertEquals(rangeDots(270f, 0f, 210f, 7f).filter { it.x >= left }, dots.filter { it.x >= left })
            assertTrue(dots.zipWithNext().all { (a, b) -> b.x - a.x < 15f })
        }
    }

    @Test fun aRangeThatIsNotSlowerKeepsAllItsDots() {
        val dots = rangeDots(270f, 70f, 210f, 7f, slowInside = false)
        assertEquals(rangeDots(270f, 0f, 0f, 7f).size, dots.size)
        assertTrue(dots.all { it.inside == (it.x in 70f..210f) })
    }
}
