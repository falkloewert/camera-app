package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TempoScaleTest {
    @Test fun scaleValuesSitOnTheirOwnTickAndOldOneThirdSitsBetweenItsNeighbours() {
        FilmchenEdit.RATES.forEachIndexed { i, rate -> assertEquals(i.toDouble(), tempoPosition(rate), 0.0) }
        val third = FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER
        val between = tempoPosition(third)
        assertTrue(between > 0.0 && between < 1.0)
        assertEquals((third - 0.2) / (0.5 - 0.2), between, 1e-9)
        // The shown value of an old 1/3x stays exact (0,33×) until the user moves the scale.
        assertEquals("0,33×", FilmchenLabels.tempo(third, Locale.GERMANY))
    }

    @Test fun nearestSnapsToTheClosestTickAndStaysInRange() {
        assertEquals(0, tempoNearest(-2.0))
        assertEquals(0, tempoNearest(0.44))
        assertEquals(1, tempoNearest(0.6))
        assertEquals(3, tempoNearest(3.0))
        assertEquals(9, tempoNearest(42.0))
    }

    @Test fun kindsSplitAtOne() {
        assertEquals(TempoKind.SLOW, tempoKind(0.2))
        assertEquals(TempoKind.SLOW, tempoKind(FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER))
        assertEquals(TempoKind.NORMAL, tempoKind(1.0))
        assertEquals(TempoKind.FAST, tempoKind(1.5))
        assertEquals(TempoKind.FAST, tempoKind(20.0))
    }
}
