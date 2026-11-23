package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStopsTest {

    @Test
    fun backCameraRangeOffersAllStops() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f, 10f), ZoomStops.stops(ZoomRange(0.5f, 30f)))
    }

    @Test
    fun onlyStopsInsideTheReportedRangeAreOffered() {
        assertEquals(listOf(1f, 2f), ZoomStops.stops(ZoomRange(1f, 4f)))
        assertEquals(listOf(1f, 2f, 5f), ZoomStops.stops(ZoomRange(1f, 7f)))
    }

    @Test
    fun widestZoomBelowOneXBecomesAnExtraFirstStopWhenNoStandardOneFits() {
        // Pixel front camera: 0.896 rounds up to 0.9, never below what the camera can do.
        assertEquals(listOf(0.9f, 1f, 2f, 5f, 10f), ZoomStops.stops(ZoomRange(0.896f, 10f)))
        assertEquals(listOf(0.6f, 1f, 2f, 5f, 10f), ZoomStops.stops(ZoomRange(0.6f, 10f)))
        assertEquals(listOf(0.6f, 1f, 2f), ZoomStops.stops(ZoomRange(0.55f, 2.5f)))
        assertEquals(listOf(0.9f, 1f, 2f), ZoomStops.stops(ZoomRange(0.9f, 4f)))
    }

    @Test
    fun roundedWidestStopNeverLiesBelowTheRange() {
        for (min in listOf(0.55f, 0.6f, 0.73f, 0.896f, 0.9f)) {
            assertTrue(ZoomStops.stops(ZoomRange(min, 10f)).first() >= min - 0.01f)
        }
    }

    @Test
    fun noWideStopWhenTheCameraBarelyZoomsOut() {
        assertEquals(listOf(1f, 2f), ZoomStops.stops(ZoomRange(0.95f, 4f)))
        assertEquals(listOf(1f, 2f), ZoomStops.stops(ZoomRange(0.91f, 4f)))
        assertEquals(listOf(1f, 2f), ZoomStops.stops(ZoomRange(1f, 4f)))
    }

    @Test
    fun standardWideStopIsNotDoubled() {
        assertEquals(listOf(0.5f, 1f), ZoomStops.stops(ZoomRange(0.5f, 1.2f)))
        assertEquals(listOf(0.5f, 1f, 2f), ZoomStops.stops(ZoomRange(0.4f, 2f)))
    }

    @Test
    fun wideFrontCameraChipFollowsItsRange() {
        val chips = ZoomStops.chips(ZoomRange(0.896f, 10f), 1f)

        assertEquals(listOf(0.9f, 1f, 2f, 5f, 10f), chips.map { it.ratio })
        assertEquals(1f, chips.single { it.active }.ratio)
    }

    @Test
    fun rangeEdgeWithFloatNoiseStillOffersTheStop() {
        assertEquals(listOf(0.5f, 1f), ZoomStops.stops(ZoomRange(0.4999f, 1.2f)))
    }

    @Test
    fun fixedZoomHasNothingToChoose() {
        assertTrue(ZoomStops.chips(ZoomRange.FIXED, 1f).isEmpty())
    }

    @Test
    fun exactStopIsTheActiveChip() {
        val chips = ZoomStops.chips(ZoomRange(0.5f, 30f), 1f)

        assertEquals(listOf(0.5f, 1f, 2f, 5f, 10f), chips.map { it.ratio })
        assertEquals(listOf(false, true, false, false, false), chips.map { it.active })
    }

    @Test
    fun zoomWithinToleranceOfAStopCountsAsOnTheStop() {
        val chips = ZoomStops.chips(ZoomRange(0.5f, 30f), 2.04f)

        assertEquals(5, chips.size)
        assertEquals(2f, chips.single { it.active }.ratio)
    }

    @Test
    fun pinchValueBetweenStopsIsInsertedAsTheActiveChip() {
        val chips = ZoomStops.chips(ZoomRange(0.5f, 30f), 3.4f)

        assertEquals(listOf(0.5f, 1f, 2f, 3.4f, 5f, 10f), chips.map { it.ratio })
        assertEquals(3.4f, chips.single { it.active }.ratio)
    }

    @Test
    fun frontCameraChipsFollowItsOwnRange() {
        val chips = ZoomStops.chips(ZoomRange(1f, 4f), 1f)

        assertEquals(listOf(1f, 2f), chips.map { it.ratio })
    }
}
