package de.falkloewert.cameraapp.core.media.filmchen

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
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

    /** Gives back the persisted read grants of imported gallery videos. */
    suspend fun releaseAccess(uris: List<String>) = Unit
}

/** [albumPath] e.g. "Movies/Falks Kamera" (already sanitized). */
class MediaStoreFilmchenMedia(context: Context, albumPath: String) : FilmchenMedia {
    private val appContext = context.applicationContext
    private val prefix = albumPath.trimEnd('/') + "/" + FilmchenNaming.ROOT + "/"

    override suspend fun scan(): List<ScannedClip> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
        )
        val result = ArrayList<ScannedClip>()
        val cursor = appContext.contentResolver.query(
            collection,
            projection,
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("$prefix%"),
            null,
        ) ?: return@withContext result
        cursor.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val pathCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
            val addedCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val durCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            while (it.moveToNext()) {
                // LIKE treats "_" and "%" in the album name as wildcards, so check the prefix again; only direct
                // subfolders "<prefix><folder>/" count.
                val path = it.getString(pathCol) ?: continue
                if (!path.startsWith(prefix)) continue
                val folder = path.removePrefix(prefix).removeSuffix("/")
                if (folder.isEmpty() || '/' in folder) continue
                val uri = ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                val duration = if (it.isNull(durCol)) 0L else it.getLong(durCol)
                result += ScannedClip(
                    uri = uri,
                    folder = folder,
                    dateAddedMs = it.getLong(addedCol) * 1000,
                    durationMs = if (duration > 0) duration else probeDuration(uri),
                )
            }
        }
        result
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

    override suspend fun releaseAccess(uris: List<String>) = withContext(Dispatchers.IO) {
        uris.forEach { uri ->
            try {
                appContext.contentResolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // no grant (any more)
            }
        }
    }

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
