package de.falkloewert.cameraapp.v2

import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * One „Fehler melden“ (#138): what went wrong in the user's words, when, and on what. Falk reports to himself on the
 * road and later knows when to look in the Protokoll ([AppLog]); shared through Android's share menu, no account or
 * token in the app (Falk 2026-12-15).
 */
data class BugReport(
    val at: Instant,
    val text: String,
    val version: String,
    val device: String,
    val mode: String,
) {
    /** The text that is saved and shared. [zone] only for the readable time. */
    fun toText(zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        append("Problem: ").append(text.trim()).append('\n')
        append("Time: ").append(HUMAN.format(at.atZone(zone))).append('\n')
        append("Version: ").append(version).append('\n')
        append("Device: ").append(device).append('\n')
        append("Mode: ").append(mode).append('\n')
    }

    /** The Protokoll lines around the report: [BEFORE_MINUTES] before up to [AFTER_MINUTES] after. */
    fun excerptFrom(log: AppLog, zone: ZoneId = ZoneId.systemDefault()): String {
        val local = LocalDateTime.ofInstant(at, zone)
        return log.excerpt(local.minusMinutes(BEFORE_MINUTES), local.plusMinutes(AFTER_MINUTES))
    }

    companion object {
        const val BEFORE_MINUTES = 10L
        const val AFTER_MINUTES = 1L
        private val HUMAN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}

/** The saved reports, one file `<epoch millis>.txt` each under [dir]. */
class BugReportStore(private val dir: File) {
    fun save(report: BugReport) {
        dir.mkdirs()
        File(dir, "${report.at.toEpochMilli()}.txt").writeText(encode(report))
    }

    /** Newest first; unreadable files are skipped. */
    fun list(): List<BugReport> = dir.listFiles { f -> f.name.endsWith(".txt") }.orEmpty()
        .mapNotNull { file -> runCatching { decode(file.nameWithoutExtension.toLong(), file.readText()) }.getOrNull() }
        .sortedByDescending { it.at }

    fun delete(report: BugReport) {
        File(dir, "${report.at.toEpochMilli()}.txt").delete()
    }

    private fun encode(r: BugReport) = "version=${r.version.oneLine()}\ndevice=${r.device.oneLine()}\nmode=${r.mode.oneLine()}\n\n${r.text}"

    private fun decode(millis: Long, raw: String): BugReport {
        val head = raw.substringBefore("\n\n").lines().associate { it.substringBefore('=') to it.substringAfter('=') }
        return BugReport(
            at = Instant.ofEpochMilli(millis),
            text = raw.substringAfter("\n\n"),
            version = head["version"].orEmpty(),
            device = head["device"].orEmpty(),
            mode = head["mode"].orEmpty(),
        )
    }

    private fun String.oneLine() = replace('\n', ' ')
}
