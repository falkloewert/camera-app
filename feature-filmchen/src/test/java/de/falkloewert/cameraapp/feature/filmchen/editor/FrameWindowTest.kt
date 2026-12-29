package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameWindowTest {
    // 30 fps with a dropped frame after the fourth, as phones write it.
    private val times = listOf(0L, 33_333, 66_667, 100_000, 166_667, 200_000)
    private val run = FrameRun("clip", 0, 233_000, times.map { it to it })

    @Test fun showsTheFrameAnExactSeekWould() {
        assertEquals(0L, run.at(0, Long.MAX_VALUE))
        assertEquals(33_333L, run.at(33_000, Long.MAX_VALUE))
        assertEquals(66_667L, run.at(34_000, Long.MAX_VALUE))
    }

    @Test fun atTheEndOfAPieceItsLastFrameStays() {
        assertEquals(100_000L, run.at(110_000, 120_000))
        assertNull("the next frame may still come", run.at(210_000, Long.MAX_VALUE))
        assertEquals(200_000L, run.until(Long.MAX_VALUE).at(210_000, Long.MAX_VALUE))
    }

    @Test fun knowsNothingOutsideTheDecodedRange() {
        assertNull(run.at(300_000, Long.MAX_VALUE))
        assertNull(FrameRun("clip", 50_000, 60_000, emptyList<Pair<Long, Long>>()).at(55_000, Long.MAX_VALUE))
    }

    private fun steady(rate: Double) = PieceSpeeds.of(0, 10_000, rate, null)

    private fun walk(rate: Double, step: Int, from: Long, filmMs: Long, startUs: Long = 0, endUs: Long = Long.MAX_VALUE): List<Long> {
        val seen = mutableListOf<Long>()
        var film = from
        while (true) {
            val place = FramePlace("clip", startUs + Math.round(film * rate) * 1000, startUs, endUs)
            seen += run.until(Long.MAX_VALUE).at(place.us, endUs)!!
            film = run.until(Long.MAX_VALUE).stepFrom(place, steady(rate), filmMs, step) ?: return seen
            if (film !in 0 until filmMs) return seen
        }
    }

    @Test fun everyStepShowsTheNextRealFrameAtAnyTempo() {
        for (rate in listOf(0.25, 0.3, 0.5, 1.0, 1.5, 2.0, 5.0, 10.0)) {
            val filmMs = Math.round(233 / rate)
            assertEquals("$rate forward", times, walk(rate, 1, 0, filmMs))
            assertEquals("$rate back", times.reversed(), walk(rate, -1, (200 / rate).toLong(), filmMs))
        }
    }

    @Test fun aStepOverTheCutLeavesThePiece() {
        val last = FramePlace("clip", 100_000, 33_000, 120_000)
        assertEquals(87L, run.stepFrom(last, steady(1.0), 87, 1))
        assertEquals(-1L, run.stepFrom(FramePlace("clip", 33_000, 33_000, 120_000), steady(1.0), 87, -1))
        assertNull(run.stepFrom(last.copy(uri = "other"), steady(1.0), 87, 1))
    }

    @Test fun decodesAroundTheLineAndGoesOnBeforeItRunsOut() {
        assertEquals(0L until 500, missingFrames(null, "clip", 100, 400))
        val all = FrameRun<Unit>("clip", 600, 1_400)
        assertNull(missingFrames(all, "clip", 1_000, 400))
        assertNull(missingFrames(all, "clip", 1_190, 400))
        assertEquals(1_400L until 1_610, missingFrames(all, "clip", 1_210, 400))
        assertEquals(390L until 600, missingFrames(all, "clip", 790, 400))
        assertEquals("elsewhere", 4_600L until 5_400, missingFrames(all, "clip", 5_000, 400))
        assertEquals("another clip", 600L until 1_400, missingFrames(all, "b", 1_000, 400))
        assertNull("the video begins there", missingFrames(FrameRun<Unit>("clip", 0, 1_400), "clip", 10, 400))
    }

    @Test fun runsGrowOnBothSidesAndShrinkToTheLine() {
        val grown = FrameRun("clip", 10, 10, emptyList<Pair<Long, String>>()).then(10, "a").then(20, "b").until(30).after(0, listOf(5L to "z"))
        assertEquals(listOf(5L, 10L, 20L), grown.frames.map { it.first })
        assertEquals(0L to 30L, grown.fromUs to grown.toUs)
        val cut = grown.within(6, 20)
        assertEquals(listOf(10L), cut.frames.map { it.first })
        assertEquals(6L to 20L, cut.fromUs to cut.toUs)
        assertEquals("the video's end stays known", Long.MAX_VALUE, grown.until(Long.MAX_VALUE).within(6, 90).toUs)
    }
}
