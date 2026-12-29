package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameStepTest {
    private fun frameStep(sourceMs: Long, frameMs: Double, step: Int) = stepFilmTime(
        spanStartMs = 0, speeds = PieceSpeeds.of(0, 10_000, 1.0, null), pieceFilmMs = 10_000,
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

    @Test fun throughASpeedRangeEveryStepStillIsOneFrame() {
        // A 120 fps slow motion saved at 30: real time until 1 s and from 2 s on, slow between.
        val speeds = PieceSpeeds.of(0, 3_000, 1.0, SpeedRange(1_000, 2_000, 4.0))
        val frame = 1000.0 / 30
        var t = 0L
        for (i in 1..89) {
            t = stepFilmTime(0, speeds, 1_500, t, frame, 1)
            assertEquals("step $i", i.toLong(), Math.round(speeds.clipAt(t.toDouble()) / frame))
        }
        for (i in 88 downTo 0) {
            t = stepFilmTime(0, speeds, 1_500, t, frame, -1)
            assertEquals("back to $i", i.toLong(), Math.round(speeds.clipAt(t.toDouble()) / frame))
        }
    }

    @Test fun aSlowMotionIsKnownByItsCaptureRate() {
        assertEquals(4.0, realTimeRateOf(120f, 1000.0 / 30), 0.0)
        assertEquals("the average is a little off", 8.0, realTimeRateOf(240f, 1000.0 / 28.6), 0.0)
        assertEquals("played at 60", 2.0, realTimeRateOf(120f, 1000.0 / 60), 0.0)
        // Not slowed down: normal videos, 120 fps played as such, time lapses, nonsense.
        for ((fps, frame) in listOf(null to 33.3, 30f to 33.3, 120f to 8.33, 6f to 33.3, Float.NaN to 33.3, 0f to 33.3, 960f to 33.3)) {
            assertEquals("$fps", 1.0, realTimeRateOf(fps, frame), 0.0)
        }
    }

    @Test fun aClipSaysHowItWasTaken() {
        fun kind(fps: Float?, frameMs: Double) = ClipInfo(10_000, true, frameMs = frameMs, realTimeRate = realTimeRateOf(fps, frameMs), captureFps = fps).kind
        assertEquals(ClipKind.SLOW_MOTION, kind(120f, 1000.0 / 30))
        assertEquals(ClipKind.TIME_LAPSE, kind(6f, 1000.0 / 30))
        for ((fps, frame) in listOf(null to 33.3, 30f to 33.3, 24f to 41.7, 30f to 41.7, 120f to 8.33, 0f to 33.3, Float.NaN to 33.3)) assertEquals("$fps", null, kind(fps, frame))
        assertEquals("240 fps", ClipKind.SLOW_MOTION.rateText(240f))
        assertEquals("5×", ClipKind.TIME_LAPSE.rateText(6f))
        assertEquals(null, ClipKind.TIME_LAPSE.rateText(null))
    }
}
