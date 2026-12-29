package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PieceSpeedsTest {
    /** 5 s taken at 120 fps, saved as 20 s: slow as recorded from 4 s to 16 s, real time around it. */
    private val slow = FilmchenClip("content://media/1", addedAt = 1, durationMs = 20_000, id = "p1", speedRange = SpeedRange(4_000, 16_000, 4.0))

    private fun key(p: FilmchenClip) = Filmchen("f", createdAt = 1, clips = listOf(p), updatedAt = 1).exportKey()

    @Test fun realTimeAroundTheRange() {
        assertEquals(14_000L, slow.filmMs)
        assertEquals(listOf(4.0, 1.0, 1.0, 4.0), listOf(0.0, 4_000.0, 15_999.0, 16_000.0).map(slow.speeds::rateAt))
        assertEquals(listOf(0.0, 500.0, 1_000.0, 7_000.0, 13_000.0, 14_000.0), listOf(0.0, 2_000.0, 4_000.0, 10_000.0, 16_000.0, 20_000.0).map(slow.speeds::filmAt))
        assertEquals(listOf(4_000L, 16_000L, null), listOf(0.0, 4_000.0, 16_000.0).map(slow.speeds::nextChange))
    }

    @Test fun thereAndBackAgainIsTheSamePlace() {
        val fast = slow.copy(rate = 5.0, speedRange = SpeedRange(4_000, 16_000), startMs = 1_500, endMs = 18_200)
        for (p in listOf(slow, fast, slow.copy(speedRange = null, rate = 0.3))) for (ms in p.startMs..p.outMs step 137) {
            assertEquals(ms.toDouble(), p.speeds.clipAt(p.speeds.filmAt(ms.toDouble())), 1e-6)
        }
    }

    @Test fun withoutARangeTheOldLengthsStay() {
        for (rate in FilmchenEdit.RATES) assertEquals(Math.round(9_999 / rate), slow.copy(speedRange = null, rate = rate, endMs = 9_999).filmMs)
    }

    @Test fun splittingKeepsWhatPlays() {
        val f = Filmchen("f", createdAt = 1, clips = listOf(slow), updatedAt = 1)
        for (at in listOf(2_000L, 4_000L, 9_000L, 16_000L, 18_000L)) {
            assertEquals("at $at", 14_000L, checkNotNull(FilmchenEdit.split(f, "p1", at)).totalDurationMs)
        }
        // Wholly beside the range: real time, not slow all along.
        assertEquals(500L, slow.copy(startMs = 18_000).filmMs)
    }

    @Test fun onlyARangeThatDoesSomethingIsAnotherFilm() {
        val whole = slow.copy(speedRange = null)
        assertNotEquals(key(whole), key(slow))
        assertEquals(key(whole), key(slow.copy(speedRange = SpeedRange(0, 20_000, 4.0))))
        assertEquals(key(whole), key(slow.copy(speedRange = SpeedRange(4_000, 16_000, 1.0))))
        assertNotEquals(key(whole), key(slow.copy(startMs = 18_000)))
        assertNotEquals(key(whole.copy(startMs = 18_000)), key(slow.copy(startMs = 18_000)))
        assertNull(slow.copy(photo = true, endMs = 3_000).speeds.outside)
    }
}
