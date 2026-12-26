package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.ui.components.LevelSense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class LevelGateTest {
    private val sense = LevelSense()
    private val gate = LevelGate()
    private var pitch = 0f
    private var nanos = 1_000_000_000L
    private var focusing = false

    /** Tilts to [to] in [ms], or pans that fast with [pan] degrees per second; true if the level was there all the time. */
    private fun move(ms: Int, to: Float = pitch, pan: Float = 0f): Boolean {
        val steps = ms / STEP_MS
        val step = (to - pitch) / steps
        var always = true
        repeat(steps) {
            pitch += step
            nanos += STEP_MS * 1_000_000L
            val rad = Math.toRadians(pitch.toDouble())
            val reading = sense.read(0f, cos(rad).toFloat(), -sin(rad).toFloat(), front = false)
            always = gate.update(reading, kotlin.math.abs(step) + pan * STEP_MS / 1000f, nanos, focusing) && always
        }
        return always
    }

    @Test
    fun comesWhenHeldStillAndStaysWhileAligning() {
        move(300)
        assertFalse(gate.shown)
        move(700)
        assertTrue(gate.shown)
        // Straightening the picture, and a short jerk.
        assertTrue(move(1_000, to = 12f))
        assertTrue(move(100, pan = 60f))
        assertTrue(move(500))
        // A pan across the scene keeps it away, although the phone stays level.
        move(800, pan = 60f)
        assertFalse(gate.shown)
        move(300)
        assertFalse(gate.shown)
        move(700)
        assertTrue(gate.shown)
    }

    @Test
    fun comesSoonAndSurvivesAWobble() {
        move(500)
        assertTrue(gate.shown)
        // Slow following of the scene, and a quick move that ends again.
        assertTrue(move(2_000, pan = 35f))
        assertTrue(move(400, pan = 70f))
        assertTrue(move(500))
    }

    @Test
    fun leavesFarFromTheHorizonAndComesBackLookingDown() {
        move(1_000)
        assertTrue(move(2_000, to = -28f))
        move(500, to = -33f)
        assertFalse(gate.shown)
        // Between horizon and floor never, however still.
        move(2_000, to = -45f)
        move(2_000)
        assertFalse(gate.shown)
        move(1_000, to = -85f)
        assertFalse(gate.shown)
        move(1_000)
        assertTrue(gate.shown)
        // Straight from the floor to the horizon it needs a new rest.
        move(200, to = 0f)
        assertFalse(gate.shown)
        move(1_000)
        assertTrue(gate.shown)
    }

    @Test
    fun aTapToFocusShowsItAtOnceAndKeepsIt() {
        move(200, pan = 60f)
        focusing = true
        move(20, pan = 60f)
        assertTrue(gate.shown)
        assertTrue(move(1_000, pan = 60f))
        // Between horizon and floor it still means nothing, at the floor it is back at once.
        move(500, to = -45f)
        assertFalse(gate.shown)
        move(500, to = -80f)
        assertTrue(gate.shown)
        // Afterwards the usual rules: resting it stays, a swing takes it away.
        focusing = false
        assertTrue(move(1_000))
        move(800, pan = 60f)
        assertFalse(gate.shown)
    }

    @Test
    fun neverLookingUp() {
        move(500, to = 85f)
        move(2_000)
        assertFalse(gate.shown)
    }

    @Test
    fun aPauseOfTheSensorStartsOver() {
        move(1_000)
        nanos += 5_000_000_000L
        move(300)
        assertTrue(gate.shown)
        val fresh = LevelGate()
        assertFalse(fresh.update(sense.read(0f, 1f, 0f, front = false), 0f, nanos))
    }

    @Test
    fun turnBetweenAttitudesIgnoresTheSignOfTheQuaternion() {
        val half = Math.toRadians(1.0)
        val a = floatArrayOf(1f, 0f, 0f, 0f)
        val b = floatArrayOf(cos(half).toFloat(), 0f, sin(half).toFloat(), 0f)
        assertEquals(2f, turnBetween(a, b), .001f)
        assertEquals(2f, turnBetween(a, FloatArray(4) { -b[it] }), .001f)
        assertEquals(0f, turnBetween(b, b), 0f)
    }

    private companion object {
        const val STEP_MS = 20
    }
}
