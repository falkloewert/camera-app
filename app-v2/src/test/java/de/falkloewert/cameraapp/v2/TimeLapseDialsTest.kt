package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.TimeLapse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed, recording time and video length of a time lapse: one sum, one of the times is set (#217, #219). */
class TimeLapseDialsTest {
    private val minute = 60_000L

    private fun tiles(factor: Double, limit: TimeLapseLimit?) = LapseSetting(factor, limit).let { s -> marked(s) }

    /** What a tile shows, „Auto“ over the value as a prefix. */
    private fun marked(set: LapseSetting) = LapseDial.entries.map { (if (set.calculated(it)) "= " else "") + set.tileText(it) }

    @Test fun theTilesReadAsOneSum() {
        assertEquals(listOf("30×", "∞", "∞"), tiles(30.0, null))
        assertEquals(listOf("30×", "5m", "= 10s"), tiles(30.0, TimeLapseLimit.Recording(5 * minute)))
        assertEquals(listOf("30×", "= 5m", "10s"), tiles(30.0, TimeLapseLimit.Clip(10_000)))
        // Another speed keeps the time that was set.
        assertEquals(listOf("120×", "5m", "= 2.5s"), tiles(120.0, TimeLapseLimit.Recording(5 * minute)))
        assertEquals(listOf("600×", "= 1h40", "10s"), tiles(600.0, TimeLapseLimit.Clip(10_000)))
        assertEquals(listOf("1800×", "1m", "= <1s"), tiles(1800.0, TimeLapseLimit.Recording(minute)))
    }

    @Test fun aCalculatedTimeHasNoCircleButTheWheelStartsNearIt() {
        val set = LapseSetting(30.0, TimeLapseLimit.Recording(5 * minute))
        assertEquals(1, set.stop(LapseDial.RECORDING))
        assertEquals(-1, set.stop(LapseDial.CLIP))
        assertEquals(10_000L, LapseDial.CLIP.steps[set.step(LapseDial.CLIP)])
        assertEquals(LapseDial.CLIP.stops, set.shown(LapseDial.CLIP))
        // Far outside the scale: the last step. No limit: the infinity in front, in both.
        assertEquals(LapseDial.CLIP.steps.lastIndex, LapseSetting(5.0, TimeLapseLimit.Recording(240 * minute)).step(LapseDial.CLIP))
        for (dial in listOf(LapseDial.RECORDING, LapseDial.CLIP)) {
            assertEquals(0, LapseSetting(5.0, null).stop(dial))
            assertEquals(0, LapseSetting(5.0, null).step(dial))
        }
    }

    @Test fun aStepOutsideThePillStandsInTheNearestPlace() {
        val fast = LapseSetting(900.0, null)
        assertEquals(listOf(null, 5L, 10L, 30L, 120L, 900L), fast.shown(LapseDial.SPEED))
        assertEquals(5, fast.stop(LapseDial.SPEED))
        val long = LapseSetting(5.0, TimeLapseLimit.Recording(120 * minute))
        assertEquals(listOf(null, 5 * minute, 10 * minute, 30 * minute, 120 * minute, 480 * minute), long.shown(LapseDial.RECORDING))
    }

    @Test fun everyDialStartsWithTheWayOutAndEveryStopIsAStep() {
        for (dial in LapseDial.entries) {
            assertTrue("$dial", dial.steps.containsAll(dial.stops))
            assertNull("$dial", dial.steps.first())
            assertNull("$dial", dial.stops.first())
            assertEquals("$dial", dial.steps.drop(1).map { it!! }.sorted().distinct(), dial.steps.drop(1))
        }
        assertEquals(TimeLapse.FACTORS.map(Int::toLong), LapseDial.SPEED.steps.drop(1))
    }

    @Test fun autoTakesBothTimesAndTheSpeedFollows() {
        val auto = LapseSetting(5.0, null).with(LapseDial.SPEED, null)
        assertEquals(listOf("= 180×", "30m", "10s"), marked(auto))
        // A time that was set stays, its own circle in the pill for each of the three.
        val kept = LapseSetting(5.0, TimeLapseLimit.Recording(5 * minute)).with(LapseDial.SPEED, null)
        assertEquals(listOf("= 30×", "5m", "10s"), marked(kept))
        assertEquals(listOf(0, 1, 1), LapseDial.entries.map(kept::stop))
        assertEquals(listOf("= 2.4×", "1m", "25s"), marked(auto.with(LapseDial.RECORDING, minute).with(LapseDial.CLIP, 25_000)))
    }

    @Test fun turningPastAutoAndBackLosesNothing() {
        for (limit in listOf(null, TimeLapseLimit.Clip(20_000), TimeLapseLimit.Recording(5 * minute))) {
            val before = LapseSetting(5.0, limit)
            assertEquals(before, before.with(LapseDial.SPEED, null).with(LapseDial.SPEED, 5))
        }
        // Times changed in Auto: how long it records is what stays.
        val changed = LapseSetting(5.0, null).with(LapseDial.SPEED, null).with(LapseDial.CLIP, 20_000).with(LapseDial.SPEED, 30)
        assertEquals(LapseSetting(30.0, TimeLapseLimit.Recording(30 * minute)), changed)
    }

    @Test fun autoNeedsTwoTimesThatMakeATimeLapse() {
        val auto = LapseSetting(5.0, null).with(LapseDial.SPEED, null)
        assertEquals(auto, auto.with(LapseDial.RECORDING, null))
        assertEquals(auto, auto.with(LapseDial.CLIP, null))
        // Whatever is picked in whatever order, the engine takes the speed.
        for (recording in LapseDial.RECORDING.steps) for (clip in LapseDial.CLIP.steps) {
            val set = auto.with(LapseDial.RECORDING, recording).with(LapseDial.CLIP, clip)
            assertTrue("$recording $clip", set.factor in TimeLapse.RANGE)
        }
        val short = auto.with(LapseDial.RECORDING, minute)
        assertEquals(30_000L, LapseDial.CLIP.steps[short.allowed(LapseDial.CLIP).last])
        assertEquals(short, short.with(LapseDial.CLIP, 45_000))
        assertEquals(LapseDial.CLIP.steps.indices, LapseSetting(5.0, null).allowed(LapseDial.CLIP))
    }

    @Test fun theWheelNamesTheTurnedValueAndItsResult() {
        fun result(set: LapseSetting, dial: LapseDial) = set.result(dial, "Auto")
        val open = LapseSetting(45.0, null)
        assertEquals("45×", result(open, LapseDial.SPEED))
        assertEquals("∞", result(open, LapseDial.CLIP))
        val set = open.with(LapseDial.RECORDING, 30 * minute)
        assertEquals("45× · 30m → 40s", result(set, LapseDial.SPEED))
        assertEquals("30m → 40s", result(set, LapseDial.RECORDING))
        val auto = open.with(LapseDial.SPEED, null)
        assertEquals("Auto · 180×", result(auto, LapseDial.SPEED))
        assertEquals("30m → 10s · 180×", result(auto, LapseDial.CLIP))
    }

    @Test fun aSpeedReadsWithADecimalOnlyWhileItIsSmall() {
        assertEquals(listOf("2×", "2.4×", "10×", "17×", "180×", "28800×"), listOf(2.0, 2.4, 9.96, 16.8, 180.0, 28_800.0).map(::speedText))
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

    @Test
    fun everyJokeComesBeforeOneComesAgain() {
        val jokes = arrayOf("a", "b", "c", "d")
        val first = List(jokes.size) { nextJoke(LapseDial.CLIP, jokes) }
        assertEquals(jokes.toSet(), first.toSet())
        assertEquals(first, List(jokes.size) { nextJoke(LapseDial.CLIP, jokes) })
    }
}
