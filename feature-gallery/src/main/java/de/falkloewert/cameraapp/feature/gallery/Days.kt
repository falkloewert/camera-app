package de.falkloewert.cameraapp.feature.gallery

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.media.gallery.Capture
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun Capture.day(zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(takenMs).atZone(zone).toLocalDate()

/** The captures in their order, one group per day. */
internal fun List<Capture>.byDay(zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, List<Capture>> = groupBy { it.day(zone) }

/** "Heute", "Gestern", "21. Dezember", with the year once it is another one. */
@Composable
internal fun dayText(day: LocalDate, today: LocalDate = LocalDate.now()): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (day) {
        today -> stringResource(R.string.gallery_today)
        today.minusDays(1) -> stringResource(R.string.gallery_yesterday)
        else -> {
            val pattern = DateFormat.getBestDateTimePattern(locale, if (day.year == today.year) "dMMMM" else "dMMMMy")
            DateTimeFormatter.ofPattern(pattern, locale).format(day)
        }
    }
}

@Composable
internal fun timeText(capture: Capture): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(LocalConfiguration.current.locales[0])
        .format(Instant.ofEpochMilli(capture.takenMs).atZone(ZoneId.systemDefault()))

/** "0:09", "1:15", from an hour on "1:02:03". */
internal fun durationText(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    val rest = "%02d".format(seconds % 60)
    return if (seconds < 3600) "${seconds / 60}:$rest" else "${seconds / 3600}:${"%02d".format(seconds / 60 % 60)}:$rest"
}
