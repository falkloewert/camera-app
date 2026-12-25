package de.falkloewert.cameraapp.feature.gallery

import de.falkloewert.cameraapp.core.media.gallery.Capture
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DaysTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(time: String) =
        Capture(time, photo = true, takenMs = LocalDateTime.parse(time).atZone(berlin).toInstant().toEpochMilli(), durationMs = 0, name = "")

    @Test
    fun aDayEndsAtMidnightWhereThePhoneIs() {
        val captures = listOf("2026-12-25T00:10", "2026-12-24T23:50", "2026-12-24T08:00").map(::at)
        assertEquals(
            mapOf(LocalDate.of(2026, 12, 25) to captures.take(1), LocalDate.of(2026, 12, 24) to captures.drop(1)),
            captures.groupBy { it.day(berlin) },
        )
    }

    @Test
    fun theTrashGoesByTheDayItIsEmptied() {
        val deleted = at("2026-12-01T10:00").copy(expiresMs = at("2027-01-24T00:10").takenMs)
        assertEquals(LocalDate.of(2027, 1, 24), deleted.lastDay(berlin))
    }

    @Test
    fun durations() {
        assertEquals("0:09", durationText(9_900))
        assertEquals("1:15", durationText(75_000))
        assertEquals("1:02:03", durationText(3_723_000))
    }
}
