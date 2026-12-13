package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.NightTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightRingTest {
    private val times = NightTimes(captureMs = 400, processingMs = 1_500)

    /** Ends of the exposing and processing parts, as the ring computes them from [times]. */
    private val exposed = RING_BEFORE_SAVED * 400f / 3_900f
    private val processed = RING_BEFORE_SAVED * 1_900f / 3_900f

    @Test
    fun exposingFillsItsPartOnTimeButNeverRunsIntoProcessing() {
        val clock = NightRingClock(startMs = 0)
        assertEquals(exposed / 2, clock.target(times, null, 200), 0.001f)
        assertTrue(clock.target(times, null, 400) in exposed * 0.8f..exposed)
        assertTrue(clock.target(times, null, 10_000) < exposed)
    }

    @Test
    fun processingFollowsTheCameraPercentAndTheClockWhicheverIsAhead() {
        val clock = NightRingClock(startMs = 0)
        clock.target(times, 0f, 500)
        assertEquals(exposed + (processed - exposed) * 0.5f, clock.target(times, 0.5f, 600), 0.001f)
        // No new percent for a while: the clock carries on, but stays inside the processing part.
        assertTrue(clock.target(times, 0.5f, 1_700) > exposed + (processed - exposed) * 0.5f)
        assertTrue(clock.target(times, 0.5f, 30_000) < processed)
    }

    @Test
    fun savingRunsOnItsUsualTimeAndStopsShortOfFull() {
        val clock = NightRingClock(startMs = 0)
        clock.target(times, 0f, 400)
        assertEquals(processed, clock.target(times, 1f, 2_000), 0.001f)
        assertEquals(processed + (RING_BEFORE_SAVED - processed) / 2, clock.target(times, 1f, 3_000), 0.001f)
        assertTrue(clock.target(times, 1f, 60_000) < RING_BEFORE_SAVED)
    }

    @Test
    fun theShownRingGlidesAndNeverRunsBackwards() {
        val clock = NightRingClock(startMs = 0)
        var last = 0f
        for (now in 16L..6_000L step 16) {
            val progress = if (now < 500) null else minOf(1f, ((now - 500) / 400) * 0.25f) // in steps of 25 %
            val shown = clock.step(times, progress, saved = false, now)
            assertTrue("ran back at $now ms", shown >= last)
            assertTrue("jumped at $now ms", shown - last < 0.05f)
            last = shown
        }
        assertTrue(last in processed..RING_BEFORE_SAVED)
    }

    @Test
    fun withoutAnEstimateTheRingStillHasThreeParts() {
        val clock = NightRingClock(startMs = 0)
        val exposing = clock.target(null, null, 300)
        val processing = clock.target(null, 0.5f, 400)
        val saving = clock.target(null, 1f, 500)
        assertTrue(0f < exposing && exposing < processing && processing < saving && saving < RING_BEFORE_SAVED)
    }

    @Test
    fun anEarlySaveFillsTheRingQuicklyInsteadOfCuttingItOff() {
        val clock = NightRingClock(startMs = 0)
        var shown = 0f
        for (now in 16L..2_400L step 16) {
            val progress = when {
                now < 400 -> null
                now < 1_900 -> 0.5f
                else -> 1f
            }
            shown = clock.step(times, progress, saved = false, now)
        }
        assertTrue(shown < 0.8f)
        var now = 2_400L
        while (shown < 1f) {
            now += 16
            val next = clock.step(times, 1f, saved = true, now)
            assertTrue(next >= shown)
            shown = next
        }
        assertTrue("took ${now - 2_400} ms", now - 2_400 <= 400)
    }
}
