package de.falkloewert.cameraapp.v2.debuglog

import java.io.File
import java.io.FileOutputStream
import java.io.Writer

/**
 * An append-only log file that keeps at most two parts: once [name] reaches [maxBytes] it becomes `[name].1`
 * (replacing the older part) and a new [name] starts. Survives app restarts, unlike the shared logcat ring.
 */
class RotatingLogFile(private val dir: File, private val maxBytes: Long, private val name: String = "app.log") {
    val file: File get() = File(dir, name)

    // Kept open: logcat delivers hundreds of lines a second while the camera runs.
    private var writer: Writer? = null
    private var size = 0L

    @Synchronized
    fun append(line: String) {
        val out = writer ?: open()
        if (size >= maxBytes) {
            out.close()
            writer = null
            val old = File(dir, "$name.1")
            old.delete()
            file.renameTo(old)
            return append(line)
        }
        val text = line + "\n"
        out.write(text)
        out.flush()
        size += text.toByteArray().size
    }

    private fun open(): Writer {
        dir.mkdirs()
        size = file.length()
        return FileOutputStream(file, true).bufferedWriter().also { writer = it }
    }
}
