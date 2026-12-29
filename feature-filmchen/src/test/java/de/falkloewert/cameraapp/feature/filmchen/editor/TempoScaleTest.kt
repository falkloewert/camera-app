package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TempoScaleTest {
    @Test fun everyRateHasItsStepAndPillAndMarksAreOnTheWheel() {
        assertEquals(FilmchenEdit.RATES.sorted().distinct(), FilmchenEdit.RATES)
        FilmchenEdit.RATES.forEachIndexed { step, rate -> assertEquals(step, tempoStep(rate)) }
        assertTrue(FilmchenEdit.RATES.containsAll(TEMPO_STOPS + TEMPO_MARKS))
        // The old 1/3x is not on it: the wheel starts at the nearest.
        assertEquals(0.3, FilmchenEdit.RATES[tempoStep(FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER)], 0.0)
    }

    @Test fun aRateFromTheWheelStandsInTheNearestPlaceButNeverInThatOfNormal() {
        TEMPO_STOPS.forEachIndexed { stop, rate -> assertEquals(stop, tempoStop(rate)) }
        fun place(rate: Double) = TEMPO_STOPS[tempoStop(rate)]
        assertEquals(0.25, place(0.2), 0.0)
        assertEquals(0.5, place(0.9), 0.0)
        assertEquals(2.0, place(1.1), 0.0)
        assertEquals(5.0, place(6.0), 0.0)
        assertEquals(10.0, place(20.0), 0.0)
    }
}
