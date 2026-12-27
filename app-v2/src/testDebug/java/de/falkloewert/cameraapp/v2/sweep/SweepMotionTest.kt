package de.falkloewert.cameraapp.v2.sweep

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepMotionTest {
    /** Soft blobs of many sizes without repetition, known at every point. */
    private val blobs = java.util.Random(4).let { r -> List(400) { floatArrayOf(r.nextFloat() * 400 - 200, r.nextFloat() * 400 - 200, 3 + r.nextFloat() * 9, r.nextFloat() * 160 - 80) } }

    private fun scene(x: Float, y: Float) = 128 + blobs.sumOf { (bx, by, r, v) ->
        val d = ((x - bx) * (x - bx) + (y - by) * (y - by)) / (r * r)
        if (d > 9) 0.0 else v * Math.exp(-d.toDouble())
    }.toFloat()

    /** The picture after its content moved by [m]. */
    private fun view(m: Motion = Motion()) = Gray(96, 128).also {
        for (y in 0 until 128) for (x in 0 until 96) {
            val px = (x - 47.5f - m.dx) / m.scale; val py = (y - 63.5f - m.dy) / m.scale
            it.v[y * 96 + x] = scene(cos(m.turn) * px + sin(m.turn) * py, -sin(m.turn) * px + cos(m.turn) * py)
        }
    }

    private fun check(m: Motion, guess: Motion = Motion()) {
        val got = measureMotion(view(), view(m), guess)
        assertEquals("$got", m.dx, got.dx, 0.1f)
        assertEquals("$got", m.dy, got.dy, 0.1f)
        assertEquals("$got", m.turn, got.turn, 0.003f)
        assertEquals("$got", m.scale, got.scale, 0.003f)
    }

    @Test fun `a still view does not move`() = check(Motion())
    @Test fun `small steps are found below one pixel`() = check(Motion(0.4f, -0.3f))
    @Test fun `a fast swing is found without a hint`() = check(Motion(-15.3f, 4.2f))
    @Test fun `lifting straight up is found`() = check(Motion(0f, 18.6f))
    @Test fun `turning and going nearer are found too`() = check(Motion(3f, 1f, 0.05f, 1.03f))

    @Test fun `a blank wall gives no movement`() =
        assertEquals(Motion(), measureMotion(Gray(96, 128, FloatArray(96 * 128) { 90f }), Gray(96, 128, FloatArray(96 * 128) { 90f })))

    /** Follows a view that lies still in the dark, right after a movement: only the noise changes. */
    private fun takenAtRest(contrast: Float, noise: Float): Int {
        val r = java.util.Random(7)
        val still = view()
        fun shot() = Gray(96, 128, FloatArray(still.v.size) { 20 + (still.v[it] - 128) * contrast + noise * r.nextGaussian().toFloat() })
        val gate = MoveGate()
        gate.take(0, Place(x = 0.1f))
        var last = shot(); var place = Place(x = 0.1f); var motion = Motion(-8f, 0f); var taken = 0
        for (i in 1..90) {
            val now = shot()
            val m = measureMotion(last, now, if (gate.moving) motion else Motion())
            val next = Place(place.x - m.dx / 96, place.y - m.dy / 96, place.turn - m.turn, place.zoom + kotlin.math.ln(m.scale))
            if (gate.take(i * frame, next)) { last = now; place = next; motion = m; taken++ }
        }
        return taken
    }

    @Test fun `noise in the dark is no movement`() {
        val taken = listOf(0f to 1f, 0f to 4f, 0.02f to 1f, 0.05f to 2f, 0.2f to 3f, 1f to 3f).associateWith { takenAtRest(it.first, it.second) }
        println("rest: $taken")
        // Within its patience the gate may still take a few.
        assertTrue("contrast to noise, pictures taken: $taken", taken.values.all { it <= 12 })
    }

    private val frame = 33_333_333L

    @Test fun `a trembling hand takes no picture`() {
        val gate = MoveGate()
        for (i in 1..300) assertFalse(gate.take(i * frame, Place(0.006f * sin(i * 0.9f), 0.006f * cos(i * 0.5f))))
    }

    @Test fun `a movement takes every picture and ends at rest`() {
        val gate = MoveGate()
        val taken = (1..90).count { gate.take(it * frame, Place(y = -0.01f * minOf(it, 60))) }
        assertTrue("$taken", taken in 58..60)
        assertFalse(gate.moving)
    }

    @Test fun `going nearer and turning count as movement`() {
        for (go in listOf<(Int) -> Place>({ Place(zoom = 0.02f * it) }, { Place(turn = 0.02f * it) })) {
            val gate = MoveGate()
            assertTrue((1..30).count { gate.take(it * frame, go(it)) } > 20)
        }
    }

    /** What a camera sees that stands still, looks this way and never turns around its lens. */
    private fun look(yaw: Double, pitch: Double): Gray {
        val out = Gray(96, 128)
        val f = 48 / kotlin.math.tan(Math.toRadians(27.5))
        for (py in 0 until 128) for (px in 0 until 96) {
            val x = (px - 47.5) / f; val y = -(py - 63.5) / f; val n = kotlin.math.sqrt(1 + x * x + y * y)
            // first up and down, then around the vertical axis
            val up = (y * cos(pitch) + sin(pitch)) / n; val deep = (cos(pitch) - y * sin(pitch)) / n; val side = x / n
            val east = side * cos(yaw) + deep * sin(yaw); val north = deep * cos(yaw) - side * sin(yaw)
            out.v[py * 96 + px] = 128 + waves.sumOf { (a, b, c, s) -> 12 * sin(a * east + b * north + c * up + s) }.toFloat()
        }
        return out
    }

    private val waves = java.util.Random(9).let { r -> List(24) { DoubleArray(4) { (r.nextDouble() - 0.5) * 50 } } }

    /** Twice around a square: right, down, left, up. Returns the turn and the way from the start, both should be none. */
    private fun loop(lean: Lean?): Place {
        val corners = listOf(-30 to -20, 30 to -20, 30 to -60, -30 to -60, -30 to -20)
        val tracker = SweepTracker()
        var ns = 0L
        for (round in 1..2) for ((from, to) in corners.zipWithNext()) for (i in 0..15) {
            val yaw = from.first + (to.first - from.first) * i / 15.0
            val pitch = from.second + (to.second - from.second) * i / 15.0
            tracker.add(ns, look(Math.toRadians(yaw), Math.toRadians(pitch)), lean)
            ns += frame
        }
        return tracker.place
    }

    @Test fun `loops do not turn the picture`() {
        val blind = loop(null)
        val held = loop(Lean(0f, 1f))
        println("two loops: pictures only $blind, with gravity $held")
        assertTrue("$blind", kotlin.math.abs(blind.turn) > 0.6f)
        assertEquals(0f, held.turn, 0.1f)
    }

    @Test fun `gravity tells how the phone is held`() {
        val half = kotlin.math.sqrt(0.5f)
        // upright: a quarter turn around the x axis lifts the phone from the table
        assertEquals(0f, Lean.of(half, 0f, 0f, half).turn, 0.001f)
        assertEquals(1f, Lean.of(half, 0f, 0f, half).trust, 0.001f)
        // flat on the table there is no upright
        assertEquals(0f, Lean.of(0f, 0f, 0f, 1f).trust, 0.001f)
        // then a quarter to the left around its own screen
        assertEquals(-Math.PI / 2, Lean.of(0.5f, -0.5f, 0.5f, 0.5f).turn.toDouble(), 0.001)
    }

    @Test fun `a phone held sideways gives an upright picture`() {
        val tracker = SweepTracker()
        tracker.add(0, view(), Lean(-1.5f, 1f))
        assertEquals(-Math.PI.toFloat() / 2, tracker.place.turn, 0.001f)
    }
}
