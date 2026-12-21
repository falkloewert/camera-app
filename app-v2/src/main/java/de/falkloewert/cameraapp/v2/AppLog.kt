package de.falkloewert.cameraapp.v2

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Protokoll (#138): the app's own logcat lines in one file per day under [dir], kept [KEEP_DAYS] days. logcat
 * alone is a ring buffer that reached back about 5 hours on the Pixel and is empty after a restart. Bug reports cut
 * their excerpt from here ([excerpt]).
 */
class AppLog internal constructor(
    private val dir: File,
    private val clockMs: () -> Long,
    private val flushBytes: Long,
    private val flushIntervalMs: Long,
) {
    constructor(dir: File) : this(
        dir = dir,
        clockMs = { System.nanoTime() / 1_000_000L },
        flushBytes = FLUSH_BYTES,
        flushIntervalMs = FLUSH_INTERVAL_MS,
    )

    private val started = AtomicBoolean(false)
    private val writeLock = Any()

    private var day: String? = null
    private var out: Writer? = null
    private var written = 0L
    private var unflushedBytes = 0L
    private var lastFlushMs = 0L
    private var last: String? = null

    /** Streams this process's logcat into the day files; once per process, on a daemon thread. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        Thread(::follow, "AppLog").apply { isDaemon = true }.start()
    }

    /** Follows logcat; when it ends (logd restarted) it starts again after the last line it wrote. */
    private fun follow() {
        synchronized(writeLock) {
            dir.mkdirs()
            prune(dir, LocalDate.now())
        }
        while (true) {
            try {
                val since = synchronized(writeLock) { last }?.let { listOf("-T", it) }.orEmpty()
                val command = listOf("logcat", "-v", "threadtime", "-v", "year", "--pid=${android.os.Process.myPid()}") + since
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    appendLine(line)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Protokoll interrupted", e)
            } finally {
                flush()
            }
            Thread.sleep(RESTART_MS)
        }
    }

    /** Appends one logcat line, buffering writes until [flushBytes], [flushIntervalMs], day rollover or [flush]. */
    internal fun appendLine(line: String, today: () -> LocalDate = LocalDate::now) {
        synchronized(writeLock) {
            var validStamp = false
            var lineDay: String? = null
            if (hasTimestampShape(line)) {
                val currentDay = day
                if (currentDay != null && line.regionMatches(0, currentDay, 0, 10)) {
                    validStamp = true
                    lineDay = currentDay
                } else {
                    val parsed = runCatching { LocalDate.parse(line.substring(0, 10)) }.getOrNull()
                    if (parsed != null) {
                        validStamp = true
                        lineDay = parsed.toString()
                    }
                }
            }
            // -T repeats the line at that very time.
            val stamp = if (validStamp) line.substring(0, 23) else null
            if (stamp != null && last != null && stamp <= last!!) return
            val targetDay = lineDay ?: day ?: today().toString()
            if (targetDay != day) {
                closeWriterLocked()
                day = targetDay
                dir.mkdirs()
                val file = File(dir, "$targetDay.log")
                written = file.length()
                out = file.appendingWriter()
                lastFlushMs = clockMs()
                unflushedBytes = 0L
                prune(dir, LocalDate.parse(targetDay))
            }
            // A runaway loop must not fill the phone; the rest of the day is lost, the next day starts fresh.
            if (written < MAX_DAY_BYTES) {
                val writer = out
                if (writer != null) {
                    writer.write(line)
                    writer.write("\n")
                    val bytes = line.length + 1L
                    written += bytes
                    unflushedBytes += bytes
                    val now = clockMs()
                    if (unflushedBytes >= flushBytes || now - lastFlushMs >= flushIntervalMs) {
                        writer.flush()
                        unflushedBytes = 0L
                        lastFlushMs = now
                    }
                }
            }
            if (stamp != null) last = stamp
        }
    }

    /** Flushes any buffered lines to disk; safe to call from any thread. */
    fun flush() {
        synchronized(writeLock) {
            val writer = out ?: return
            if (unflushedBytes > 0L) {
                runCatching { writer.flush() }
                unflushedBytes = 0L
                lastFlushMs = clockMs()
            }
        }
    }

    private fun closeWriterLocked() {
        runCatching { out?.close() }
        out = null
        unflushedBytes = 0L
    }

    /** Day files, oldest first. */
    fun files(): List<File> {
        flush()
        return dir.listFiles { f -> f.name.endsWith(".log") }.orEmpty().sortedBy { it.name }
    }

    /** The last [count] lines, from the newest day files back. */
    fun tail(count: Int): List<String> {
        flush()
        val lines = ArrayDeque<String>()
        for (file in files().asReversed()) {
            lines.addAll(0, file.readLines().takeLast(count - lines.size))
            if (lines.size >= count) break
        }
        return lines
    }

    /** Lines from [from] to [to] (both inclusive); continuation lines without a time stay with the line above. */
    fun excerpt(from: LocalDateTime, to: LocalDateTime): String {
        flush()
        return buildString {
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
    }

    companion object {
        const val KEEP_DAYS = 7L
        const val MAX_DAY_BYTES = 8L * 1024 * 1024
        internal const val FLUSH_BYTES = 16L * 1024
        internal const val FLUSH_INTERVAL_MS = 500L
        private const val BUFFER_SIZE = 32 * 1024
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

        /** Cheap zero-allocation check for a `yyyy-MM-dd HH:mm:ss.SSS` prefix. */
        internal fun hasTimestampShape(line: String): Boolean {
            if (line.length < 23) return false
            if (line[4] != '-' || line[7] != '-' || line[10] != ' ' || line[13] != ':' || line[16] != ':' || line[19] != '.') {
                return false
            }
            return line[0].isAsciiDigit() && line[1].isAsciiDigit() && line[2].isAsciiDigit() && line[3].isAsciiDigit() &&
                line[5].isAsciiDigit() && line[6].isAsciiDigit() &&
                line[8].isAsciiDigit() && line[9].isAsciiDigit() &&
                line[11].isAsciiDigit() && line[12].isAsciiDigit() &&
                line[14].isAsciiDigit() && line[15].isAsciiDigit() &&
                line[17].isAsciiDigit() && line[18].isAsciiDigit() &&
                line[20].isAsciiDigit() && line[21].isAsciiDigit() && line[22].isAsciiDigit()
        }

        private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

        /** The time of a `logcat -v threadtime -v year` line, null for anything else (e.g. „--------- beginning of main“). */
        fun timeOf(line: String): LocalDateTime? =
            // Cheap shape check first: stack trace lines would each throw in parse.
            if (!hasTimestampShape(line)) {
                null
            } else {
                runCatching { LocalDateTime.parse(line.substring(0, 23), LINE_TIME) }.getOrNull()
            }

        private fun File.appendingWriter() =
            BufferedWriter(OutputStreamWriter(FileOutputStream(this, true), Charsets.UTF_8), BUFFER_SIZE)
    }
}

private var processLog: AppLog? = null

/** The one [AppLog] of this process, in the app's files under `protokoll`. */
@Synchronized
fun appLog(context: Context): AppLog =
    processLog ?: AppLog(File(context.applicationContext.filesDir, "protokoll")).also { processLog = it }
