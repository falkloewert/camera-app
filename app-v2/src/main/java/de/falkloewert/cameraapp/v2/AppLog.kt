package de.falkloewert.cameraapp.v2

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.Writer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
    private var out: BufferedLogWriter? = null
    private var written = 0L
    private var last: String? = null
    private var linesAtLast = 0

    /** logcat -T is inclusive. Skip only the already seen prefix, even at a shared millisecond. */
    internal class Replay(val since: String, private var remaining: Int) {
        fun skip(stamp: String): Boolean {
            if (remaining == 0) return false
            if (stamp < since) return true
            if (stamp == since) {
                remaining--
                return true
            }
            remaining = 0
            return false
        }
    }

    internal fun replay(): Replay? = synchronized(writeLock) { last?.let { Replay(it, linesAtLast) } }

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
                val replay = replay()
                val since = replay?.let { listOf("-T", it.since) }.orEmpty()
                val command = listOf("logcat", "-v", "threadtime", "-v", "year", "--pid=${android.os.Process.myPid()}") + since
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    appendLine(line, replay)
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
    internal fun appendLine(line: String, replay: Replay? = null, today: () -> LocalDate = LocalDate::now) {
        synchronized(writeLock) {
            val currentDay = day
            val lineDay = when {
                !hasTimestampShape(line) -> null
                currentDay != null && line.startsWith(currentDay) -> currentDay
                else -> runCatching { LocalDate.parse(line.substring(0, 10)) }.getOrNull()?.toString()
            }
            val stamp = if (lineDay != null) line.substring(0, 23) else null
            if (stamp != null && replay?.skip(stamp) == true) return
            val targetDay = lineDay ?: currentDay ?: today().toString()
            if (targetDay != currentDay || out == null) {
                val previous = out
                out = null
                previous?.close()
                dir.mkdirs()
                val file = File(dir, "$targetDay.log")
                written = file.length()
                out = BufferedLogWriter(file.logWriter(), flushBytes, flushIntervalMs, clockMs)
                day = targetDay
                prune(dir, LocalDate.parse(targetDay))
            }
            // Never split a UTF-8 line at the day limit. Still advance the reconnect cursor when full.
            if (written < MAX_DAY_BYTES) {
                val bytes = logUtf8Length(line) + 1L
                if (bytes <= MAX_DAY_BYTES - written) {
                    checkNotNull(out).append(line, bytes)
                    written += bytes
                }
            }
            if (stamp != null) {
                linesAtLast = if (stamp == last) linesAtLast + 1 else 1
                last = stamp
            }
        }
    }

    /** Flushes any buffered lines to disk; safe to call from any thread. */
    fun flush() {
        synchronized(writeLock) { out?.flush() }
    }

    /** The process owns the write even if the activity is destroyed immediately after onStop. */
    fun flushAsync() {
        logExecutor.execute(::flush)
    }

    /** Day files, oldest first. */
    fun files(): List<File> {
        flush()
        return dir.listFiles { f -> f.name.endsWith(".log") && f.isFile }.orEmpty().sortedBy { it.name }
    }

    /** The last [count] lines, from the newest day files back. */
    fun tail(count: Int): List<String> {
        val lines = ArrayDeque<String>()
        for (file in files().asReversed()) {
            try {
                lines.addAll(0, file.readLines().takeLast(count - lines.size))
            } catch (_: IOException) {
                continue // Day rollover can prune a file after files() returns.
            }
            if (lines.size >= count) break
        }
        return lines
    }

    /** Lines from [from] to [to] (both inclusive); continuation lines without a time stay with the line above. */
    fun excerpt(from: LocalDateTime, to: LocalDateTime): String {
        return buildString {
            var inside = false
            for (file in files()) {
                val day = runCatching { LocalDate.parse(file.nameWithoutExtension) }.getOrNull() ?: continue
                if (day < from.toLocalDate() || day > to.toLocalDate()) continue
                try {
                    file.forEachLine { line ->
                        val time = timeOf(line)
                        if (time != null) inside = time in from..to
                        if (inside) append(line).append('\n')
                    }
                } catch (_: IOException) {
                    inside = false // A pruned file may have contained the end of the excerpt.
                }
            }
        }
    }

    companion object {
        const val KEEP_DAYS = 7L
        const val MAX_DAY_BYTES = 8L * 1024 * 1024
        internal const val FLUSH_BYTES = 16L * 1024
        internal const val FLUSH_INTERVAL_MS = 500L
        private const val TAG = "AppLog"
        private const val RESTART_MS = 5_000L
        private val LINE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS").withResolverStyle(ResolverStyle.STRICT)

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
                line[20].isAsciiDigit() && line[21].isAsciiDigit() && line[22].isAsciiDigit() &&
                line.twoDigits(5) in 1..12 && line.twoDigits(8) in 1..31 &&
                line.twoDigits(11) < 24 && line.twoDigits(14) < 60 && line.twoDigits(17) < 60
        }

        private fun String.twoDigits(i: Int) = (this[i] - '0') * 10 + (this[i + 1] - '0')

        private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

        /** The time of a `logcat -v threadtime -v year` line, null for anything else (e.g. „--------- beginning of main“). */
        fun timeOf(line: String): LocalDateTime? =
            // Cheap shape check first: stack trace lines would each throw in parse.
            if (!hasTimestampShape(line)) {
                null
            } else {
                runCatching { LocalDateTime.parse(line.substring(0, 23), LINE_TIME) }.getOrNull()
            }
    }
}

