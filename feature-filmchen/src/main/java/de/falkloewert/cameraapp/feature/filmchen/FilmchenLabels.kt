package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenReconciler
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Texts derived from a Filmchen; [dateText] formats a day in the user's locale (e.g. "7. Dez."). */
object FilmchenLabels {

    /**
     * The chosen name, else the day of its folder, with "(2)" for the second Filmchen of that day. The folder, not
     * the first clip, names it: a new Filmchen chosen before midnight keeps that day, so date names stay unique
     * within a year.
     */
    fun name(filmchen: Filmchen, dateText: (LocalDate) -> String, zone: ZoneId = ZoneId.systemDefault()): String =
        filmchen.customName
            ?: pendingName(filmchen.folder, dateText)
            ?: dayName(day(filmchen, zone), filmchen.dayIndex, dateText)

    /** The day of its folder, else of its first clip. */
    fun day(filmchen: Filmchen, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        FilmchenNaming.parseFolder(filmchen.folder)?.first ?: Instant.ofEpochMilli(filmchen.createdAt).atZone(zone).toLocalDate()

    /** Name a new Filmchen in [folder] will get; null for a folder not made by [FilmchenNaming.newFolder]. */
    fun pendingName(folder: String, dateText: (LocalDate) -> String): String? =
        FilmchenNaming.parseFolder(folder)?.let { (date, index) -> dayName(date, index, dateText) }

    /** Name for a duplicate of [name]: "<name> [word]"; that of a duplicate keeps one [word], the number comes on saving. */
    fun copyName(name: String, word: String): String =
        name.replace(Regex(" ${Regex.escape(word)}( \\(\\d+\\))?$"), "") + " $word"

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

    /** `3,0 s`, tenths, for a photo's hold time. */
    fun seconds(ms: Long): String = "%d,%d s".format(ms / 1000, ms % 1000 / 100)

    /** Tempo with its sign: `0,5×`, `1×`, old 1/3 as `0,33×` (decimal separator of [locale]). */
    fun tempo(rate: Double, locale: Locale = Locale.getDefault()): String =
        tempoNumber(rate, locale) + ZoomFormatter.MULTIPLICATION_SIGN

    /**
     * Tempo without the sign, for the ticks of the scale (`docs/DESIGN-SYSTEM.md` §3): below 1 up to two decimals
     * (`0,75`, which the zoom format would round to `0,8`), below 10 at most one, from 10 on whole numbers.
     */
    fun tempoNumber(rate: Double, locale: Locale = Locale.getDefault()): String {
        val exact = BigDecimal.valueOf(rate)
        val decimals = when {
            rate < 1.0 -> 2
            rate < 10.0 -> 1
            else -> 0
        }
        return exact.setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            .replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
    }

    /** "1,2 GB" from 1 GB on (decimal units as the system's storage page), "340 MB" below, "0 GB" for nothing. */
    fun size(bytes: Long, locale: Locale = Locale.getDefault()): String = when {
        bytes <= 0 -> "0 GB"
        bytes >= GB -> String.format(locale, "%.1f GB", bytes / GB.toDouble())
        else -> String.format(locale, "%d MB", (bytes / MB).coerceAtLeast(1))
    }

    private const val MB = 1_000_000L
    private const val GB = 1_000_000_000L

    /** Whole days until a deleted Filmchen is gone for good, at least 0. */
    fun daysLeft(deletedAt: Long, now: Long): Int {
        val left = TimeUnit.DAYS.toMillis(FilmchenReconciler.TRASH_DAYS.toLong()) - (now - deletedAt)
        return if (left <= 0) 0 else ((left + TimeUnit.DAYS.toMillis(1) - 1) / TimeUnit.DAYS.toMillis(1)).toInt()
    }

    /** The day the trash empties for something deleted at [deletedAt]. */
    fun trashEndsOn(deletedAt: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(deletedAt + TimeUnit.DAYS.toMillis(FilmchenReconciler.TRASH_DAYS.toLong())).atZone(zone).toLocalDate()
}
