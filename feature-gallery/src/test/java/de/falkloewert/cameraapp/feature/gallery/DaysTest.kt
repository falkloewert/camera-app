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
    fun durations() {
        assertEquals("0:09", durationText(9_900))
        assertEquals("1:15", durationText(75_000))
        assertEquals("1:02:03", durationText(3_723_000))
    }

    @Test
    fun preciseDurations() {
        assertEquals("0:00.00", preciseDurationText(0))
        assertEquals("0:04.27", preciseDurationText(4_275))
        assertEquals("1:02:03.45", preciseDurationText(3_723_456))
    }
}
