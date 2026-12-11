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
import kotlinx.coroutines.withContext
import java.io.File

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
    private var own: Uri? = null

    /** Where the file picker opens: the backup's folder. */
    val pickerStart: Uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:" + dir.trimEnd('/'))

    override suspend fun write(text: String) = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val uri = own ?: findOwn() ?: resolver.insert(
            collection,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FilmchenBackup.FILE_NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            },
        ) ?: error("backup not created")
        own = uri
        // ponytail: "wt" truncates first, a crash mid-write leaves a cut-off backup (decode then refuses it); the
        // app's files stay intact. Write a second file in turn if that ever costs a backup.
        try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("backup not opened")
        } catch (e: Exception) {
            own = null // deleted from outside meanwhile: look for it or create it again next time
            throw e
        }
    }

    override suspend fun earlierMayExist(): Boolean = withContext(Dispatchers.IO) {
        // Folders stay visible to every app, files of others do not.
        File(Environment.getExternalStorageDirectory(), dir).isDirectory
    }

    override suspend fun read(uri: String): String? = withContext(Dispatchers.IO) {
        try {
            appContext.contentResolver.openInputStream(uri.toUri())?.use { it.readBytes().decodeToString() }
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
