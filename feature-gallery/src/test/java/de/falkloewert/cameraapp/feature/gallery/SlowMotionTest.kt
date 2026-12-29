package de.falkloewert.cameraapp.feature.gallery

import de.falkloewert.cameraapp.core.media.gallery.Capture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowMotionTest {
    private val source = Capture("uri", false, 1, 12000, "FK_SLO_20261228_141700.mp4")

    @Test fun onlyOriginalStandaloneSlowMotionWithKnownRateGetsHandles() {
        for (fps in listOf(null, 30f, Float.NaN, Float.POSITIVE_INFINITY)) assertNull(SlowMotion.from(source, fps))
        for (other in listOf(
            source.copy(name = "FK_VID_20261228_141700.mp4"), source.copy(name = "Slo-mo-123.mp4"),
            source.copy(photo = true), source.copy(filmchen = "project"), source.copy(expiresMs = 1), source.copy(durationMs = 0),
        )) assertNull(SlowMotion.from(other, 120f))
        val full = checkNotNull(SlowMotion.from(source, 120f))
        assertFalse(full.edited)
        assertEquals(1f, full.speedAt(0))
        assertNull(full.nextChangeUs(0))
    }

    @Test fun bothSpeedsSwitchExactlyAtHandlesIncludingSeeksBackwards() {
        for (fps in listOf(120f, 240f)) {
            val range = checkNotNull(SlowMotion.from(source, fps)).restore("1000,9000")
            assertTrue(range.edited)
            assertEquals(1000000L, range.nextChangeUs(0))
            assertEquals(9000000L, range.nextChangeUs(1000000))
            assertNull(range.nextChangeUs(9000000))
            assertEquals(fps / 30f, range.speedAt(9000000))
            assertEquals(1f, range.speedAt(8999999))
            assertEquals(1f, range.speedAt(1000000))
            assertEquals(fps / 30f, range.speedAt(999999))
            assertFalse(range.move(0, 9000).move(0, 12000).edited)
        }
    }

    @Test fun theCaptureRateReadsAsFramesOrAsSpeedUp() {
        val lapse = source.copy(name = "FK_TLP_20261228_141700.mp4")
        assertEquals("120 fps", source.captureRateText(120f))
        assertEquals("239 fps", source.captureRateText(239.4f))
        assertEquals("30×", lapse.captureRateText(1f))
        assertEquals("1800×", lapse.captureRateText(1f / 60))
        assertEquals("12.5×", lapse.captureRateText(2.4f))
        for (fps in listOf(null, 0f, -1f, 30f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(source.captureRateText(fps))
            assertNull(lapse.captureRateText(fps))
        }
        assertNull(source.copy(name = "FK_VID_20261228_141700.mp4").captureRateText(120f))
    }

    @Test fun theClockCountsWhatPlaysNotTheFile() {
        val full = SlowMotion(12000, 4f)
        assertEquals(12000L, full.playedMs(12000))
        val range = full.restore("1000,9000")
        assertEquals(listOf(0L, 250L, 4250L, 8250L, 9000L), listOf(0L, 1000L, 5000L, 9000L, 12000L).map(range::playedMs))
    }

    @Test fun handlesNeverCrossOrLoseTheLastFrameAndInvalidDataIsIgnored() {
        val full = SlowMotion(12000, 4f)
        for (bad in listOf(null, "bad", "20,10", "0,12001", "-1,1", "3,3")) assertEquals(full, full.restore(bad))
        assertEquals(11966L, full.move(12000, 12000).startMs)
        assertEquals(34L, full.move(0, 0).endMs)
        val short = SlowMotion(12, 4f)
        assertEquals(short, short.move(12, 12))
    }

    @Test fun everyRangeIsSharedUnderItsOwnName() {
        val range = SlowMotion(12000, 4f)
        assertEquals("FK_SLO_20261228_141700_1000-9000.mp4", sharedName(source.name, range.restore("1000,9000")))
        assertTrue(sharedName(source.name, range.restore("1000,9000")) != sharedName(source.name, range.restore("1000,9001")))
    }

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
}
