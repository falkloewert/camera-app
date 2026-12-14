package de.falkloewert.cameraapp.core.media.filmchen

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Where the [FilmchenBackup] lies in the shared storage. */
interface FilmchenBackupFile {
    /** Writes this install's backup (creating it the first time). */
    suspend fun write(text: String)

    /**
     * A backup from before may lie there: the folder exists. Asked once when the app's files are new, after a
     * reinstall (the old file belongs to nobody) or after its data was cleared (the file is still its own).
     */
    suspend fun earlierMayExist(): Boolean

    /** The file the user picked; null if it cannot be read. */
    suspend fun read(uri: String): String?

    /** Removes the picked old backup once its content is taken over. */
    suspend fun delete(uri: String): Boolean
}

/**
 * [FilmchenBackup.FILE_NAME] in [documentsAlbum] (e.g. "Documents/Falks Kamera") through the media store: an own
 * file needs no permission. After a reinstall the old one belongs to nobody, the media store hides it and a new
 * one gets a number ("Filmchen-Sicherung (1).json"); only the system's file picker opens the old one ([pickerStart]).
 */
class MediaStoreFilmchenBackupFile(context: Context, documentsAlbum: String) : FilmchenBackupFile {
    private val appContext = context.applicationContext
    private val dir = documentsAlbum.trimEnd('/') + "/"
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    @Volatile
    private var own: Uri? = null
    private val writeMutex = Mutex()

    /** Where the file picker opens: the backup's folder. */
    val pickerStart: Uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:" + dir.trimEnd('/'))

    override suspend fun write(text: String) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            val resolver = appContext.contentResolver
            val bytes = text.toByteArray()
            val cached = own
            val uri = cached ?: findOwn() ?: createOwn(resolver)
            own = uri
            try {
                writeToUri(resolver, uri, bytes)
            } catch (e: Exception) {
                own = null
                // If the cached URI was deleted externally, recreate immediately instead of losing this backup.
                if (cached != null) {
                    val fresh = findOwn() ?: createOwn(resolver)
                    own = fresh
                    try {
                        writeToUri(resolver, fresh, bytes)
                        return@withContext
                    } catch (retryError: Exception) {
                        own = null
                        throw retryError
                    }
                }
                throw e
            }
        }
    }

    private fun createOwn(resolver: android.content.ContentResolver): Uri = resolver.insert(
        collection,
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, FilmchenBackup.FILE_NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
        },
    ) ?: error("backup not created")

    private fun writeToUri(resolver: android.content.ContentResolver, uri: Uri, bytes: ByteArray) {
        overwriteKeepingOld(
            bytes,
            usableBytes = Environment.getExternalStorageDirectory().usableSpace,
            readOld = { resolver.openInputStream(uri)?.use { readBoundedBytes(it) } },
            open = { resolver.openOutputStream(uri, "wt") },
        )
    }

    override suspend fun earlierMayExist(): Boolean = withContext(Dispatchers.IO) {
        // Folders stay visible to every app, files of others do not.
        File(Environment.getExternalStorageDirectory(), dir).isDirectory
    }

    override suspend fun read(uri: String): String? = withContext(Dispatchers.IO) {
        try {
            appContext.contentResolver.openInputStream(uri.toUri())?.use { readBoundedText(it) }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun delete(uri: String): Boolean = withContext(Dispatchers.IO) {
        try {
            DocumentsContract.deleteDocument(appContext.contentResolver, uri.toUri())
        } catch (_: Exception) {
            false
        }
    }

    /** This install's backup: the media store lists only own files without a permission for them. */
    private fun findOwn(): Uri? {
        val cursor = appContext.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(dir, FilmchenBackup.FILE_NAME.removeSuffix(".json") + "%.json"),
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        ) ?: return null
        return cursor.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val ownerCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
            while (it.moveToNext()) {
                // With a media permission the old one may show up too: only ours counts.
                if (it.getString(ownerCol) == appContext.packageName) return@use ContentUris.withAppendedId(collection, it.getLong(idCol))
            }
            null
        }
    }

    private companion object {
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        const val MIME = "application/json"
    }
}

/**
 * Overwrites a file the media store only lets us truncate-and-write ("wt"): that empties it first, so a full disk
 * (checked before: [usableBytes] must hold [bytes]) or a failing write must not leave the old backup empty. If writing
 * fails anyway, the old content ([readOld]) is written back before the failure goes on.
 * ponytail: a process death between truncate and the end of the write still leaves a cut-off file (decode refuses it,
 * the app's own manifests stay); a second file swapped in by rename would need MediaStore renames, untested on devices.
 */
internal fun overwriteKeepingOld(
    bytes: ByteArray,
    usableBytes: Long,
    readOld: () -> ByteArray?,
    open: () -> OutputStream?,
) {
    if (usableBytes < bytes.size) throw IOException("not enough space for the backup")
    val old = try {
        readOld()
    } catch (_: Exception) {
        null
    }
    try {
        (open() ?: error("backup not opened")).use { it.write(bytes) }
    } catch (e: Exception) {
        if (old != null && old.isNotEmpty()) runCatching { open()?.use { it.write(old) } }
        throw e
    }
}

/** Max size accepted when reading a user-picked SAF file (any MIME type): avoids OOM if a video is picked by mistake. */
internal const val MAX_BACKUP_BYTES = 10 * 1024 * 1024

internal fun readBoundedBytes(stream: InputStream, maxBytes: Int = MAX_BACKUP_BYTES): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val n = stream.read(buf)
        if (n < 0) return out.toByteArray()
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
    }
}

internal fun readBoundedText(stream: InputStream, maxBytes: Int = MAX_BACKUP_BYTES): String? =
    readBoundedBytes(stream, maxBytes)?.decodeToString()
