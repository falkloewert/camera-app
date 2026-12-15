package de.falkloewert.cameraapp.v2

import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Protokoll (#138): the app's own logcat lines in one file per day under [dir], kept [KEEP_DAYS] days. logcat
 * alone is a ring buffer that reached back about 5 hours on the Pixel and is empty after a restart. Bug reports cut
 * their excerpt from here ([excerpt]).
 */
class AppLog(private val dir: File) {
    private val started = AtomicBoolean(false)

    /** Streams this process's logcat into the day files; once per process, on a daemon thread. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        dir.mkdirs()
        prune(dir, LocalDate.now())
        Thread(::follow, "AppLog").apply { isDaemon = true }.start()
    }

    /** Follows logcat; when it ends (logd restarted) it starts again after the last line it wrote. */
    private fun follow() {
        var day: String? = null
        var out: java.io.Writer? = null
        var written = 0L
        var last: String? = null
        while (true) {
            try {
                val since = last?.let { listOf("-T", it) }.orEmpty()
                val command = listOf("logcat", "-v", "threadtime", "-v", "year", "--pid=${android.os.Process.myPid()}") + since
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    val time = timeOf(line)
                    // -T repeats the line at that very time.
                    if (time != null && last != null && line.substring(0, 23) <= last!!) return@forEachLine
                    val lineDay = time?.toLocalDate()?.toString() ?: day ?: LocalDate.now().toString()
                    if (lineDay != day) {
                        out?.close()
                        day = lineDay
                        val file = File(dir, "$lineDay.log")
                        written = file.length()
                        out = file.appendingWriter()
                        prune(dir, LocalDate.parse(lineDay))
                    }
                    // A runaway loop must not fill the phone; the rest of the day is lost, the next day starts fresh.
                    if (written < MAX_DAY_BYTES) {
                        out?.apply { write(line); write("\n"); flush() }
                        written += line.length + 1
                    }
                    if (time != null) last = line.substring(0, 23)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Protokoll interrupted", e)
            }
            Thread.sleep(RESTART_MS)
        }
    }

    /** Day files, oldest first. */
    fun files(): List<File> = dir.listFiles { f -> f.name.endsWith(".log") }.orEmpty().sortedBy { it.name }

    /** The last [count] lines, from the newest day files back. */
    fun tail(count: Int): List<String> {
        val lines = ArrayDeque<String>()
        for (file in files().asReversed()) {
            lines.addAll(0, file.readLines().takeLast(count - lines.size))
            if (lines.size >= count) break
        }
        return lines
    }

    /** Lines from [from] to [to] (both inclusive); continuation lines without a time stay with the line above. */
    fun excerpt(from: LocalDateTime, to: LocalDateTime): String = buildString {
        var inside = false
        for (file in files()) {
            val day = runCatching { LocalDate.parse(file.nameWithoutExtension) }.getOrNull() ?: continue
            if (day < from.toLocalDate() || day > to.toLocalDate()) continue
            file.forEachLine { line ->
                val time = timeOf(line)
                if (time != null) inside = time in from..to
                if (inside) append(line).append('\n')
            }
        }
    }

    companion object {
        const val KEEP_DAYS = 7L
        const val MAX_DAY_BYTES = 8L * 1024 * 1024
        private const val TAG = "AppLog"
        private const val RESTART_MS = 5_000L
        private val LINE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

        private val LINE_PARTS = Regex("""^\S+ (\S+)\s+\d+\s+\d+ (\S) (.*)$""")

        /** A line for reading on the phone: time, level and message, without date, pid and tid. */
        fun short(line: String): String =
            LINE_PARTS.find(line)?.destructured?.let { (time, level, rest) -> "$time $level $rest" } ?: line

        /** Deletes day files older than [KEEP_DAYS] days before [today]. */
        fun prune(dir: File, today: LocalDate) {
            val oldest = today.minusDays(KEEP_DAYS - 1)
            dir.listFiles { f -> f.name.endsWith(".log") }.orEmpty().forEach { file ->
                val day = runCatching { LocalDate.parse(file.nameWithoutExtension) }.getOrNull()
                if (day == null || day < oldest) file.delete()
            }
        }

        /** The time of a `logcat -v threadtime -v year` line, null for anything else (e.g. „--------- beginning of main“). */
        fun timeOf(line: String): LocalDateTime? =
            // Cheap shape check first: stack trace lines would each throw in parse.
            if (line.length < 23 || line[4] != '-' || line[10] != ' ' || line[19] != '.') {
                null
            } else {
                runCatching { LocalDateTime.parse(line.substring(0, 23), LINE_TIME) }.getOrNull()
            }

        private fun File.appendingWriter() = java.io.FileOutputStream(this, true).bufferedWriter()
    }
}

private var processLog: AppLog? = null

/** The one [AppLog] of this process, in the app's files under `protokoll`. */
@Synchronized
fun appLog(context: Context): AppLog =
    processLog ?: AppLog(File(context.applicationContext.filesDir, "protokoll")).also { processLog = it }
