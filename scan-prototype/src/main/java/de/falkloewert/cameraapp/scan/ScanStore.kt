package de.falkloewert.cameraapp.scan

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.BaseColumns._ID
import android.os.Environment
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Whatever exists under one time stamp. Any part can be missing, files in Downloads can be deleted elsewhere. */
internal data class SavedScan(
    val stamp: String,
    val cloud: Uri? = null,
    val model: Uri? = null,
    val preview: Uri? = null,
    val photos: Int = 0,
    val quality: Preset? = null,
) {
    val date: Long get() = LocalDateTime.parse(stamp, STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    /** The best 3D file there is. */
    val splats: Uri? get() = model ?: preview
}

private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
private val STAMP_TEXT = Regex("\\d{8}-\\d{6}-\\d{3}")
// The media store appends " (1)" when a file of that name is already there. Older scans used "Room-".
private val FILE_NAME = Regex("(?:Scan|Room)-(${STAMP_TEXT.pattern})(-3d|-preview)?(?:-(FULL|MEDIUM|MAXIMUM))?(?: \\(\\d+\\))?\\.ply")

/**
 * Point clouds and finished 3D files go to Downloads and stay after the PR test app is removed. The raw photos stay
 * in the app folder. Partial files are never published.
 */
internal class ScanStore(private val resolver: ContentResolver, private val files: File) {
    private val collection = Downloads.EXTERNAL_CONTENT_URI
    private val folder = "${Environment.DIRECTORY_DOWNLOADS}/3D scans/"
    private val legacyFolder = "${Environment.DIRECTORY_DOWNLOADS}/Room scans/"

    fun photos(stamp: String) = captureDir(files, stamp)

    fun save(points: List<Point>, stamp: String = newStamp()): SavedScan {
        require(points.isNotEmpty())
        publish("Scan-$stamp.ply") { PointCloudFile.write(it, points) }
        return checkNotNull(find(stamp))
    }

    /** Replaces an earlier 3D file of this scan once the new one is completely written. */
    fun saveSplats(stamp: String, file: File, preview: Boolean, quality: Preset? = null) {
        val old = find(stamp)
        val kind = if (preview) "preview" else quality?.let { "3d-${it.name}" } ?: "3d"
        publish("Scan-$stamp-$kind.ply", replaces = listOfNotNull(old?.model, old?.preview)) { out ->
            file.inputStream().use { it.copyTo(out, 1 shl 18) }
        }
    }

    private fun publish(name: String, replaces: List<Uri> = emptyList(), write: (OutputStream) -> Unit) {
        val values = ContentValues().apply {
            put(DISPLAY_NAME, name)
            put(RELATIVE_PATH, folder)
            put(MIME_TYPE, "application/octet-stream")
            put(IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use(write)
            check(resolver.update(uri, ContentValues().apply { put(IS_PENDING, 0) }, null, null) == 1)
            replaces.forEach { resolver.delete(it, null, null) }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun find(stamp: String) = list().firstOrNull { it.stamp == stamp }

    /** Newest first. */
    fun list(): List<SavedScan> {
        val scans = HashMap<String, SavedScan>()
        File(files, "captures").listFiles().orEmpty().forEach { dir ->
            val stamp = when {
                dir.name.startsWith("Scan-") -> dir.name.removePrefix("Scan-")
                dir.name.startsWith("Room-") -> dir.name.removePrefix("Room-")
                else -> ""
            }
            if (STAMP_TEXT.matches(stamp) && File(dir, "transforms.json").exists()) {
                scans[stamp] = SavedScan(stamp, photos = File(dir, "images").list().orEmpty().size)
            }
        }
        val selection = "(($RELATIVE_PATH = ? AND $DISPLAY_NAME LIKE ?) OR ($RELATIVE_PATH = ? AND $DISPLAY_NAME LIKE ?)) AND $IS_PENDING = 0"
        val args = arrayOf(folder, "Scan-%.ply", legacyFolder, "Room-%.ply")
        checkNotNull(resolver.query(collection, arrayOf(_ID, DISPLAY_NAME), selection, args, "$_ID ASC")).use {
            while (it.moveToNext()) {
                val (stamp, kind, preset) = FILE_NAME.matchEntire(it.getString(1))?.destructured ?: continue
                val uri = ContentUris.withAppendedId(collection, it.getLong(0))
                val scan = scans[stamp] ?: SavedScan(stamp)
                scans[stamp] = when (kind) {
                    "-3d" -> scan.copy(model = uri, quality = Preset.entries.find { it.name == preset })
                    "-preview" -> scan.copy(preview = uri)
                    else -> scan.copy(cloud = uri)
                }
            }
        }
        return scans.values.sortedByDescending { it.stamp }
    }

    fun load(cloud: Uri) = open(cloud).use(PointCloudFile::read)
    fun open(uri: Uri): InputStream = checkNotNull(resolver.openInputStream(uri))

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
        listOfNotNull(scan.model, scan.preview, scan.cloud).forEach { resolver.delete(it, null, null) }
        check(find(scan.stamp) == null)
    }

    companion object {
        fun newStamp(): String = LocalDateTime.now().format(STAMP)

        /** Finds the capture folder of a scan, also one saved under the older "Room-" prefix. */
        fun captureDir(files: File, stamp: String): File {
            val current = File(files, "captures/Scan-$stamp")
            if (current.exists()) return current
            val legacy = File(files, "captures/Room-$stamp")
            return if (legacy.exists()) legacy else current
        }
    }
}
