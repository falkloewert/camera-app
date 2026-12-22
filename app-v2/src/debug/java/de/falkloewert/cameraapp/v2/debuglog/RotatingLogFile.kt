package de.falkloewert.cameraapp.v2.debuglog

import de.falkloewert.cameraapp.v2.BufferedLogWriter
import de.falkloewert.cameraapp.v2.logUtf8Length
import de.falkloewert.cameraapp.v2.logWriter
import java.io.File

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
    private var writer: BufferedLogWriter? = null
    private var size = 0L

    @Synchronized
    fun append(line: String) {
        if (writer == null) size = file.length()
        if (size >= maxBytes) {
            val previous = writer
            writer = null
            previous?.close()
            // If rotation fails, preserve the full log and try again on the next line.
            if (!file.renameTo(File(dir, "$name.1"))) return
            size = 0L
        }
        val out = writer ?: open()
        val bytes = utf8Length(line) + 1L
        out.append(line, bytes)
        size += bytes
    }

    /** Flushes any buffered lines to disk immediately (e.g. before crash exit). */
    @Synchronized
    fun flush() {
        writer?.flush()
    }

    private fun open(): BufferedLogWriter {
        dir.mkdirs()
        return BufferedLogWriter(file.logWriter(), flushBytes, flushIntervalMs, clockMs).also { writer = it }
    }

    companion object {
        internal const val DEFAULT_FLUSH_BYTES = 16L * 1024
        internal const val DEFAULT_FLUSH_INTERVAL_MS = 500L

        internal fun utf8Length(s: String): Long = logUtf8Length(s)
    }
}
