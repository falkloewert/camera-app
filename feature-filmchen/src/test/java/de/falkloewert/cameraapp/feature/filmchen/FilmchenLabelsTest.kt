package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FilmchenLabelsTest {
    private fun de(rate: Double) = FilmchenLabels.tempo(rate, Locale.GERMANY)

    // Moved from FilmchenEditTest with the text itself: the same values, now with the locale's separator and "×".
    @Test fun tempoShowsTheScaleExactInGermanAndEnglish() {
        assertEquals(
            listOf("0,2×", "0,5×", "0,75×", "1×", "1,5×", "2×", "3×", "5×", "10×", "20×"),
            FilmchenEdit.RATES.map(::de),
        )
        assertEquals(
            listOf("0.2×", "0.5×", "0.75×", "1×", "1.5×", "2×", "3×", "5×", "10×", "20×"),
            FilmchenEdit.RATES.map { FilmchenLabels.tempo(it, Locale.US) },
        )
    }

    @Test fun tempoBesideTheScaleKeepsTwoDecimalsBelowOne() {
        assertEquals("0,33×", de(FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER))
        assertEquals("0,33×", de(0.33))
        assertEquals("4×", de(4.0))
        assertEquals("2,5×", de(2.5))
    }

    @Test fun tempoRoundsAcrossTheLimitsWithoutLooseZeros() {
        assertEquals("0,99×", de(0.994))
        assertEquals("1×", de(0.996))
        assertEquals("1,3×", de(1.25))
        assertEquals("9,9×", de(9.94))
        assertEquals("10×", de(9.96))
        assertEquals("10×", de(10.49))
        assertEquals("17×", de(17.3))
    }

    @Test fun ticksShowTheNumberWithoutTheSign() {
        assertEquals("0,75", FilmchenLabels.tempoNumber(0.75, Locale.GERMANY))
        assertEquals("0.75", FilmchenLabels.tempoNumber(0.75, Locale.US))
        assertEquals("1", FilmchenLabels.tempoNumber(1.0, Locale.GERMANY))
        assertEquals("20", FilmchenLabels.tempoNumber(20.0, Locale.GERMANY))
    }
}
