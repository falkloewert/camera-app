package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TempoScaleTest {
    private val normal = Tempos(1.0)
    private val fps120 = Tempos(4.0)
    private val fps240 = Tempos(8.0)

    @Test fun everyTempoHasItsStepAndPillAndMarksAreOnTheWheel() {
        for (tempos in listOf(normal, fps120, fps240, Tempos(2.0), Tempos(16.0), Tempos(2.4))) {
            assertEquals(tempos.steps.sorted().distinct(), tempos.steps)
            tempos.steps.forEachIndexed { step, tempo -> assertEquals(step, tempos.step(tempo)) }
            tempos.stops.forEachIndexed { stop, tempo -> assertEquals(stop, tempos.stop(tempo)) }
            assertTrue(tempos.steps.containsAll(tempos.stops + tempos.marks))
            assertTrue(tempos.stops.size <= 6)
            assertTrue(tempos.recorded in tempos.stops && 1.0 in tempos.stops)
        }
        // The old 1/3x is not on it: the wheel starts at the nearest.
        assertEquals(0.3, normal.steps[normal.step(FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER)], 0.0)
    }

    @Test fun aSlowMotionGoesSlowerButNotAsFast() {
        assertEquals(listOf(0.25, 0.5, 1.0, 2.0, 5.0, 10.0), normal.stops)
        assertEquals(listOf(0.125, 0.25, 0.5, 1.0, 2.0, 5.0), fps120.stops)
        assertEquals(listOf(0.125, 0.25, 0.5, 1.0, 2.0), fps240.stops)
    }

    @Test fun aTempoFromTheWheelStandsInTheNearestPlaceButNeverInThatOfNormal() {
        fun place(tempo: Double) = normal.stops[normal.stop(tempo)]
        assertEquals(0.25, place(0.2), 0.0)
        assertEquals(0.5, place(0.9), 0.0)
        assertEquals(2.0, place(1.1), 0.0)
        assertEquals(5.0, place(6.0), 0.0)
        assertEquals(10.0, place(20.0), 0.0)
    }

    @Test fun norInThatOfTheRecordedOne() {
        fun place(tempo: Double) = fps120.stops[fps120.stop(tempo)]
        assertEquals(0.125, place(0.2), 0.0)
        assertEquals(0.5, place(0.3), 0.0)
        assertEquals(0.5, place(0.9), 0.0)
        assertEquals(2.0, place(1.1), 0.0)
        // Set in an older version, slower than anything there is now.
        assertEquals(0.125, fps240.stops[fps240.stop(0.05)], 0.0)
    }

    @Test fun theHandlesStayInThePieceAndAFrameApart() {
        val piece = FilmchenClip("u", addedAt = 1, durationMs = 10_000, id = "p1", startMs = 2_000, endMs = 8_000)
        assertEquals(2_000L..8_000L, piece.handles)
        assertEquals(3_000L..8_000L, movedRange(piece, piece.handles, 3_000, 8_000))
        assertEquals(7_966L..8_000L, movedRange(piece, piece.handles, 9_000, 8_000))
        assertEquals(2_000L..2_034L, movedRange(piece, piece.handles, 2_000, 1_000))
        val ranged = piece.copy(speedRange = SpeedRange(0, 5_000, 4.0))
        assertEquals(2_000L..5_000L, ranged.handles)
        // Cut so close that hardly anything of the range is left.
        val cut = piece.copy(startMs = 4_990, speedRange = SpeedRange(0, 5_000, 4.0))
        assertEquals(4_990L..5_000L, movedRange(cut, cut.handles, 4_995, 5_000))
        assertEquals(4_990L..6_000L, movedRange(cut, cut.handles, 4_990, 6_000))
    }
}
