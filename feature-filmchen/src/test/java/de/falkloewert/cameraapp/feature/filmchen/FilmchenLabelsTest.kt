package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FilmchenLabelsTest {
    private fun de(rate: Double) = FilmchenLabels.tempo(rate, Locale.GERMANY)

    @Test fun everyTempoOfTheWheelShowsExact() {
        assertEquals(
            listOf(
                "0.2×", "0.25×", "0.3×", "0.4×", "0.5×", "0.6×", "0.75×", "0.9×", "1×", "1.1×", "1.25×", "1.5×",
                "1.75×", "2×", "2.5×", "3×", "4×", "5×", "6×", "8×", "10×", "12×", "15×", "20×",
            ),
            FilmchenEdit.RATES.map { FilmchenLabels.tempo(it, Locale.US) },
        )
        assertEquals("1,25×", de(1.25))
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
        assertEquals("1,33×", de(4.0 / 3))
        assertEquals("9,94×", de(9.94))
        assertEquals("10×", de(9.996))
        assertEquals("10×", de(10.49))
        assertEquals("17×", de(17.3))
    }

    @Test fun aPieceIsMeasuredInTenthsBelowAMinute() {
        assertEquals("4.4 s", FilmchenLabels.length(4_400))
        assertEquals("1:20", FilmchenLabels.length(80_000))
    }
}
