package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MagneticZeroTest {

    private val warmth = -1f..1f
    private val exposure = -6f..6f

    @Test
    fun nearNeutralTheValueIsExactlyZero() {
        for (raw in listOf(0f, 0.05f, -0.05f, 0.12f, -0.12f)) assertEquals("$raw", 0f, magneticZero(raw, warmth), 0f)
        // 12 % of 6 steps: a finger within 0.72 of a step still lands on 0, the next whole step needs more.
        assertEquals(0f, magneticZero(0.7f, exposure), 0f)
        assertEquals(0f, magneticZero(-0.7f, exposure), 0f)
    }

    @Test
    fun beyondTheZoneTheValueGrowsFromZeroWithoutAJumpAndReachesTheEnds() {
        assertEquals(0.5f, magneticZero(0.56f, warmth), 1e-6f)
        assertEquals(-0.5f, magneticZero(-0.56f, warmth), 1e-6f)
        assertEquals(1f, magneticZero(1f, warmth), 1e-6f)
        assertEquals(-6f, magneticZero(-6f, exposure), 1e-5f)
        // Just outside the zone the value is just off 0, not a step.
        assertTrue(magneticZero(0.1201f, warmth) < 0.001f)
    }

    @Test
    fun anAsymmetricRangeSticksPerSide() {
        val range = -2f..6f
        assertEquals(0f, magneticZero(-0.2f, range), 0f)
        assertEquals(-2f, magneticZero(-2f, range), 1e-6f)
        assertEquals(6f, magneticZero(6f, range), 1e-6f)
    }

    @Test
    fun theInverseGivesBackTheFingerPositionOfAShownValue() {
        for (value in listOf(-1f, -0.5f, -0.05f, 0.05f, 0.5f, 1f)) {
            assertEquals("$value", value, magneticZero(magneticZeroInverse(value, warmth), warmth), 1e-6f)
        }
        assertEquals(0f, magneticZeroInverse(0f, warmth), 0f)
    }
}