private var processLog: AppLog? = null

/** The one [AppLog] of this process, in the app's files under `protokoll`. */
@Synchronized
fun appLog(context: Context): AppLog =
    processLog ?: AppLog(File(context.applicationContext.filesDir, "protokoll")).also { processLog = it }

private val logExecutor = ScheduledThreadPoolExecutor(1) { task ->
    Thread(task, "LogFlush").apply { isDaemon = true }
}.apply { removeOnCancelPolicy = true }

internal fun File.logWriter(): Writer =
    BufferedWriter(OutputStreamWriter(FileOutputStream(this, true), Charsets.UTF_8), 32 * 1024)

/** Shared by the daily and debug logs. A burst owns one deadline, never extended by later lines. */
internal class BufferedLogWriter(
    private val out: Writer,
    private val flushBytes: Long,
    private val flushIntervalMs: Long,
    private val clockMs: () -> Long,
) {
    private var pendingBytes = 0L
    private var lastFlushMs = clockMs()
    private var deadline: ScheduledFuture<*>? = null

    @Synchronized
    fun append(line: String, bytes: Long) {
        out.write(line)
        out.write('\n'.code)
        pendingBytes += bytes
        if (pendingBytes >= flushBytes || clockMs() - lastFlushMs >= flushIntervalMs) flush()
        if (pendingBytes > 0 && deadline == null) {
            deadline = logExecutor.schedule({
                synchronized(this) {
                    deadline = null
                    flush()
                }
            }, flushIntervalMs, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    fun flush() {
        if (pendingBytes == 0L) return
        try {
            out.flush()
        } catch (_: IOException) {
            return // Keep the dirty count so the next flush or append can retry.
        }
        pendingBytes = 0L
        lastFlushMs = clockMs()
        deadline?.cancel(false)
        deadline = null
    }

    @Synchronized
    fun close() {
        deadline?.cancel(false)
        deadline = null
        out.close()
        pendingBytes = 0L
    }
}

/** UTF-8 length including the encoder's single-byte replacement for unpaired surrogates. */
internal fun logUtf8Length(line: String): Long {
    var bytes = 0L
    var i = 0
    while (i < line.length) {
        val c = line[i++]
        bytes += when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            !c.isSurrogate() -> 3
            c.isHighSurrogate() && i < line.length && line[i].isLowSurrogate() -> {
                i++
                4
            }
            else -> 1
        }
    }
    return bytes
}
