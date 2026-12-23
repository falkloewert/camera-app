package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class StabilizationTest {
    private val w = BlockTracker.WIDTH
    private val h = BlockTracker.HEIGHT

    @Test fun followsTheBackgroundDespiteAMovingForegroundAndRejectsCuts() {
        val random = Random(5236)
        val texture = IntArray(w * h) { random.nextInt(256) }
        fun shifted(dx: Int, dy: Int) = BlockTracker.Frame(IntArray(w * h) { index ->
            val x = index % w
            val y = index / w
            if (x in 90..190 && y in 40..110) random.nextInt(256)
            else texture[(y - dy + h) % h * w + (x - dx + w) % w]
        })
        val first = shifted(0, 0)
        val motion = BlockTracker.track(first, shifted(8, -4))!!
        assertEquals(8f, motion.x * w, 0.1f)
        assertEquals(-4f, motion.y * h, 0.1f)
        assertNull(BlockTracker.track(first, BlockTracker.Frame(IntArray(w * h) { random.nextInt(256) })))
        assertNull(BlockTracker.track(BlockTracker.Frame(IntArray(w * h) { 123 }), first))
    }

    @Test fun croppedPaddedLumaReadsUnsignedBytesAndRespectsPixelStride() {
        val stride = 2 * w + 23
        val buf = ByteBuffer.allocate(stride * (h + 3)).apply { position(7) }
        for (y in 0 until h) for (x in 0 until w) {
            buf.put(7 + stride * (1 + y) + 2 * (x + 2), (x + y).toByte())
        }
        val grid = LumaSampler().sample(buf, stride, 2, 2, 1, w, h)
        for (i in grid.pixels.indices) assertEquals((i / w + i % w) and 255, grid.pixels[i])
    }

    /** Typical step from frame to frame before and after: scene position plus correction, without the zoom. */
    private fun steps(path: List<Double>, frameUs: Long = 33_333L): Pair<Double, Double> {
        val motion = MotionPath()
        path.forEachIndexed { i, x -> motion.add(i * frameUs, if (i == 0) null else Shift((x - path[i - 1]).toFloat(), 0f)) }
        val track = motion.smooth(0)
        val seen = path.indices.map { i -> track.warp(i * frameUs, 1.0).let { path[i] + it.x / (2.0 * it.scale) } }
        fun rms(p: List<Double>) = sqrt(p.zipWithNext { a, b -> (b - a) * (b - a) }.average())
        return rms(path) to rms(seen)
    }

    @Test fun calmsTheSwayAndStepsOfAHandheldWalkVisibly() {
        for (hz in listOf(1.0, 2.0, 4.0)) {
            val (before, after) = steps(List(300) { 0.03 * sin(2 * PI * hz * it / 30) })
            assertTrue("$hz Hz: $before -> $after", after < before * 0.2)
        }
    }

    @Test fun aSteadyPanStaysAsItIsFromTheFirstToTheLastFrame() {
        val pan = MotionPath().apply { for (i in 0..90) add(i * 33_333L, Shift(0.005f, 0f)) }.smooth(0)
        for (i in 0..90) assertEquals(0f, pan.warp(i * 33_333L, 1.0).x, 0.0001f)
    }

    @Test fun aFastTurnNeitherJumpsNorLeavesTheFrame() {
        // Still, then a turn by one and a half frame widths within a second, then still.
        val path = List(150) { (it - 60).coerceIn(0, 30) * 0.05 }
        val motion = MotionPath().apply { path.forEachIndexed { i, x -> add(i * 33_333L, if (i == 0) null else Shift((x - path[i - 1]).toFloat(), 0f)) } }
        val track = motion.smooth(0)
        val warps = path.indices.map { track.warp(it * 33_333L, 1.0) }
        warps.forEach {
            assertTrue(it.scale <= 1f / 0.84f)
            assertTrue(abs(it.x) + 1 <= it.scale && abs(it.y) + 1 <= it.scale)
        }
        // The correction never moves faster than the turn itself.
        assertTrue(warps.zipWithNext { a, b -> abs(b.x - a.x) / (2 * a.scale) }.max() < 0.05f)
    }

    @Test fun speedAndRotationUseTheFirstVisibleFrameAndCutsResetTheCorrection() {
        val path = MotionPath().apply {
            add(5_020_000, null)
            add(5_060_000, Shift(0.03f, 0f))
            add(5_100_000, Shift(-0.03f, 0f))
            add(5_160_000, null)
        }
        val track = path.smooth(0)
        val second = track.warp(40_000, 1.0)
        assertTrue(second.x < 0)
        assertEquals(second, track.warp(80_000, 0.5))
        assertEquals(second, track.warp(20_000, 2.0))
        assertEquals(0f, track.warp(140_000, 1.0).x, 0f)
        assertEquals(-second.x, path.smooth(90).warp(40_000, 1.0).y, 0f)
        assertEquals(-second.x, path.smooth(180).warp(40_000, 1.0).x, 0f)
        assertEquals(second.x, path.smooth(270).warp(40_000, 1.0).y, 0f)
        val still = MotionPath().apply { add(0, null) }.smooth(0)
        assertEquals(Warp(1f, 0f, -0f, aspect = 16f / 9), still.warp(1_000, 1.0))
    }

    /** A texture seen by a camera shifted by [dx], [dy] grid pixels and turned by [angle], in a frame of [aspect]. */
    private fun seen(dx: Double, dy: Double, angle: Double, aspect: Double): BlockTracker.Frame {
        val kx = aspect / w * h // grid pixels are not square
        return BlockTracker.Frame(IntArray(w * h) { i ->
            val x = (i % w - w / 2.0 - dx) * kx
            val y = i / w - h / 2.0 - dy
            val u = cos(angle) * x + sin(angle) * y
            val v = cos(angle) * y - sin(angle) * x
            (128 + 40 * sin(u / 5.1 + 1) * cos(v / 4.3) + 40 * sin(u / 8.7 - v / 7.9) + 30 * cos(u / 13.0 + v / 3.7)).toInt()
        }, aspect)
    }

    @Test fun measuresTurnAndShiftInFramesOfAnyShape() {
        for (aspect in listOf(16.0 / 9, 4.0 / 3, 9.0 / 16)) for (angle in listOf(0.01, -0.03)) {
            val votes = BlockTracker.votes(seen(0.0, 0.0, 0.0, aspect), seen(3.0, -2.0, angle, aspect))
            val turn = BlockTracker.turn(votes, aspect)!!
            assertEquals("$aspect", angle, turn.angle.toDouble(), 0.003) // a quarter of a grid pixel at the outer blocks
            assertEquals("$aspect", 3.0, turn.shift.x.toDouble() * w, 0.35)
            assertEquals("$aspect", -2.0, turn.shift.y.toDouble() * h, 0.35)
        }
    }

    /** The corners of the shown frame, traced back into the source: outside ±1 would be black. */
    private fun Warp.showsOnlyPicture(): Boolean {
        val m = matrix()
        val det = m[0] * m[4] - m[1] * m[3]
        return listOf(-1f to -1f, -1f to 1f, 1f to -1f, 1f to 1f).all { (cx, cy) ->
            val x = cx - m[2]
            val y = cy - m[5]
            abs((m[4] * x - m[1] * y) / det) <= 1f && abs((m[0] * y - m[3] * x) / det) <= 1f
        }
    }

    @Test fun strongAlsoCalmsRollWithoutBlackCornersNormalLeavesItAlone() {
        // A walk: sway to the side and tilting, seen upright and as a rotated portrait clip.
        val sway = List(300) { 0.05 * sin(2 * PI * 0.8 * it / 30) }
        val roll = List(300) { 0.035 * sin(2 * PI * 1.1 * it / 30 + 1) }
        val motion = MotionPath(16.0 / 9)
        for (i in sway.indices) {
            val shift = Shift(if (i == 0) 0f else (sway[i] - sway[i - 1]).toFloat(), 0f)
            motion.add(i * 33_333L, shift, Turn(shift, if (i == 0) 0f else (roll[i] - roll[i - 1]).toFloat()))
        }
        for (rotation in listOf(0, 90, 180, 270)) {
            val strong = motion.smooth(rotation, StabilizeLevel.STRONG)
            val warps = sway.indices.map { strong.warp(it * 33_333L, 1.0) }
            assertTrue(warps.all { it.showsOnlyPicture() })
            assertTrue(warps.first().scale <= 1f / 0.7f)
            val left = roll.indices.map { roll[it] + warps[it].angle }
            assertTrue("$rotation: ${left.maxOf { abs(it) }}", left.maxOf { abs(it) } < 0.035 * 0.35)
        }
        assertTrue(sway.indices.all { motion.smooth(0).warp(it * 33_333L, 1.0).angle == 0f })
    }

    @Test fun strongCalmsASlowSwayThatNormalLetsThrough() {
        val slow = List(300) { 0.06 * sin(2 * PI * 0.4 * it / 30) }
        val motion = MotionPath()
        slow.forEachIndexed { i, x -> motion.add(i * 33_333L, if (i == 0) null else Shift((x - slow[i - 1]).toFloat(), 0f)) }
        fun left(level: StabilizeLevel) = motion.smooth(0, level).let { t -> slow.indices.maxOf { i -> t.warp(i * 33_333L, 1.0).let { abs(slow[i] + it.x / (2 * it.scale)) } } }
        val normal = left(StabilizeLevel.NORMAL)
        val strong = left(StabilizeLevel.STRONG)
        assertTrue("$normal -> $strong", strong < normal * 0.6)
    }

    @Test fun aTurnedPictureStaysAPictureNotASkewedOne() {
        // In a 2:1 frame the right edge's middle, one height away, goes down by the sine when turned clockwise.
        val m = Warp(1f, 0f, 0f, angle = 0.1f, aspect = 2f).matrix()
        assertEquals(cos(0.1f), m[0], 1e-6f)
        assertEquals(-2 * sin(0.1f), m[3], 1e-6f)
        assertEquals(sin(0.1f) / 2, m[1], 1e-6f)
    }

    private val piece = ExportPiece("u", 0, 2000, 1000, false, false, rate = 2.0, stabilize = StabilizeLevel.NORMAL, sourceLengthMs = 2000)
    private val plan = ExportPlan(
        "film", false, listOf(piece, piece.copy(stabilize = null), piece.copy(startMs = 2000, endMs = 4000)),
        FilmFormat.SQUARE, 0, "key", null, listOf("film.mp4"), emptyList(),
    )

    @Test fun analysisProgressCountsSourceTimeAndRenderProgressCountsFilmTime() = runTest {
        val work = Stabilization(plan)
        val values = mutableListOf<Pair<Int, Float>>()
        val tracks = work.analyze({ i, f -> values += i to f }) { _, report ->
            report(1_000_000)
            MotionPath().apply { add(0, null) }.smooth(0)
        }
        assertEquals(listOf(true, false, true), tracks.map { it != null })
        assertEquals(listOf(1, 1, 3, 3), values.map { it.first })
        assertEquals(listOf(0f, 1f / 7, 2f / 7, 3f / 7), values.map { it.second })
        assertEquals(4f / 7, work.renderProgress(0f), 0f)
        assertEquals(1f, work.renderProgress(1f), 0f)
        val plain = Stabilization(plan.copy(pieces = listOf(piece.copy(stabilize = null))))
        assertEquals(0.5f, plain.renderProgress(0.5f), 0f)
    }

    @Test fun cancellationDuringDecodeStopsAtTheNextFrameAndNeverStartsAnotherPiece() = runTest {
        var count = 0
        var released = false
        val job = launch {
            Stabilization(plan).analyze({ _, _ -> }) { _, report ->
                try {
                    count++
                    cancel()
                    report(500_000L)
                    error("analysis continued")
                } finally {
                    released = true
                }
            }
        }
        job.join()
        assertTrue(job.isCancelled && released)
        assertEquals(1, count)
    }
}
