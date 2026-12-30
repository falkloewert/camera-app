package de.falkloewert.cameraapp.scan

import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Whatever exists under one time stamp. Any part can be missing on older scans. */
internal data class SavedScan(
    val stamp: String,
    val cloud: Uri? = null,
    val room: Uri? = null,
    val photos: Int = 0,
) {
    val date: Long get() = LocalDateTime.parse(stamp, STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

}

private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
private val STAMP_TEXT = Regex("\\d{8}-\\d{6}-\\d{3}")
private val FILE_NAME = Regex("Room-(${STAMP_TEXT.pattern})(-3d)?\\.ply")

/** The gallery indexes private files only. Share grants access to one finished PLY at a time. */
internal class ScanStore(private val files: File) {
    private val folder = File(files, "scans")

    fun photos(stamp: String) = File(files, "captures/Room-$stamp")

    fun save(points: List<Point>, stamp: String = newStamp()): SavedScan {
        require(points.isNotEmpty())
        publish("Room-$stamp.ply") { PointCloudFile.write(it, points) }
        return checkNotNull(find(stamp))
    }

    /** Replaces an earlier 3D file of this scan once the new one is completely written. */
    fun saveSplats(stamp: String, file: File) {
        publish("Room-$stamp-3d.ply") { out ->
            file.inputStream().use { it.copyTo(out, 1 shl 18) }
        }
    }

    private fun publish(name: String, write: (OutputStream) -> Unit) {
        require(FILE_NAME.matches(name))
        folder.mkdirs()
        val part = File.createTempFile("saving-", ".tmp", folder)
        try {
            part.outputStream().buffered().use(write)
            check(part.renameTo(File(folder, name)))
        } finally {
            part.delete()
        }
    }

    fun find(stamp: String) = list().firstOrNull { it.stamp == stamp }

    /** Newest first. */
    fun list(): List<SavedScan> {
        val scans = HashMap<String, SavedScan>()
        File(files, "captures").listFiles().orEmpty().forEach { dir ->
            val stamp = dir.name.removePrefix("Room-")
            if (STAMP_TEXT.matches(stamp) && File(dir, "transforms.json").exists()) {
                scans[stamp] = SavedScan(stamp, photos = File(dir, "images").list().orEmpty().size)
            }
        }
        folder.listFiles().orEmpty().forEach { file ->
            val (stamp, kind) = FILE_NAME.matchEntire(file.name)?.destructured ?: return@forEach
            val scan = scans[stamp] ?: SavedScan(stamp)
            val uri = Uri.fromFile(file)
            scans[stamp] = if (kind == "-3d") scan.copy(room = uri) else scan.copy(cloud = uri)
        }
        return scans.values.sortedByDescending { it.stamp }
    }

    fun load(cloud: Uri) = open(cloud).use(PointCloudFile::read)
    fun open(uri: Uri): InputStream = File(checkNotNull(uri.path)).inputStream()

    /** Reads per-point coverage written at scan finish, or null for older/corrupt scans. */
    fun loadCoverage(stamp: String, expectedPoints: Int): ByteArray? {
        val file = File(photos(stamp), "coverage.bin")
        if (!file.isFile) return null
        return runCatching { file.inputStream().use { CoverageModel.readCoverageBin(it, expectedPoints) } }.getOrNull()
    }

    /** The point cloud goes last: if something fails, the scan is still listed and can be deleted again. */
    fun delete(scan: SavedScan) {
        val photos = photos(scan.stamp)
        check(!photos.exists() || photos.deleteRecursively())
        listOfNotNull(scan.room, scan.cloud).forEach { check(File(checkNotNull(it.path)).delete()) }
        check(find(scan.stamp) == null)
    }

    companion object {
        fun newStamp(): String = LocalDateTime.now().format(STAMP)
    }
}
