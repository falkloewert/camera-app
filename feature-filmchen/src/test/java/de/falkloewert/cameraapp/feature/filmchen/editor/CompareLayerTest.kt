package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CompareLayerTest {
    @Test fun aLayerInStepKeepsTheSpeedOfThePieceAndABigGapIsAJump() {
        for (rate in listOf(0.5, 1.0, 4.0)) {
            assertEquals(rate.toFloat(), catchUpSpeed(0, rate))
            assertEquals(rate.toFloat(), catchUpSpeed(-10, rate))
            assertNull(catchUpSpeed(5_000, rate))
            assertNull(catchUpSpeed(-5_000, rate))
        }
    }

    @Test fun inALoopTheShortWayRoundCounts() {
        assertEquals(-20L, loopDrift(4_980, 5_000)) // the layer has started over, the player has not yet
        assertEquals(20L, loopDrift(-4_980, 5_000))
        assertEquals(1_000L, loopDrift(1_000, 5_000))
        assertEquals(-9L, loopDrift(-9, Long.MIN_VALUE + 1)) // length unknown
    }

    @Test fun aSmallGapClosesWithinTwoSecondsWithoutSwinging() {
        for (rate in listOf(0.5, 1.0, 4.0)) for (start in listOf(-200.0, 150.0)) {
            var drift = start
            repeat(20) {
                val next = drift - (catchUpSpeed(drift.toLong(), rate)!! - rate) * 100
                assertTrue("$rate: $drift -> $next", abs(next) <= abs(drift))
                drift = next
            }
            assertTrue("$rate: $drift", abs(drift) <= 20 * maxOf(1.0, rate))
        }
    }
}
