package de.falkloewert.cameraapp.scan

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.BaseColumns._ID
import android.os.Environment
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class SavedScan(val uri: Uri, val date: Long)

/** Keep scans on the phone even after the PR test app is removed. Never publish partial files. */
internal class ScanStore(private val resolver: ContentResolver) {
    private val collection = Downloads.EXTERNAL_CONTENT_URI
    private val folder = "${Environment.DIRECTORY_DOWNLOADS}/Room scans/"

    fun save(points: List<Point>, model: Model? = null, stamp: String = newStamp()): SavedScan {
        require(points.isNotEmpty())
        val values = ContentValues().apply {
            put(DISPLAY_NAME, "Room-$stamp.ply")
            put(RELATIVE_PATH, folder)
            put(MIME_TYPE, "application/octet-stream")
            put(IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { PointCloudFile.write(it, points, model) }
            check(resolver.update(uri, ContentValues().apply { put(IS_PENDING, 0) }, null, null) == 1)
            return SavedScan(uri, System.currentTimeMillis())
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun list(): List<SavedScan> = buildList {
        val columns = arrayOf(_ID, DATE_ADDED)
        val selection = "$RELATIVE_PATH = ? AND $DISPLAY_NAME LIKE ? AND $IS_PENDING = 0"
        checkNotNull(resolver.query(collection, columns, selection, arrayOf(folder, "Room-%.ply"), "$_ID DESC")).use {
            while (it.moveToNext()) {
                add(SavedScan(ContentUris.withAppendedId(collection, it.getLong(0)), it.getLong(1) * 1000))
            }
        }
    }

    fun load(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use(PointCloudFile::read)
    fun scene(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use { PointCloudFile.scene(it) }
    fun delete(scan: SavedScan) = check(resolver.delete(scan.uri, null, null) == 1)

    companion object {
        fun newStamp(): String =
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT))
    }
}
