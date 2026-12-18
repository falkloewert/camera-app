package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameStepTest {
    private fun frameStep(sourceMs: Long, frameMs: Double, step: Int) = stepFilmTime(
        spanStartMs = 0, pieceStartMs = 0, pieceFilmMs = 10_000, rate = 1.0,
        offsetMs = sourceMs, frameMs = frameMs, step = step,
    )

    // An exact seek shows the first frame starting at or after the time.
    private fun frameOf(sourceMs: Long, frameMs: Double) = kotlin.math.ceil(sourceMs / frameMs - 1e-9).toLong()

    @Test fun theFrameLengthFollowsTheClipsRate() {
        assertEquals(1000.0 / 60, frameMsOf(10_000, 600), 0.001)
        assertEquals(1000.0 / 30, frameMsOf(10_000, 300), 0.001)
        assertEquals(DEFAULT_FRAME_MS, frameMsOf(10_000, null), 0.001)
        assertEquals(DEFAULT_FRAME_MS, frameMsOf(10_000, 0), 0.001)
    }

    @Test fun eachStepIsExactlyOneFrameAt60And30Fps() {
        for (fps in listOf(30, 60)) {
            val frame = 1000.0 / fps
            var t = 0L
            // A hundred steps forward land on a hundred different frames in a row, without drift.
            for (i in 1..100) {
                t = frameStep(t, frame, 1)
                assertEquals("$fps fps step $i", i.toLong(), frameOf(t, frame))
            }
            for (i in 99 downTo 0) {
                t = frameStep(t, frame, -1)
                assertEquals("$fps fps back to $i", i.toLong(), frameOf(t, frame))
            }
        }
    }

    @Test fun theFirstStepFromAFrameStartShowsTheNextFrame() {
        val frame = 1000.0 / 60
        assertEquals(1L, frameOf(frameStep(0, frame, 1), frame))
        // 33 ms is frame 2's start rounded down (33.3): it counts as frame 2.
        assertEquals(3L, frameOf(frameStep(33, frame, 1), frame))
        assertEquals(1L, frameOf(frameStep(33, frame, -1), frame))
    }

    @Test fun aStepFromInsideAFrameGoesToTheNextOneNotFurther() {
        val frame = 1000.0 / 60
        // At 40 ms (after scrubbing) the seek shows frame 3 (from 50.0): forward is frame 4, back is frame 2.
        assertEquals(3L, frameOf(40, frame))
        assertEquals(4L, frameOf(frameStep(40, frame, 1), frame))
        assertEquals(2L, frameOf(frameStep(40, frame, -1), frame))
        assertEquals(0L, frameStep(5, frame, -1))
    }
}
