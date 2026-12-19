package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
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

    @Test fun smoothsShakeButPreservesSteadyPanAndNeverSamplesOutsideTheFrame() {
        val shake = MotionPath()
        val pan = MotionPath()
        for (i in 0..40) {
            shake.add(i * 33_333L, Shift(if (i % 2 == 0) 0.04f else -0.04f, 0f))
            pan.add(i * 33_333L, Shift(0.005f, 0f))
        }
        val steady = shake.smooth(0)
        val even = steady.warp(20 * 33_333L, 1.0)
        val odd = steady.warp(21 * 33_333L, 1.0)
        assertEquals(0.04f, (odd.x - even.x) / (2 * even.scale), 0.002f)
        assertEquals(0f, pan.smooth(0).warp(20 * 33_333L, 1.0).x, 0.00001f)
        val extreme = MotionPath().apply { add(0, null); add(33_333, Shift(-0.4f, 0.6f)) }.smooth(90)
        for (t in 0L..40_000L step 500L) {
            val warp = extreme.warp(t, 1.0)
            assertTrue(warp.scale <= 1f / 0.9f)
            assertTrue(abs(warp.x) + 1 <= warp.scale && abs(warp.y) + 1 <= warp.scale)
        }
    }

    @Test fun speedAndRotationUseTheFirstVisibleFrameAndCutsResetTheCorrection() {
        val path = MotionPath().apply {
            add(5_020_000, null)
            add(5_060_000, Shift(0.03f, 0f))
            add(5_120_000, null)
        }
        val track = path.smooth(0)
        val second = track.warp(40_000, 1.0)
        assertTrue(second.x < 0)
        assertEquals(second, track.warp(80_000, 0.5))
        assertEquals(second, track.warp(20_000, 2.0))
        assertEquals(0f, track.warp(20_000, 1.0).x, 0.00001f)
        assertEquals(0f, track.warp(100_000, 1.0).x, 0f)
        assertEquals(-second.x, path.smooth(90).warp(40_000, 1.0).y, 0f)
        assertEquals(-second.x, path.smooth(180).warp(40_000, 1.0).x, 0f)
        assertEquals(second.x, path.smooth(270).warp(40_000, 1.0).y, 0f)
        val still = MotionPath().apply { add(0, null) }.smooth(0)
        assertEquals(Warp(1f, 0f, -0f), still.warp(1_000, 1.0))
    }

    private val piece = ExportPiece("u", 0, 2000, 1000, false, false, rate = 2.0, stabilize = true, sourceLengthMs = 2000)
    private val plan = ExportPlan(
        "film", false, listOf(piece, piece.copy(stabilize = false), piece.copy(startMs = 2000, endMs = 4000)),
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
        val plain = Stabilization(plan.copy(pieces = listOf(piece.copy(stabilize = false))))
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
