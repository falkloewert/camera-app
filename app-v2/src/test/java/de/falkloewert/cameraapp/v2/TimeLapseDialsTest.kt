package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.TimeLapse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed, recording time and video length of a time lapse: one sum, one of the times is set (#217, #219). */
class TimeLapseDialsTest {
    private val minute = 60_000L

    private fun tiles(factor: Int, limit: TimeLapseLimit?) = LapseSetting(factor, limit).let { s -> LapseDial.entries.map { s.tileText(it) } }

    @Test fun theTilesReadAsOneSum() {
        assertEquals(listOf("30×", "∞", "∞"), tiles(30, null))
        assertEquals(listOf("30×", "5m", "= 10s"), tiles(30, TimeLapseLimit.Recording(5 * minute)))
        assertEquals(listOf("30×", "= 5m", "10s"), tiles(30, TimeLapseLimit.Clip(10_000)))
        // Another speed keeps the time that was set.
        assertEquals(listOf("120×", "5m", "= 2.5s"), tiles(120, TimeLapseLimit.Recording(5 * minute)))
        assertEquals(listOf("600×", "= 1h40", "10s"), tiles(600, TimeLapseLimit.Clip(10_000)))
        assertEquals(listOf("1800×", "1m", "= <1s"), tiles(1800, TimeLapseLimit.Recording(minute)))
    }

    @Test fun aCalculatedTimeHasNoCircleButTheWheelStartsNearIt() {
        val set = LapseSetting(30, TimeLapseLimit.Recording(5 * minute))
        assertEquals(1, set.stop(LapseDial.RECORDING))
        assertEquals(-1, set.stop(LapseDial.CLIP))
        assertEquals(10_000L, LapseDial.CLIP.steps[set.step(LapseDial.CLIP)])
        assertEquals(LapseDial.CLIP.stops, set.shown(LapseDial.CLIP))
        // Far outside the scale: the last step. No limit: the infinity in front, in both.
        assertEquals(LapseDial.CLIP.steps.lastIndex, LapseSetting(5, TimeLapseLimit.Recording(240 * minute)).step(LapseDial.CLIP))
        for (dial in listOf(LapseDial.RECORDING, LapseDial.CLIP)) {
            assertEquals(0, LapseSetting(5, null).stop(dial))
            assertEquals(0, LapseSetting(5, null).step(dial))
        }
    }

    @Test fun aStepOutsideThePillStandsInTheNearestPlace() {
        val fast = LapseSetting(600, null)
        assertEquals(listOf(5L, 10L, 30L, 120L, 600L), fast.shown(LapseDial.SPEED))
        assertEquals(4, fast.stop(LapseDial.SPEED))
        val long = LapseSetting(5, TimeLapseLimit.Recording(120 * minute))
        assertEquals(listOf(null, 5 * minute, 10 * minute, 30 * minute, 120 * minute, 480 * minute), long.shown(LapseDial.RECORDING))
    }

    @Test fun everyStopIsAStepAndTheSpeedsAreTheCameras() {
        for (dial in LapseDial.entries) {
            assertTrue("$dial", dial.steps.containsAll(dial.stops))
            assertEquals("$dial: the far end is in the pill", dial.steps.last(), dial.stops.last())
        }
        assertEquals(TimeLapse.FACTORS.map(Int::toLong), LapseDial.SPEED.steps)
    }

    @Test fun durationsReadShortAndLong() {
        val expected = mapOf(
            400L to ("<1s" to "under 1 s"),
            2_500L to ("2.5s" to "2.5 s"),
            10_000L to ("10s" to "10 s"),
            59_700L to ("1m" to "1 min"),
            100_000L to ("1m40" to "1 min 40 s"),
            65_000L to ("1m05" to "1 min 5 s"),
            48 * minute to ("48m" to "48 min"),
            90 * minute to ("1h30" to "1 h 30 min"),
            480 * minute to ("8h" to "8 h"),
        )
        expected.forEach { (ms, text) -> assertEquals(text, shortDuration(ms) to longDuration(ms)) }
        assertEquals("∞", shortDuration(null))
    }

    @Test fun theExampleRateNeverGivesLessThanASecond() {
        for (factor in TimeLapse.FACTORS) assertFalse("$factor", TimeLapse.clipDurationMs(rateExampleMs(factor), factor) < 1_000)
    }
}
