package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenReconciler
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Texts derived from a Filmchen; [dateText] formats a day in the user's locale (e.g. "7. Dez."). */
object FilmchenLabels {

    /** The chosen name, else the start day, with "(2)" for the second Filmchen of that day. */
    fun name(filmchen: Filmchen, dateText: (LocalDate) -> String, zone: ZoneId = ZoneId.systemDefault()): String =
        filmchen.customName ?: dayName(Instant.ofEpochMilli(filmchen.createdAt).atZone(zone).toLocalDate(), filmchen.dayIndex, dateText)

    /** Name a new Filmchen in [folder] will get; null for a folder not made by [FilmchenNaming.newFolder]. */
    fun pendingName(folder: String, dateText: (LocalDate) -> String): String? =
        FilmchenNaming.parseFolder(folder)?.let { (date, index) -> dayName(date, index, dateText) }

    private fun dayName(date: LocalDate, index: Int, dateText: (LocalDate) -> String) =
        dateText(date) + if (index > 1) " ($index)" else ""

    /** `m:ss`, hours as `h:mm:ss`. */
    fun duration(ms: Long): String {
        val total = TimeUnit.MILLISECONDS.toSeconds(ms)
        val (h, m, s) = Triple(total / 3600, total % 3600 / 60, total % 60)
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** `m:ss,cc` (hundredths), for the editor's playhead. */
    fun precise(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return "%s,%02d".format(duration(t), t % 1000 / 10)
    }

    /** Whole days until a deleted Filmchen is gone for good, at least 0. */
    fun daysLeft(deletedAt: Long, now: Long): Int {
        val left = TimeUnit.DAYS.toMillis(FilmchenReconciler.TRASH_DAYS.toLong()) - (now - deletedAt)
        return if (left <= 0) 0 else ((left + TimeUnit.DAYS.toMillis(1) - 1) / TimeUnit.DAYS.toMillis(1)).toInt()
    }
}
