package de.falkloewert.cameraapp.core.media.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.MediaConsent
import de.falkloewert.cameraapp.core.media.filmchen.folderOfPath
import de.falkloewert.cameraapp.core.media.filmchen.takenMsOfName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext

/**
 * One photo or video of the gallery (#117). [filmchen] is the Filmchen folder it lies in, null for the album itself.
 * [expiresMs]: it lies in the system's trash until then.
 */
data class Capture(
    val uri: String,
    val photo: Boolean,
    val takenMs: Long,
    val durationMs: Long,
    val name: String,
    val filmchen: String? = null,
    val expiresMs: Long? = null,
) {
    /** By the name the panorama module gives; a sphere looks like any 2:1 picture otherwise. */
    val sphere get() = photo && "SPHERE_" in name
    val panorama get() = photo && "PANO_" in name

    /** How it was recorded, by the camera's name for it; also for an edited copy, whatever speed that has now. */
    val slowMotion get() = !photo && fromCamera && "SLO_" in name
    val timeLapse get() = !photo && fromCamera && "TLP_" in name

    /** Taken with this camera, not an exported film. */
    val fromCamera get() = takenMsOfName(name) != null
}

/** Reads what the camera saved. The media store is the only truth, there is no index of our own. */
interface CaptureSource {
    /** Newest first, Filmchen clips included; again after every change in the media store. */
    val all: Flow<List<Capture>>

    /** The newest capture of the camera, also a Filmchen clip; null if there is none (or none visible to the app). */
    suspend fun latest(): Capture?

    /** Moves [uris] to the system's trash (kept there for 30 days) or back; returns the ones that moved. */
    suspend fun setTrashed(uris: List<String>, trashed: Boolean): List<String>

    /** What of the album lies in the system's trash, see [lastDeletedFirst]; a Filmchen's clips are its own matter. */
    val trash: Flow<List<Capture>>

    /**
     * Deletes [uris] for good, only what is in [trash]; returns the ones that are gone. If any is of an earlier install
     * the system asks once for all of them, so a no keeps all.
     */
    suspend fun delete(uris: List<String>): List<String>
}

/**
 * [videoAlbum] e.g. "Movies/Falks Kamera", [photoAlbum] e.g. "Pictures/Falks Kamera" (already sanitized). [media] knows
 * the way to the system's trash.
 */
class MediaStoreCaptures(context: Context, videoAlbum: String, photoAlbum: String, private val media: FilmchenMedia) : CaptureSource {
    private val resolver = context.applicationContext.contentResolver
    private val packageName = context.packageName
    private val videoDir = videoAlbum.trimEnd('/') + "/"
    private val photoDir = photoAlbum.trimEnd('/') + "/"

    override val all = watched { query() }

    override val trash = watched { trashed().map { it.capture }.lastDeletedFirst() }

