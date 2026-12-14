package de.falkloewert.cameraapp.core.media.filmchen

import android.Manifest
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android side: MediaStore access for Filmchen clips. */
interface FilmchenMedia {
    suspend fun scan(): List<ScannedClip>

    /**
     * The clips lying in the folder of [folder] right now, also those in the system trash (which [scan] does not
     * list), each with its URI only: the Filmchen's own recordings among them are the ones delete and restore may touch.
     * Throws when the media store does not answer: an empty answer would let restore leave the clips in the trash.
     */
    suspend fun clipsIn(folder: String): Set<String>

    /**
     * Moves the clips into (true) or out of (false) the system trash; returns the ones that moved. Clips of an earlier
     * install (not ours any more) need the user's "Allow" ([MediaConsent]), one question for all of them; [ask] false
     * leaves them as they are (an undo must not ask again).
     */
    suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean = true): List<String>

    /**
     * "In Galerie speichern": copies the clip at [uri] as a new file into the album itself ([photo]: Pictures,
     * else Movies), under its own name and date (a name taken there gets a number from the media store). The copy has
     * nothing to do with the Filmchen. False if it did not work (not readable any more, disk full); no half file stays.
     */
    suspend fun copyToAlbum(uri: String, photo: Boolean): Boolean

    /** The size in bytes of each of [uris] the media store lists (a trashed or missing clip is left out). */
    suspend fun sizes(uris: List<String>): Map<String, Long> = emptyMap()

    /** Which of [uris] are still there, not deleted or trashed (e.g. an export's files). The default trusts them. */
    suspend fun existing(uris: List<String>): List<String> = uris

    /**
     * False while the media store hides the clips of an earlier install (no read permission): [clipsIn] then cannot
     * tell a clip that left the folder from one that is only invisible.
     */
    fun canSeeEarlierInstalls(): Boolean = true

    /**
     * True while an activity in the foreground can show the system confirmation dialog for clips of an earlier install.
     * Background exports check this so they never stall waiting for a dialog nobody sees.
     */
    fun canAskConsent(): Boolean = true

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

    /** As the Filmchen list asks for them (BackupCard.kt): all of them, not "selected photos". */
    private val readPermissions: List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    /** Videos and photos of the same folder name belong to the same Filmchen. */
    override suspend fun scan(): List<ScannedClip> = withContext(Dispatchers.IO) {
        scan(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoPrefix, photo = false) +
            scan(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoPrefix, photo = true)
    }

    override fun canSeeEarlierInstalls(): Boolean = readPermissions.all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun canAskConsent(): Boolean = MediaConsent.canAsk()

    override suspend fun clipsIn(folder: String): Set<String> = withContext(Dispatchers.IO) {
        urisIn(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoPrefix, folder) +
            urisIn(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoPrefix, folder)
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
                val uri = ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                val durationMs = if (photo || it.isNull(durCol)) null else it.getLong(durCol)
                result += clipOfRow(prefix, it.getString(pathCol), uri, it.getLong(addedCol), durationMs, photo) { probeDuration(uri) } ?: continue
            }
        }
        return result
    }

    /** The clips of one Filmchen folder in [collection], trashed rows included (hidden from queries unless asked for), nothing else read. */
    private fun urisIn(collection: Uri, prefix: String, folder: String): Set<String> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$prefix$folder%"))
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH)
        val found = HashSet<String>()
        // A null cursor (media provider restarting) is no answer, not an empty folder.
        val cursor = appContext.contentResolver.query(collection, projection, query, null) ?: error("media store gone")
        cursor.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val pathCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            while (it.moveToNext()) {
                // "<folder>%" also matches "<folder> (2)": only the exact folder counts.
                if (folderOfPath(prefix, it.getString(pathCol)) == folder) found += ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
            }
        }
        return found
    }

    override suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean): List<String> = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        // Trashed rows are hidden from updates unless asked for, needed to restore.
        val extras = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val foreign = ArrayList<String>()
        val done = uris.filter { uri ->
            try {
                resolver.update(uri.toUri(), values, extras) > 0
            } catch (_: SecurityException) {
                foreign += uri // not our file any more (after a reinstall)
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: UnsupportedOperationException) {
                false // not a MediaStore item (e.g. a photo picker URI)
            }
        }
        // Once allowed, the system moves them itself.
        val allowed = ask && foreign.isNotEmpty() && consent { MediaStore.createTrashRequest(resolver, foreign.map { it.toUri() }, trashed) }
        if (allowed) done + foreign else done
    }

    override suspend fun sizes(uris: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        // ponytail: one query per clip, fine for a few dozen; batch per collection if a list ever has hundreds.
        val found = HashMap<String, Long>()
        uris.forEach { uri ->
            try {
                appContext.contentResolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns.SIZE), null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) found[uri] = it.getLong(0)
                }
            } catch (_: Exception) {
                // not ours any more or not a media store item: counts as nothing
            }
        }
        found
    }

    override suspend fun existing(uris: List<String>): List<String> = withContext(Dispatchers.IO) {
        uris.filter { uri ->
            runCatching {
                appContext.contentResolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null)?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
        }
    }

    override suspend fun copyToAlbum(uri: String, photo: Boolean): Boolean = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val source = uri.toUri()
        var copy: Uri? = null
        var done = false
        try {
            val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_TAKEN)
            val values = resolver.query(source, columns, null, null)?.use {
                if (!it.moveToFirst()) return@use null
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, it.getString(0))
                    put(MediaStore.MediaColumns.MIME_TYPE, it.getString(1) ?: if (photo) "image/jpeg" else "video/mp4")
                    // Else the gallery sorts the copy under today.
                    if (!it.isNull(2)) put(MediaStore.MediaColumns.DATE_TAKEN, it.getLong(2))
                }
            } ?: return@withContext false
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, if (photo) photoDir else videoDir)
            values.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val collection = if (photo) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val target = resolver.insert(collection, values) ?: return@withContext false
            copy = target
            (resolver.openInputStream(source) ?: error("cannot read")).use { input ->
                (resolver.openOutputStream(target) ?: error("cannot write")).use { input.copyTo(it) }
            }
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            // Else it would stay pending, invisible, and the system deletes it after a week.
            done = resolver.update(target, publish, null, null) == 1
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // not ours any more, gone, disk full: the copy did not happen
        } finally {
            if (!done) copy?.let { runCatching { resolver.delete(it, null, null) } }
        }
        done
    }

    /** Asks the user through the activity; false if the request cannot even be made (e.g. a URI that is gone). */
    private suspend fun consent(request: () -> PendingIntent): Boolean = try {
        MediaConsent.ask(request().intentSender)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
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

/**
 * The Filmchen folder of a media row at [path]: only direct subfolders "<prefix><folder>/" count. LIKE treats "_" and "%"
 * in the album name as wildcards, so the prefix is checked again here. Null for any other row.
 */
internal fun folderOfPath(prefix: String, path: String?): String? {
    if (path == null || !path.startsWith(prefix)) return null
    val folder = path.removePrefix(prefix).removeSuffix("/")
    return folder.takeUnless { folder.isEmpty() || '/' in folder }
}

/**
 * One scanned media row as a clip. [durationMs] is the DURATION column (null for a photo or a missing value); a video
 * without a usable one asks [probe]. Photos have no duration.
 */
internal fun clipOfRow(
    prefix: String,
    path: String?,
    uri: String,
    dateAddedSec: Long,
    durationMs: Long?,
    photo: Boolean,
    probe: () -> Long,
): ScannedClip? {
    val folder = folderOfPath(prefix, path) ?: return null
    val duration = when {
        photo -> 0L
        durationMs == null -> probe()
        else -> durationMs.takeIf { d -> d > 0 } ?: probe()
    }
    return ScannedClip(uri, folder, dateAddedSec * 1000, duration, photo)
}
