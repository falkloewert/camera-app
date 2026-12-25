package de.falkloewert.cameraapp.core.media.gallery

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.folderOfPath
import de.falkloewert.cameraapp.core.media.filmchen.takenMsOfName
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

/** One photo or video of the gallery (#117). [filmchen] is the Filmchen folder it lies in, null for the album itself. */
data class Capture(
    val uri: String,
    val photo: Boolean,
    val takenMs: Long,
    val durationMs: Long,
    val name: String,
    val filmchen: String? = null,
) {
    /** By the name the panorama module gives; a sphere looks like any 2:1 picture otherwise. */
    val sphere get() = photo && "SPHERE_" in name
    val panorama get() = photo && "PANO_" in name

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
}

/**
 * [videoAlbum] e.g. "Movies/Falks Kamera", [photoAlbum] e.g. "Pictures/Falks Kamera" (already sanitized). [media] knows
 * the way to the system's trash.
 */
class MediaStoreCaptures(context: Context, videoAlbum: String, photoAlbum: String, private val media: FilmchenMedia) : CaptureSource {
    private val resolver = context.applicationContext.contentResolver
    private val videoDir = videoAlbum.trimEnd('/') + "/"
    private val photoDir = photoAlbum.trimEnd('/') + "/"

    override val all: Flow<List<Capture>> = callbackFlow {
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
        emit(query())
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

    private fun query(): List<Capture> = (rows(VIDEOS, videoDir, photo = false) + rows(PHOTOS, photoDir, photo = true)).newestFirst()

    private fun rows(collection: Uri, album: String, photo: Boolean): List<Capture> {
        // DURATION is a column of the video table only.
        val projection = listOfNotNull(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.Video.Media.DURATION.takeUnless { photo },
        ).toTypedArray()
        val result = ArrayList<Capture>()
        // Half-written files and the trash are nothing to look at, also where the media store shows them to their owner.
        val visible = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
        resolver.query(collection, projection, visible, arrayOf("$album%"), null)?.use {
            while (it.moveToNext()) {
                result += captureOfRow(
                    album = album,
                    path = it.getString(1),
                    uri = ContentUris.withAppendedId(collection, it.getLong(0)).toString(),
                    name = it.getString(2).orEmpty(),
                    dateTakenMs = if (it.isNull(3)) null else it.getLong(3),
                    dateAddedSec = it.getLong(4),
                    durationMs = if (photo || it.isNull(5)) 0 else it.getLong(5),
                    photo = photo,
                ) ?: continue
            }
        }
        return result
    }

    private companion object {
        val VIDEOS: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val PHOTOS: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        const val CHANGE_PAUSE_MS = 200L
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