    private fun watched(read: () -> List<Capture>): Flow<List<Capture>> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(VIDEOS, true, observer)
        resolver.registerContentObserver(PHOTOS, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.buffer(Channel.CONFLATED).transform {
        emit(read())
        // One save reports several changes; the ones arriving meanwhile become a single query.
        delay(CHANGE_PAUSE_MS)
    }.flowOn(Dispatchers.IO)

    override suspend fun latest(): Capture? = withContext(Dispatchers.IO) { query().firstOrNull { it.fromCamera } }

    override suspend fun setTrashed(uris: List<String>, trashed: Boolean): List<String> = try {
        media.setTrashed(uris, trashed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Gallery", "Trash failed: ${e.javaClass.simpleName}")
        // Midway through, so look which ones it got.
        val outside = media.existing(uris).toSet()
        uris.filter { (it in outside) != trashed }
    }

    override suspend fun delete(uris: List<String>): List<String> = withContext(Dispatchers.IO) {
        val wanted = uris.toSet()
        val here = trashed().filter { it.capture.uri in wanted }
        if (here.all { it.own }) {
            // Rows in the trash are hidden from it unless asked for.
            val extras = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
            here.map { it.capture.uri }.filter { uri ->
                try {
                    resolver.delete(uri.toUri(), extras) > 0
                } catch (e: Exception) {
                    Log.w("Gallery", "Delete failed: ${e.javaClass.simpleName}")
                    false
                }
            }
        } else {
            here.map { it.capture.uri }.chunked(MAX_REQUEST).flatMap { part ->
                val request = runCatching { MediaStore.createDeleteRequest(resolver, part.map { it.toUri() }) }.getOrNull()
                if (request != null && MediaConsent.ask(request.intentSender)) part else emptyList()
            }
        }
    }

    private fun query(): List<Capture> =
        (rows(VIDEOS, videoDir, photo = false) + rows(PHOTOS, photoDir, photo = true)).map { it.capture }.newestFirst()

    private fun trashed(): List<Row> =
        (rows(VIDEOS, videoDir, photo = false, trashed = true) + rows(PHOTOS, photoDir, photo = true, trashed = true))
            .filter { it.capture.filmchen == null }

    /** [own]: saved by this install, so it needs nobody's yes to delete it. */
    private class Row(val capture: Capture, val own: Boolean)

    private fun rows(collection: Uri, album: String, photo: Boolean, trashed: Boolean = false): List<Row> {
        // DURATION is a column of the video table only.
        val projection = listOfNotNull(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.Video.Media.DURATION.takeUnless { photo },
        ).toTypedArray()
        val result = ArrayList<Row>()
        // Half-written files are nothing to look at, also where the media store shows them to their owner.
        val wanted = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = ${if (trashed) 1 else 0}",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$album%"))
            if (trashed) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        resolver.query(collection, projection, wanted, null)?.use {
            while (it.moveToNext()) {
                val capture = captureOfRow(
                    album = album,
                    path = it.getString(1),
                    uri = ContentUris.withAppendedId(collection, it.getLong(0)).toString(),
                    name = it.getString(2).orEmpty(),
                    dateTakenMs = if (it.isNull(3)) null else it.getLong(3),
                    dateAddedSec = it.getLong(4),
                    durationMs = if (photo || it.isNull(7)) 0 else it.getLong(7),
                    photo = photo,
                ) ?: continue
                // The column also holds other things' end, so only for the trash.
                result += Row(if (trashed) capture.copy(expiresMs = it.getLong(5) * 1000) else capture, own = it.getString(6) == packageName)
            }
        }
        return result
    }

    private companion object {
        val VIDEOS: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val PHOTOS: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        const val CHANGE_PAUSE_MS = 200L

        /** The system takes no more in one question. */
        const val MAX_REQUEST = 2000
    }
}

/**
 * One media row as a capture: in the album itself or directly in a Filmchen folder, null for anything else (clips for
 * editing apps, folders someone made). LIKE takes "_" and "%" in the album name as wildcards, so the path is compared again.
 */
internal fun captureOfRow(
    album: String,
    path: String?,
    uri: String,
    name: String,
    dateTakenMs: Long?,
    dateAddedSec: Long,
    durationMs: Long,
    photo: Boolean,
): Capture? {
    val filmchen = if (path == album) null else folderOfPath("$album${FilmchenNaming.ROOT}/", path) ?: return null
    // The name first: a copy or a restored file keeps it, and a video's DATE_TAKEN is up to its encoder.
    val taken = takenMsOfName(name) ?: dateTakenMs?.takeIf { it > 0 } ?: (dateAddedSec * 1000)
    return Capture(uri, photo, taken, durationMs, name, filmchen)
}

/** Names have whole seconds: within one the later media row counts as newer. */
internal fun List<Capture>.newestFirst(): List<Capture> =
    sortedWith(compareByDescending<Capture> { it.takenMs }.thenByDescending { it.uri.substringAfterLast('/').toLongOrNull() ?: 0 })

/** By the day they go for good, the last one first; within a day like the album, as many deleted at once have no order of their own. */
internal fun List<Capture>.lastDeletedFirst(zone: ZoneId = ZoneId.systemDefault()): List<Capture> =
    newestFirst().sortedByDescending { it.lastDay(zone) }

/** The day the system empties it out of the trash. */
fun Capture.lastDay(zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(expiresMs ?: 0).atZone(zone).toLocalDate()
