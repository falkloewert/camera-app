package de.falkloewert.cameraapp.v2.debuglog

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer

/**
 * An append-only log file that keeps at most two parts: once [name] reaches [maxBytes] it becomes `[name].1`
 * (replacing the older part) and a new [name] starts. Survives app restarts, unlike the shared logcat ring.
 */
class RotatingLogFile(
    private val dir: File,
    private val maxBytes: Long,
    private val name: String = "app.log",
    private val flushBytes: Long = DEFAULT_FLUSH_BYTES,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    val file: File get() = File(dir, name)

    // Kept open: logcat delivers hundreds of lines a second while the camera runs.
    private var writer: Writer? = null
    private var size = 0L
    private var unflushedBytes = 0L
    private var lastFlushMs = 0L

    @Synchronized
    fun append(line: String) {
        val out = writer ?: open()
        if (size >= maxBytes) {
            out.close()
            writer = null
            unflushedBytes = 0L
            val old = File(dir, "$name.1")
            old.delete()
            file.renameTo(old)
            return append(line)
        }
        out.write(line)
        out.write('\n'.code)
        val bytes = utf8Length(line) + 1L
        size += bytes
        unflushedBytes += bytes
        val now = clockMs()
        if (unflushedBytes >= flushBytes || now - lastFlushMs >= flushIntervalMs) {
            out.flush()
            unflushedBytes = 0L
            lastFlushMs = now
        }
    }

    /** Flushes any buffered lines to disk immediately (e.g. before crash exit). */
    @Synchronized
    fun flush() {
        val out = writer ?: return
        if (unflushedBytes > 0L) {
            out.flush()
            unflushedBytes = 0L
            lastFlushMs = clockMs()
        }
    }

    private fun open(): Writer {
        dir.mkdirs()
        size = file.length()
        unflushedBytes = 0L
        lastFlushMs = clockMs()
        return BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8), BUFFER_SIZE)
            .also { writer = it }
    }

    companion object {
        internal const val DEFAULT_FLUSH_BYTES = 16L * 1024
        internal const val DEFAULT_FLUSH_INTERVAL_MS = 500L
        private const val BUFFER_SIZE = 32 * 1024

        /** Exact UTF-8 byte length of [s] without allocating a byte array. */
        internal fun utf8Length(s: String): Long {
            var bytes = 0L
            var i = 0
            val len = s.length
            while (i < len) {
                val c = s[i].code
                when {
                    c < 0x80 -> bytes += 1
                    c < 0x800 -> bytes += 2
                    c in 0xD800..0xDBFF && i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF -> {
                        bytes += 4
                        i++
                    }
                    else -> bytes += 3
                }
                i++
            }
            return bytes
        }
    }
}
