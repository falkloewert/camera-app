package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.TimeLapseLengthMode
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedScalesTest {

    @Test
    fun timeLapseMarksSpanOneToOneThousandEightHundred() {
        assertEquals(listOf(1, 2, 5, 10, 30, 60, 120, 300, 600, 1200, 1800), TimeLapseScale.MARKS)
        assertEquals(1, TimeLapseScale.factorAtPosition(TimeLapseScale.position(1)))
        assertEquals(1800, TimeLapseScale.factorAtPosition(TimeLapseScale.position(1800)))
        for (mark in TimeLapseScale.MARKS) {
            assertEquals(mark, TimeLapseScale.factorAtPosition(TimeLapseScale.position(mark)))
        }
    }

    @Test
    fun timeLapseWheelIsLogarithmicWithEightyDpPerDoubling() {
        // 80 dp left (negative drag) doubles the speed; 80 dp right halves it.
        assertEquals(20, TimeLapseScale.afterDrag(10, -80f))
        assertEquals(5, TimeLapseScale.afterDrag(10, 80f))
        assertEquals(47, TimeLapseScale.afterDrag(47, 0f))
        // Pinch out increases, pinch in decreases.
        assertEquals(20, TimeLapseScale.afterPinch(10, 2f))
        assertEquals(5, TimeLapseScale.afterPinch(10, 0.5f))
        // Combined gesture log space: drag one doubling left and pinch 1.25x -> 25.
        assertEquals(25, TimeLapseScale.afterGesture(10, -80f, 1.25f))
    }

    @Test
    fun timeLapseFactorsStayIntegerWithinTheLimits() {
        assertEquals(1, TimeLapseScale.afterDrag(1, 500f))
        assertEquals(1800, TimeLapseScale.afterDrag(1800, -500f))
        assertEquals(1, TimeLapseScale.afterPinch(1, 0.01f))
        assertEquals(1800, TimeLapseScale.afterPinch(1800, 100f))
        assertEquals(1800, TimeLapseScale.afterGesture(1800, -500f, 5f))
        for (drag in listOf(-500f, -80f, -7f, 0f, 13f, 80f, 500f)) {
            val factor = TimeLapseScale.afterDrag(30, drag)
            assertTrue("$drag -> $factor", factor in 1..1800)
        }
    }

    @Test
    fun marksOnTheWheelSitByLogDistance() {
        assertEquals(0f, TimeLapseScale.markOffsetDp(10, 10), 0.001f)
        assertEquals(80f, TimeLapseScale.markOffsetDp(20, 10), 0.001f)
        assertEquals(-80f, TimeLapseScale.markOffsetDp(5, 10), 0.001f)
        assertEquals(126.8f, TimeLapseScale.markOffsetDp(30, 10), 0.1f)
    }

    @Test
    fun slowMotionWheelSnapsToTheOfferedRates() {
        assertEquals(8, SlowMotionScale.snap(7, listOf(4, 8)))
        assertEquals(4, SlowMotionScale.snap(5, listOf(4, 8)))
        assertEquals(4, SlowMotionScale.snap(3, listOf(4, 8)))
        assertEquals(8, SlowMotionScale.snap(20, listOf(4, 8)))
        assertNull(SlowMotionScale.snap(8, emptyList()))
    }

    @Test
    fun filmAndRecordingLengthRangesFollowTheSuggestedPresets() {
        assertEquals(1_000L..120_000L, LengthScale.rangeMs(TimeLapseLengthMode.FILM))
        assertEquals(60_000L..86_400_000L, LengthScale.rangeMs(TimeLapseLengthMode.RECORDING))
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 30_000L, 60_000L), LengthScale.marksMs(TimeLapseLengthMode.FILM))
        assertEquals(
            listOf(300_000L, 600_000L, 1_800_000L, 3_600_000L, 7_200_000L, 28_800_000L),
            LengthScale.marksMs(TimeLapseLengthMode.RECORDING),
        )
        assertEquals(0L, LengthScale.afterDrag(10_000L, -80f, TimeLapseLengthMode.UNLIMITED))
    }

    @Test
    fun lengthWheelIsLogarithmicRoundedToSecondsAndClamped() {
        // 80 dp left doubles the duration in either mode.
        assertEquals(20_000L, LengthScale.afterDrag(10_000L, -80f, TimeLapseLengthMode.FILM))
        assertEquals(5_000L, LengthScale.afterDrag(10_000L, 80f, TimeLapseLengthMode.FILM))
        assertEquals(600_000L, LengthScale.afterDrag(300_000L, -80f, TimeLapseLengthMode.RECORDING))
        assertEquals(1_000L, LengthScale.afterDrag(1_000L, 500f, TimeLapseLengthMode.FILM))
        assertEquals(120_000L, LengthScale.afterDrag(120_000L, -500f, TimeLapseLengthMode.FILM))
        assertEquals(60_000L, LengthScale.afterDrag(60_000L, 500f, TimeLapseLengthMode.RECORDING))
        assertEquals(86_400_000L, LengthScale.afterDrag(86_400_000L, -500f, TimeLapseLengthMode.RECORDING))
        // Whole seconds only.
        val dragged = LengthScale.afterDrag(10_000L, -10f, TimeLapseLengthMode.FILM)
        assertEquals(0L, dragged % 1_000L)
        // Pinch matches the log scale, too.
        assertEquals(20_000L, LengthScale.afterPinch(10_000L, 2f, TimeLapseLengthMode.FILM))
        assertEquals(5_000L, LengthScale.afterPinch(10_000L, 0.5f, TimeLapseLengthMode.FILM))
        // Combined gesture: one doubling left and 1.25x pinch -> 25 s.
        assertEquals(25_000L, LengthScale.afterGesture(10_000L, -80f, 1.25f, TimeLapseLengthMode.FILM))
    }

    @Test
    fun lengthMarksSitByLogDistance() {
        assertEquals(0f, LengthScale.markOffsetDp(10_000L, 10_000L, TimeLapseLengthMode.FILM), 0.001f)
        assertEquals(80f, LengthScale.markOffsetDp(20_000L, 10_000L, TimeLapseLengthMode.FILM), 0.001f)
        assertEquals(80f, LengthScale.markOffsetDp(600_000L, 300_000L, TimeLapseLengthMode.RECORDING), 0.001f)
        assertTrue(abs(LengthScale.position(10_000L, TimeLapseLengthMode.FILM) - SpeedScales.log2(10_000.0)) < 1e-6)
    }
}
