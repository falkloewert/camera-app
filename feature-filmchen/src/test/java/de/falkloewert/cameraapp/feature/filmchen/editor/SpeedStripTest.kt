package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedStripTest {
    @Test fun aPlaceOnTheFilmIsItsTimeAndBack() {
        val scale = StripScale(startMs = 2_000, outMs = 12_000, widthPx = 1_000f)
        assertEquals(0f, scale.xOf(2_000), 0f)
        assertEquals(500f, scale.xOf(7_000), 0f)
        assertEquals("cut off", 1_000f, scale.xOf(20_000), 0f)
        assertEquals(7_000L, scale.timeAt(500f))
        assertEquals("beside the film", 2_000L, scale.timeAt(-30f))
        assertEquals(12_000L, scale.timeAt(1_030f))
        assertEquals(-300L, scale.msOf(-30f))
        assertEquals("no width yet", 0L, StripScale(0, 1_000, 0f).msOf(30f))
    }

    @Test fun eachLabelIsOverItsPartAndGivesWayWhereItDoesNotFit() {
        fun places(left: Float, right: Float) = tempoLabelPlaces(1_000f, left, right, insideWidth = 100f, outsideWidth = 40f, gap = 10f)
        assertEquals(TempoLabelPlaces(450f, 180f, 780f), places(400f, 600f))
        assertEquals("the whole piece", TempoLabelPlaces(450f, null, null), places(0f, 1_000f))
        assertEquals("at the start it stays on the film", TempoLabelPlaces(0f, null, 490f), places(0f, 20f))
        assertEquals("no room before", TempoLabelPlaces(50f, null, 550f), places(60f, 140f))
    }
}
