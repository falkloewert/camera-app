package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.falkloewert.cameraapp.core.media.gallery.Capture
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionTest {
    private val today = LocalDate.of(2026, 12, 25)
    private val yesterday = LocalDate.of(2026, 12, 24)
    private fun captures(vararg uris: String) = uris.map { Capture(it, photo = true, takenMs = 0, durationMs = 0, name = "") }
    private val order = GridOrder(linkedMapOf(today to captures("a", "b", "c"), yesterday to captures("d", "e")))

    @Test
    fun drawingTakesAllBetweenInBothDirections() {
        assertEquals(setOf("b"), order.between("b", "b"))
        assertEquals(setOf("b", "c", "d"), order.between("b", "d"))
        assertEquals(setOf("b", "c", "d"), order.between("d", "b"))
        // At a heading only what was passed.
        assertEquals(setOf("b", "c"), order.between("b", "$yesterday"))
        assertEquals(setOf("d", "e"), order.between("e", "$yesterday"))
    }

    @Test
    fun aHeadingHeldIsItsWholeDay() {
        assertEquals(setOf("a", "b", "c"), order.between("$today", "$today"))
        assertEquals(setOf("a", "b", "c"), order.between("$today", "b"))
        assertEquals(setOf("a", "b", "c", "d"), order.between("$today", "d"))
        assertEquals(setOf("c", "d", "e"), order.between("$yesterday", "c"))
    }

    @Test
    fun oneGoneMeanwhileSelectsNothingNew() {
        assertNull(order.between("gone", "a"))
        assertNull(order.between("a", "gone"))
    }

    @Test
    fun scrollingToTheFirstOfADayShowsItsHeading() {
        assertEquals(0, order.rowOf("a"))
        assertEquals(2, order.rowOf("b"))
        assertEquals(4, order.rowOf("d"))
        assertEquals(-1, order.rowOf("gone"))
    }

    @Test
    fun aFingerInAGapTakesTheOneBefore() {
        val cells = listOf(
            Cell("day", Rect(0f, 0f, 302f, 50f)),
            Cell("a", Rect(0f, 52f, 100f, 152f)),
            Cell("b", Rect(102f, 52f, 202f, 152f)),
            Cell("c", Rect(0f, 154f, 100f, 254f)),
        )
        assertEquals("b", cells.nearest(Offset(150f, 100f)))
        assertEquals("a", cells.nearest(Offset(101f, 100f)))
        assertEquals("b", cells.nearest(Offset(290f, 100f)))
        assertEquals("c", cells.nearest(Offset(290f, 200f)))
        // Dragged out above and below.
        assertEquals("day", cells.nearest(Offset(50f, -30f)))
        assertEquals("c", cells.nearest(Offset(5f, 900f)))
        assertNull(emptyList<Cell>().nearest(Offset.Zero))
    }

    @Test
    fun scrollsFasterTowardsTheEdge() {
        assertEquals(0f, edgeSpeed(500f, 1000f, 100f))
        assertEquals(-0.5f, edgeSpeed(50f, 1000f, 100f))
        assertEquals(-1f, edgeSpeed(-80f, 1000f, 100f))
        assertEquals(0.5f, edgeSpeed(950f, 1000f, 100f))
        assertEquals(1f, edgeSpeed(1300f, 1000f, 100f))
    }
}
