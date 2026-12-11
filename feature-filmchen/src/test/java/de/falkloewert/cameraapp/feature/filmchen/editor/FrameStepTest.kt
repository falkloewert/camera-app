package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameStepTest {
    private fun frameOf(sourceMs: Long, frameMs: Double) = kotlin.math.floor(sourceMs / frameMs).toLong()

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

    @Test fun aStepFromInsideAFrameGoesToTheNextOneNotFurther() {
        val frame = 1000.0 / 60
        // 40 ms is in frame 2 (33.3–50.0): forward is frame 3, back is frame 1.
        assertEquals(3L, frameOf(frameStep(40, frame, 1), frame))
        assertEquals(1L, frameOf(frameStep(40, frame, -1), frame))
        assertEquals(0L, frameStep(5, frame, -1))
    }
}
