package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroMotionTest {

    @Test
    fun stillPhoneNeedsTheConfirmTimeBeforeReady() {
        val filter = AstroMotionFilter()
        val first = filter.update(0f, 0f, nowMs = 0)
        assertFalse(first.moving)
        assertFalse(filter.ready(first))
        val later = filter.update(0f, 0f, nowMs = ASTRO_STILL_CONFIRM_MS)
        assertTrue(filter.ready(later))
        assertTrue(later.stillForMs >= ASTRO_STILL_CONFIRM_MS)
    }

    @Test
    fun movementRestartsTheStillWait() {
        val filter = AstroMotionFilter()
        filter.update(0f, 0f, 0)
        filter.update(0f, 0f, 500)
        val moving = filter.update(1f, 0f, 600)
        assertTrue(moving.moving)
        assertFalse(filter.ready(moving))
        // The smoothed rate needs a few quiet samples to fall below the threshold again.
        var t = 700L
        var again = filter.update(0f, 0f, t)
        while (again.moving && t < 2_000) {
            t += 50
            again = filter.update(0f, 0f, t)
        }
        assertFalse(again.moving)
        assertTrue(again.stillForMs < 100)
        assertFalse(filter.ready(again))
        assertTrue(filter.ready(filter.update(0f, 0f, t + ASTRO_STILL_CONFIRM_MS)))
    }

    @Test
    fun aRealShakeIsShownAndFadesAfterTheHold() {
        val filter = AstroMotionFilter()
        filter.update(0f, 0f, 0)
        var reading = filter.update(0f, 0f, 100)
        repeat(5) { i ->
            reading = filter.update(ASTRO_SHAKE_OMEGA * 2, 0f, 100L + i * 10)
        }
        assertTrue(reading.shaking)
        // Quiet samples let the smoothed rate fall; the warning still holds for its window.
        repeat(3) { reading = filter.update(0f, 0f, 500) }
        assertTrue(reading.shaking)
        reading = filter.update(0f, 0f, 100 + 40 + ASTRO_SHAKE_HOLD_MS + 100)
        assertFalse(reading.shaking)
    }

    @Test
    fun resetForgetsThePreviousRun() {
        val filter = AstroMotionFilter()
        filter.update(0f, 0f, 0)
        filter.update(0f, 0f, 1_000)
        filter.reset()
        val reading = filter.update(0f, 0f, 2_000)
        assertFalse(filter.ready(reading))
    }
}
