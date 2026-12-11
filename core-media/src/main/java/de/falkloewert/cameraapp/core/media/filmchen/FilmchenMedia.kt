package de.falkloewert.cameraapp.core.media.filmchen

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android side: MediaStore access for Filmchen clips. */
interface FilmchenMedia {
    suspend fun scan(): List<ScannedClip>

    /** Moves the clips into (true) or out of (false) the system trash; returns how many succeeded. */
    suspend fun setTrashed(uris: List<String>, trashed: Boolean): Int

    /**
     * Moves the own recording at [uri] from its Filmchen folder into the normal album ([photo]: Pictures, else Movies),
     * same URI, no copy; a name taken there gets "(2)". False if it did not work (not our file, gone).
     */
    suspend fun moveToAlbum(uri: String, photo: Boolean): Boolean

    /** Gives back the persisted read grants of imported gallery videos and photos. */
    suspend fun releaseAccess(uris: List<String>) = Unit
}

/** [videoAlbum] e.g. "Movies/Falks Kamera", [photoAlbum] e.g. "Pictures/Falks Kamera" (already sanitized). */
class MediaStoreFilmchenMedia(context: Context, videoAlbum: String, photoAlbum: String) : FilmchenMedia {
    private val appContext = context.applicationContext
    private val videoDir = videoAlbum.trimEnd('/') + "/"
    private val photoDir = photoAlbum.trimEnd('/') + "/"
    private val videoPrefix = prefixOf(videoAlbum)
    private val photoPrefix = prefixOf(photoAlbum)

    /** Videos and photos of the same folder name belong to the same Filmchen. */
    override suspend fun scan(): List<ScannedClip> = withContext(Dispatchers.IO) {
        scan(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoPrefix, photo = false) +
            scan(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoPrefix, photo = true)
    }

    private fun scan(collection: Uri, prefix: String, photo: Boolean): List<ScannedClip> {
        // DURATION is a column of the video table only.
        val projection = listOfNotNull(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.Video.Media.DURATION.takeUnless { photo },
        ).toTypedArray()
        val result = ArrayList<ScannedClip>()
        val cursor = appContext.contentResolver.query(
            collection,
            projection,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$prefix%"),
            null,
        ) ?: return result
        cursor.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val pathCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val addedCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val durCol = if (photo) -1 else it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            while (it.moveToNext()) {
                // LIKE treats "_" and "%" in the album name as wildcards, so check the prefix again; only direct
                // subfolders "<prefix><folder>/" count.
                val path = it.getString(pathCol) ?: continue
                if (!path.startsWith(prefix)) continue
                val folder = path.removePrefix(prefix).removeSuffix("/")
                if (folder.isEmpty() || '/' in folder) continue
                val uri = ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                val duration = when {
                    photo -> 0L
                    it.isNull(durCol) -> probeDuration(uri)
                    else -> it.getLong(durCol).takeIf { d -> d > 0 } ?: probeDuration(uri)
                }
                result += ScannedClip(uri, folder, it.getLong(addedCol) * 1000, duration, photo)
            }
        }
        return result
    }

    override suspend fun setTrashed(uris: List<String>, trashed: Boolean): Int = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        // Trashed rows are hidden from updates unless asked for, needed to restore.
        val extras = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        uris.count { uri ->
            try {
                appContext.contentResolver.update(uri.toUri(), values, extras) > 0
            } catch (_: SecurityException) {
                false // not our file any more (e.g. after a reinstall)
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: UnsupportedOperationException) {
                false // not a MediaStore item (e.g. a photo picker URI)
            }
        }
    }

    override suspend fun moveToAlbum(uri: String, photo: Boolean): Boolean = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val dir = if (photo) photoDir else videoDir
        val collection = if (photo) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        try {
            val item = uri.toUri()
            val name = resolver.query(item, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: return@withContext false
            val taken = HashSet<String>()
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(dir),
                null,
            )?.use { while (it.moveToNext()) it.getString(0)?.let(taken::add) }
            val free = FilmchenNaming.freeFileName(name, taken)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                if (free != name) put(MediaStore.MediaColumns.DISPLAY_NAME, free)
            }
            resolver.update(item, values, null, null) > 0
        } catch (_: SecurityException) {
            false // not our file any more (e.g. after a reinstall)
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false // the media store refused the new place
        } catch (_: UnsupportedOperationException) {
            false // not a MediaStore item
        }
    }

    override suspend fun releaseAccess(uris: List<String>) = withContext(Dispatchers.IO) {
        uris.forEach { uri ->
            try {
                appContext.contentResolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // no grant (any more)
            }
        }
    }

    private fun prefixOf(album: String) = album.trimEnd('/') + "/" + FilmchenNaming.ROOT + "/"

    private fun probeDuration(uri: String): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri.toUri())
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            retriever.release()
        }
    }
}
