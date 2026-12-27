package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStopsTest {

    @Test
    fun backCameraRangeOffersAllStops() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f), ZoomStops.stops(ZoomRange(0.5f, 30f)))
    }

    @Test
    fun onlyStopsInsideTheReportedRangeAreOffered() {
        assertEquals(listOf(1f, 2f), ZoomStops.stops(ZoomRange(1f, 4f)))
        assertEquals(listOf(1f, 2f, 5f), ZoomStops.stops(ZoomRange(1f, 7f)))
    }

    @Test
    fun widestZoomBelowOneXBecomesAnExtraFirstStopWhenNoStandardOneFits() {
        // Pixel front camera: 0.896 rounds up to 0.9, never below what the camera can do.
        assertEquals(listOf(0.9f, 1f, 2f, 5f), ZoomStops.stops(ZoomRange(0.896f, 10f)))
        assertEquals(listOf(0.6f, 1f, 2f, 5f), ZoomStops.stops(ZoomRange(0.6f, 10f)))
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

        assertEquals(listOf(0.9f, 1f, 2f, 5f), chips.map { it.ratio })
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

        assertEquals(listOf(0.5f, 1f, 2f, 5f), chips.map { it.ratio })
        assertEquals(listOf(false, true, false, false), chips.map { it.active })
    }

    @Test
    fun theExactValueStandsInTheNearestStopAndATapGoesToTheStop() {
        fun active(zoom: Float) = ZoomStops.chips(ZoomRange(0.5f, 30f), zoom).also { assertEquals(4, it.size) }.single { it.active }

        assertEquals(ZoomChip(2f, active = true, shown = 2.8f), active(2.8f))
        // Nearest in ratio, not in distance: 3.4 is closer to 5 than to 2.
        assertEquals(ZoomChip(5f, active = true, shown = 3.4f), active(3.4f))
        assertEquals(ZoomChip(5f, active = true, shown = 17f), active(17f))
        assertEquals(ZoomChip(0.5f, active = true, shown = 0.6f), active(0.6f))
    }

    @Test
    fun aPinchSnapsToOneXOnlyTowardsItAndOnlyWithAWiderCamera() {
        val back = ZoomRange(0.5f, 30f)
        assertEquals(1f, ZoomStops.pinchSnap(2f, 1.08f, back))
        assertEquals(1f, ZoomStops.pinchSnap(2f, 0.95f, back))
        assertEquals(1f, ZoomStops.pinchSnap(0.5f, 0.92f, back))
        assertNull(ZoomStops.pinchSnap(1f, 1.05f, back))
        assertNull(ZoomStops.pinchSnap(1.04f, 1.08f, back))
        assertNull(ZoomStops.pinchSnap(2f, 1.2f, back))
        assertNull(ZoomStops.pinchSnap(2f, 1.05f, ZoomRange(1f, 8f)))
    }

    @Test
    fun frontCameraChipsFollowItsOwnRange() {
        val chips = ZoomStops.chips(ZoomRange(1f, 4f), 1f)

        assertEquals(listOf(1f, 2f), chips.map { it.ratio })
    }
}

class ZoomFinderTest {
    @Test
    fun theFrameIsTheViewfindersShareOfTheOverview() {
        assertEquals(1f / 3f, zoomFinderFrame(overviewZoom = 5f, zoom = 15f), 1e-6f)
        assertEquals(1f / 6f, zoomFinderFrame(overviewZoom = 5f, zoom = 30f), 1e-6f)
        assertEquals(1f, zoomFinderFrame(overviewZoom = 5f, zoom = 2f), 0f)
    }
}
