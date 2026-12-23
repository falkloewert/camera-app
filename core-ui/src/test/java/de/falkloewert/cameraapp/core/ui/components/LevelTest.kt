package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class LevelTest {
    private fun rad(degrees: Double) = Math.toRadians(degrees)

    /** Up for a phone whose picture is turned by [turn] clockwise against the world, back camera at [pitch]. */
    private fun LevelSense.at(turn: Double, pitch: Double, front: Boolean = false, display: Int = 0): LevelReading {
        val lying = cos(rad(pitch))
        val z = sin(rad(pitch)) * if (front) 1 else -1
        return read((lying * sin(rad(turn))).toFloat(), (lying * cos(rad(turn))).toFloat(), z.toFloat(), front, display)
    }

    @Test
    fun readsRollAndPitchInEveryWayOfHolding() {
        for (front in listOf(false, true)) for (quarter in listOf(0.0, 90.0, 180.0, 270.0)) {
            val reading = LevelSense().at(quarter + 7, -12.0, front)
            assertEquals(quarter.toFloat(), reading.quarter, 0f)
            assertEquals(7f, reading.roll, .01f)
            assertEquals(-12f, reading.pitch, .01f)
            assertEquals(7, reading.degrees)
            assertFalse(reading.steep || reading.rollLevel || reading.pitchLevel)
        }
        // A window that turned along is upright again.
        assertEquals(0f, LevelSense().at(90.0, 0.0, display = 1).quarter, 0f)
    }

    @Test
    fun eachAxisSnapsOnItsOwnWithHysteresis() {
        val sense = LevelSense()
        assertFalse(sense.at(1.4, 20.0).rollLevel)
        sense.at(0.9, 20.0).let {
            assertTrue(it.rollLevel)
            assertFalse(it.pitchLevel)
            assertEquals(0, it.degrees)
        }
        assertTrue(sense.at(2.4, 0.5).let { it.rollLevel && it.pitchLevel })
        assertFalse(sense.at(2.6, 0.5).rollLevel)
    }

    @Test
    fun sensorNoiseAtRestIsNoNewReadingButASlowTurnIs() {
        val sense = LevelSense()
        val rest = sense.at(7.0, -12.0)
        assertSame(rest, sense.at(7.05, -12.05))
        assertSame(rest, sense.at(6.95, -11.95))
        // Small steps add up, they are measured from the reading that is shown.
        assertEquals(7.15f, sense.at(7.15, -12.0).roll, .01f)
        assertEquals(-12.15f, sense.at(7.15, -12.15).pitch, .01f)
    }

    @Test
    fun theNumberDoesNotFlickerAndLeavesWhenTurnedFar() {
        val sense = LevelSense()
        assertEquals(5, sense.at(5.0, 0.0).degrees)
        assertEquals(5, sense.at(5.55, 0.0).degrees)
        assertEquals(6, sense.at(5.7, 0.0).degrees)
        assertNull(sense.at(50.0, 0.0).degrees)
    }

    @Test
    fun lookingDownTheCrossMovesToWhereTheCameraLeans() {
        val sense = LevelSense()
        assertFalse(sense.at(0.0, -66.0).steep)
        // Top edge raised, the camera leans to the top of the picture.
        sense.at(0.0, -80.0).let {
            assertTrue(it.steep)
            assertEquals(0f, it.drift.x, .001f)
            assertEquals(-sin(rad(10.0)).toFloat(), it.drift.y, .001f)
            assertNull(it.degrees)
        }
        // Right edge raised: to the right. Too flat to say how it is held, so that stays.
        sense.at(90.0, -80.0).let {
            assertEquals(sin(rad(10.0)).toFloat(), it.drift.x, .001f)
            assertEquals(0f, it.quarter, 0f)
        }
        // Up at the ceiling it is the other edge.
        assertEquals(sin(rad(10.0)).toFloat(), LevelSense().at(0.0, 80.0).drift.y, .001f)
        assertTrue(sense.at(0.0, -89.2).plumb)
        assertTrue(sense.at(0.0, -87.8).plumb)
        assertFalse(sense.at(0.0, -87.0).plumb)
        assertTrue(sense.at(0.0, -64.0).steep)
        assertFalse(sense.at(0.0, -61.0).steep)
    }
}
