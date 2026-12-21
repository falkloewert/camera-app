package de.falkloewert.cameraapp.core.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class WarmthGainsTest {

    /** Typical daylight auto gains (red, green even, green odd, blue). */
    private val daylight = floatArrayOf(2.0f, 1.0f, 1.0f, 1.6f)

    @Test
    fun neutralKeepsTheAutoGains() {
        assertArrayEquals(daylight, WarmthGains.shift(daylight, 0f), 1e-6f)
    }

    @Test
    fun warmRaisesRedAndLowersBlue() {
        val g = WarmthGains.shift(daylight, 1f)
        val f = 2f.pow(WarmthGains.MAX_STOPS)
        assertArrayEquals(floatArrayOf(2.0f * f, 1f, 1f, 1.6f / f), g, 1e-5f)
    }

    @Test
    fun coldDoesTheOpposite() {
        val g = WarmthGains.shift(daylight, -1f)
        assertTrue(g[0] < daylight[0])
        assertTrue(g[3] > daylight[3])
    }

    @Test
    fun noGainDropsBelowOneAndTheHueStays() {
        // Tungsten light: little red gain, so cold would push red below 1.
        val tungsten = floatArrayOf(1.1f, 1f, 1f, 3f)
        val g = WarmthGains.shift(tungsten, -1f)
        assertEquals(1f, g.min(), 1e-6f)
        val f = 2f.pow(WarmthGains.MAX_STOPS)
        // Same blue-to-red ratio as without the lift.
        assertEquals((3f * f) / (1.1f / f), g[3] / g[0], 1e-4f)
    }

    @Test
    fun warmthOutsideTheRangeIsClamped() {
        assertArrayEquals(WarmthGains.shift(daylight, 1f), WarmthGains.shift(daylight, 5f), 1e-6f)
    }

    @Test
    fun nonFiniteWarmthTreatsAsNeutralAndZeroOrNaNGainsAreRejected() {
        assertArrayEquals(daylight, WarmthGains.shift(daylight, Float.NaN), 1e-6f)
        assertArrayEquals(daylight, WarmthGains.shift(daylight, Float.POSITIVE_INFINITY), 1e-6f)
        assertTrue(WarmthGains.isValid(daylight))
        assertFalse(WarmthGains.isValid(floatArrayOf(0f, 1f, 1f, 1f)))
        assertFalse(WarmthGains.isValid(floatArrayOf(Float.NaN, 1f, 1f, 1f)))
        assertFalse(WarmthGains.isValid(floatArrayOf(-1f, 1f, 1f, 1f)))
    }

    @Test
    fun primitiveIsValidMatchesArrayValidation() {
        for (channel in daylight.indices) {
            for (gain in listOf(0f, -0.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, 1f, 2f)) {
                val g = daylight.copyOf().also { it[channel] = gain }
                val valid = WarmthGains.isValid(g[0], g[1], g[2], g[3])
                assertEquals(gain.isFinite() && gain > 0f, valid)
                assertEquals(WarmthGains.isValid(g), valid)
            }
        }
        assertFalse(WarmthGains.isValid(floatArrayOf(1f, 1f, 1f)))
    }
}
