package de.falkloewert.cameraapp.v2.sweep

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One stored sweep: its folder, start time, number of kept full photos and its finished preview picture. */
internal data class SweepEntry(
    val dir: File,
    val stampMs: Long,
    val photos: Int,
    val result: File?,
    val full: File?,
) {
    /** The full-resolution rebuild when one exists, otherwise the live preview picture. */
    val picture: File? get() = full ?: result
}

/** Stored sweeps from oldest to newest. A sweep without a finished picture is listed too, so nothing is hidden. */
internal fun loadSweeps(filesDir: File): List<SweepEntry> {
    val root = File(filesDir, "sweeps")
    return root.listFiles().orEmpty()
        .filter { it.isDirectory && it.name.isNotEmpty() && it.name.all { c -> c in '0'..'9' } }
        .map { dir ->
            val files = dir.listFiles().orEmpty()
            SweepEntry(
                dir = dir,
                stampMs = dir.name.toLongOrNull() ?: 0L,
                photos = files.count { it.isFile && PhotoName.matches(it.name) },
                result = File(dir, "result.jpg").takeIf { it.isFile },
                full = File(dir, "result-full.jpg").takeIf { it.isFile },
            )
        }
        .sortedBy { it.stampMs }
}

internal fun sweepTime(stampMs: Long): String =
    TimeFormat.format(Instant.ofEpochMilli(stampMs).atZone(ZoneId.systemDefault()))

internal fun sweepPhotos(count: Int): String = if (count == 1) "1 photo" else "$count photos"

private val PhotoName = Regex("\\d{4}\\.jpg")
private val TimeFormat = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss", Locale.US)
