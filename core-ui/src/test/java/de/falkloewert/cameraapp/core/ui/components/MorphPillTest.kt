package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class MorphPillTest {
    private val zoom = IntSize(192, 48)
    private val ruler = IntSize(288, 48)

    @Test fun aloneThePillIsAsBigAsItsContent() {
        assertEquals(zoom, morphSize(listOf(zoom to 1f), from = null))
    }

    @Test fun halfwayItIsBetweenBothAndEndsWithoutAJump() {
        assertEquals(zoom, morphSize(listOf(zoom to 1f, ruler to 0f), from = null))
        assertEquals(IntSize(240, 48), morphSize(listOf(zoom to 0.5f, ruler to 0.5f), from = null))
        assertEquals(ruler, morphSize(listOf(zoom to 0f, ruler to 1f), from = null))
        assertEquals(ruler, morphSize(listOf(ruler to 1f), from = null))
    }

    @Test fun aThirdContentStartsFromTheWidthOnScreen() {
        val dock = IntSize(48, 48)
        assertEquals(IntSize(240, 48), morphSize(listOf(zoom to 0.5f, ruler to 0.5f, dock to 0f), from = null))
    }

    @Test fun theCircleKeepsItsPlaceWhenTheContentHasMoreCells() {
        assertEquals(-1f, cellFromMiddle(0f, 3), 0f)
        assertEquals(0.5f, cellAtMiddle(cellFromMiddle(0f, 3), 4), 0f)
        assertEquals(2f, cellAtMiddle(cellFromMiddle(2f, 4), 4), 0f)
    }

    @Test fun bothCirclesOfAChangeLieOnTopOfEachOther() {
        // Last of four cells while a three-cell content leaves: outside its cells, yet the same place in the pill.
        val at = withinPill(cellFromMiddle(3f, 4), widest = 4)
        val wide = pillCircleCenter(cellAtMiddle(at, 4), 4, 192f, rtl = false) - 96f
        val narrow = pillCircleCenter(cellAtMiddle(at, 3), 3, 144f, rtl = false) - 72f
        assertEquals(wide, narrow, 0f)
    }

    @Test fun onANewScreenItGrowsOutOfTheOldOnesSize() {
        assertEquals(zoom, morphSize(listOf(IntSize(96, 48) to 0f), from = zoom))
        assertEquals(IntSize(144, 48), morphSize(listOf(IntSize(96, 48) to 0.5f), from = zoom))
        assertEquals(IntSize(96, 48), morphSize(listOf(IntSize(96, 48) to 1f), from = zoom))
    }
}
