package de.falkloewert.cameraapp.v2.debuglog

import java.io.File

/**
 * An append-only log file that keeps at most two parts: once [name] reaches [maxBytes] it becomes `[name].1`
 * (replacing the older part) and a new [name] starts. Survives app restarts, unlike the shared logcat ring.
 */
class RotatingLogFile(private val dir: File, private val maxBytes: Long, private val name: String = "app.log") {
    val file: File get() = File(dir, name)

    @Synchronized
    fun append(line: String) {
        dir.mkdirs()
        val current = file
        if (current.length() >= maxBytes) {
            val old = File(dir, "$name.1")
            old.delete()
            current.renameTo(old)
        }
        current.appendText(line + "\n")
    }
}
