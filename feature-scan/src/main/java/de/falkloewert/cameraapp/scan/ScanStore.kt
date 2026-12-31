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
    val model: Uri? = null,
    val photos: Int = 0,
    val quality: Preset? = null,
) {
    val date: Long get() = LocalDateTime.parse(stamp, STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
private val STAMP_TEXT = Regex("\\d{8}-\\d{6}-\\d{3}")
// Legacy compatibility read path (#468/#472): older files and captures use the "Room-" prefix.
// New files are always written with the "Scan-" prefix.
private val FILE_NAME = Regex("(?:Scan|Room)-(${STAMP_TEXT.pattern})(?:(-3d)(?:-(FULL|MEDIUM|MAXIMUM))?)?\\.ply")

/** The gallery indexes private files only. Share grants access to one finished PLY at a time. */
internal class ScanStore(private val files: File) {
    private val folder = File(files, "scans")

    fun photos(stamp: String) = captureDir(files, stamp)

    fun save(points: List<Point>, stamp: String = newStamp()): SavedScan {
        require(points.isNotEmpty())
        publish("Scan-$stamp.ply") { PointCloudFile.write(it, points) }
        return checkNotNull(find(stamp))
    }

    /** Replaces an earlier 3D file of this scan once the new one is completely written. */
    fun saveSplats(stamp: String, file: File, quality: Preset? = null) {
        val name = "Scan-$stamp-3d${quality?.let { "-$it" }.orEmpty()}.ply"
        publish(name) { out ->
            file.inputStream().use { it.copyTo(out, 1 shl 18) }
        }
        results(stamp).filter { it.name != name }.forEach { it.delete() }
    }

    private fun results(stamp: String) = folder.listFiles().orEmpty().filter {
        // Legacy compatibility read path (#468/#472): also find results saved as "Room-<stamp>-3d".
        it.name.startsWith("Scan-$stamp-3d") || it.name.startsWith("Room-$stamp-3d")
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
            val stamp = when {
                dir.name.startsWith("Scan-") -> dir.name.removePrefix("Scan-")
                // Legacy compatibility read path (#468/#472): older capture folders use "Room-".
                dir.name.startsWith("Room-") -> dir.name.removePrefix("Room-")
                else -> ""
            }
            if (STAMP_TEXT.matches(stamp) && File(dir, "transforms.json").exists()) {
                scans[stamp] = SavedScan(stamp, photos = File(dir, "images").list().orEmpty().size)
            }
        }
        // Oldest first: after an interrupted replacement the newer 3D file wins.
        folder.listFiles().orEmpty().sortedBy { it.lastModified() }.forEach { file ->
            val (stamp, kind, preset) = FILE_NAME.matchEntire(file.name)?.destructured ?: return@forEach
            val scan = scans[stamp] ?: SavedScan(stamp)
            val uri = Uri.fromFile(file)
            scans[stamp] = if (kind == "-3d") scan.copy(model = uri, quality = Preset.entries.find { it.name == preset })
                else scan.copy(cloud = uri)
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
        (results(scan.stamp) + listOfNotNull(scan.cloud).map { File(checkNotNull(it.path)) }).forEach { check(it.delete()) }
        check(find(scan.stamp) == null)
    }

    companion object {
        fun newStamp(): String = LocalDateTime.now().format(STAMP)

        /**
         * Finds the capture folder of a scan. Legacy compatibility read path (#468/#472): also finds
         * one saved under the older "Room-" prefix.
         */
        fun captureDir(files: File, stamp: String): File {
            val current = File(files, "captures/Scan-$stamp")
            if (current.exists()) return current
            val legacy = File(files, "captures/Room-$stamp")
            return if (legacy.exists()) legacy else current
        }
    }
}
