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

/** Reading the clips of an earlier install: photos and videos (Android 12: the whole shared storage, read only). */
fun mediaReadPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

/** All of them, not only "selected photos" (Android 14), which would leave most old clips unreadable. */
fun Context.canReadAllMedia(): Boolean =
    mediaReadPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/** Why a clip URI cannot be opened right now, for the editor's restore bar (#113). */
enum class MissingClipCause {
    /** In the system MediaStore trash (`IS_TRASHED = 1`) — can be restored directly. */
    IN_TRASH,

    /** Read permission for clips of an earlier install is missing (`!canSeeEarlierInstalls()`). */
    NEEDS_PERMISSION,

    /** Imported via Photo Picker or document provider (not an external MediaStore URI). */
    PICKER_IMPORT,

    /** MediaStore row exists and is not trashed (`IS_TRASHED = 0`), yet decoding failed. */
    UNREADABLE,

    /** Permanently gone (not in MediaStore even with `MATCH_INCLUDE`, while readable). */
    PERMANENTLY_GONE,
}

/** Android side: MediaStore access for Filmchen clips. */
interface FilmchenMedia {
    suspend fun scan(): List<ScannedClip>

    /**
     * The clips lying in any Filmchen folder right now, also those in the system trash (which [scan] does not list),
     * each with its URI only: a Filmchen's own recordings among them are the ones delete and restore may touch. Any
     * folder, as a duplicate's clips lie in the one of its original, which may be gone from the list by now (#293), and
     * of any album, as the clips stay where they are when the app's album gets another name (#117).
     * Throws when the media store does not answer: an empty answer would let restore leave the clips in the trash.
     */
    suspend fun clipsInFilmchen(): Set<String>

    /**
     * Moves the clips into (true) or out of (false) the system trash; returns the ones that moved (or were already
     * in the target state). Clips of an earlier install (not ours any more) need the user's "Allow" ([MediaConsent]),
     * one question for all of them; [ask] false leaves them as they are (an undo must not ask again).
     */
    suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean = true): List<String>

    /**
     * Explains why each of [uris] is currently missing in the editor (#113): in the system trash, hidden behind a
     * missing read permission, a gallery picker URI, an unreadable file that is still there, or permanently gone.
     */
    suspend fun inspectMissing(uris: Collection<String>): Map<String, MissingClipCause> =
        uris.associateWith { uri ->
            when {
                !isExternalMediaStoreUri(uri) -> MissingClipCause.PICKER_IMPORT
                !canSeeEarlierInstalls() -> MissingClipCause.NEEDS_PERMISSION
                else -> MissingClipCause.IN_TRASH
            }
        }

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
     * False while the media store hides the clips of an earlier install (no read permission): [clipsInFilmchen] then cannot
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
    private val videoPrefix = videoDir + FilmchenNaming.ROOT + "/"
    private val photoPrefix = photoDir + FilmchenNaming.ROOT + "/"

    /** Videos and photos of the same folder name belong to the same Filmchen. */
    override suspend fun scan(): List<ScannedClip> = withContext(Dispatchers.IO) {
        scan(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoPrefix, photo = false) +
            scan(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoPrefix, photo = true)
    }

    override fun canSeeEarlierInstalls(): Boolean = appContext.canReadAllMedia()

    override fun canAskConsent(): Boolean = MediaConsent.canAsk()

    override suspend fun clipsInFilmchen(): Set<String> = withContext(Dispatchers.IO) {
        urisIn(MediaStore.Video.Media.EXTERNAL_CONTENT_URI) + urisIn(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
    }

    private fun scan(collection: Uri, prefix: String, photo: Boolean): List<ScannedClip> {
        // DURATION is a column of the video table only.
        val projection = listOfNotNull(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DISPLAY_NAME,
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
            val nameCol = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val durCol = if (photo) -1 else it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            while (it.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                val durationMs = if (photo || it.isNull(durCol)) null else it.getLong(durCol)
                result += clipOfRow(prefix, it.getString(pathCol), uri, it.getLong(addedCol), durationMs, photo, it.getString(nameCol)) { probeDuration(uri) } ?: continue
            }
        }
        return result
    }

    /** The clips of all Filmchen folders in [collection], trashed rows included (hidden from queries unless asked for), nothing else read. */
    private fun urisIn(collection: Uri): Set<String> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%/${FilmchenNaming.ROOT}/%"))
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
                if (inFilmchenFolder(it.getString(pathCol))) found += ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
            }
        }
        return found
    }

    override suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean): List<String> = withContext(Dispatchers.IO) {
        val unique = uris.distinct()
        if (unique.isEmpty()) return@withContext emptyList()
        val resolver = appContext.contentResolver
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        // Trashed rows are hidden from updates unless asked for, needed to restore.
        val extras = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val queried = runCatching { queryTrashStates(unique) }.getOrDefault(emptyMap())
        executeTrashTransition(
            uris = unique,
            trashed = trashed,
            ask = ask,
            queriedTrashed = queried,
            canSeeEarlierInstalls = canSeeEarlierInstalls(),
            directUpdate = { uri ->
                try {
                    if (resolver.update(uri.toUri(), values, extras) > 0) DirectTrashUpdate.DONE else DirectTrashUpdate.ZERO
                } catch (_: SecurityException) {
                    DirectTrashUpdate.NEEDS_CONSENT
                } catch (_: IllegalArgumentException) {
                    DirectTrashUpdate.UNSUPPORTED
                } catch (_: UnsupportedOperationException) {
                    DirectTrashUpdate.UNSUPPORTED
                }
            },
            batchConsent = { foreign ->
                foreign.chunked(MAX_REQUEST).flatMap { part ->
                    val valid = validForTrashRequest(resolver, part, trashed)
                    val allowed = valid.isNotEmpty() && consent { MediaStore.createTrashRequest(resolver, valid.map { it.toUri() }, trashed) }
                    if (allowed) valid else emptyList()
                }
            },
        )
    }

    override suspend fun inspectMissing(uris: Collection<String>): Map<String, MissingClipCause> = withContext(Dispatchers.IO) {
        val unique = uris.distinct()
        val queried = runCatching { queryTrashStates(unique) }.getOrDefault(emptyMap())
        classifyMissing(unique, queried, canSeeEarlierInstalls())
    }

    /**
     * Queries `IS_TRASHED` (including trashed rows) for every external MediaStore URI in [uris], batched per collection.
     * Returned map contains only rows visible in MediaStore: `true` = trashed, `false` = active.
     */
    private fun queryTrashStates(uris: Collection<String>): Map<String, Boolean> {
        val byCollection = LinkedHashMap<String, MutableList<Pair<String, Long>>>()
        uris.forEach { uri ->
            val parsed = parseExternalMediaCollection(uri) ?: return@forEach
            byCollection.getOrPut(parsed.first) { ArrayList() }.add(uri to parsed.second)
        }
        val states = HashMap<String, Boolean>()
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED)
        byCollection.forEach { (collection, entries) ->
            val collectionUri = collection.toUri()
            entries.chunked(BATCH_QUERY_SIZE).forEach { chunk ->
                val idToUris = chunk.groupBy({ it.second }, { it.first })
                val placeholders = chunk.joinToString(",") { "?" }
                val query = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN ($placeholders)")
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.map { it.second.toString() }.toTypedArray())
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }
                appContext.contentResolver.query(collectionUri, projection, query, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val trashedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)
                    while (cursor.moveToNext()) {
                        val isTrashed = cursor.getInt(trashedCol) == 1
                        idToUris[cursor.getLong(idCol)]?.forEach { uri -> states[uri] = isTrashed }
                    }
                }
            }
        }
        return states
    }

    /**
     * Keeps only URIs that `MediaStore.createTrashRequest` accepts: fast path builds one batch intent (no UI shown);
     * only if that fails (e.g. one hidden URI was permanently deleted while `!canSeeEarlierInstalls`) does it probe
     * individually so one dead URI never blocks restoring the others (#113).
     */
    private fun validForTrashRequest(resolver: ContentResolver, uris: List<String>, trashed: Boolean): List<String> {
        if (runCatching { MediaStore.createTrashRequest(resolver, uris.map { it.toUri() }, trashed) }.isSuccess) {
            return uris
        }
        return uris.filter { uri ->
            runCatching { MediaStore.createTrashRequest(resolver, listOf(uri.toUri()), trashed) }.isSuccess
        }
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
    private companion object {
        const val BATCH_QUERY_SIZE = 500

        /** The system takes no more in one question. */
        const val MAX_REQUEST = 2000
    }
}

/**
 * Positive allowlist for MediaStore URIs this app can query/trash via `MediaStore.createTrashRequest`:
 * authority `media`, first path segment starting with `external` (e.g. `external`, `external_primary`),
 * numeric row id at the end. Rejects photo picker (`picker`, `picker_get_content`) and document URIs.
 */
fun isExternalMediaStoreUri(uri: String): Boolean = parseExternalMediaCollection(uri) != null

/** Splits an external MediaStore item URI into `(collectionUri, rowId)`, or null for any other URI. */
internal fun parseExternalMediaCollection(uri: String): Pair<String, Long>? {
    val clean = uri.substringBefore('?').substringBefore('#')
    if (!clean.startsWith("content://media/")) return null
    val segments = clean.removePrefix("content://media/").split('/')
    if (segments.size < 3 || !segments[0].startsWith("external")) return null
    val id = segments.last().toLongOrNull()?.takeIf { it > 0 } ?: return null
    val collection = "content://media/" + segments.dropLast(1).joinToString("/")
    return collection to id
}

/**
 * Whether [clip] of a Filmchen shows the media store item [uri]: the same row, or picked from the gallery. The photo
 * picker has URIs of its own that end with the row's id, for media on the phone behind the name of its provider.
 */
fun isSameMedium(clip: String, uri: String): Boolean {
    if (clip == uri) return true
    val id = parseExternalMediaCollection(uri)?.second ?: return false
    return clip.startsWith("content://media/picker") && clip.endsWith("$LOCAL_PICKER_ITEM$id")
}

private const val LOCAL_PICKER_ITEM = "/com.android.providers.media.photopicker/media/"

/**
 * Classifies missing clip URIs from the MediaStore `IS_TRASHED` lookup and read permission (#113):
 * never marks a hidden URI as permanently gone while [!canSeeEarlierInstalls].
 */
internal fun classifyMissing(
    uris: Collection<String>,
    queriedTrashed: Map<String, Boolean>,
    canSeeEarlierInstalls: Boolean,
): Map<String, MissingClipCause> = uris.associateWith { uri ->
    when {
        !isExternalMediaStoreUri(uri) -> MissingClipCause.PICKER_IMPORT
        queriedTrashed[uri] == true -> MissingClipCause.IN_TRASH
        queriedTrashed[uri] == false -> MissingClipCause.UNREADABLE
        !canSeeEarlierInstalls -> MissingClipCause.NEEDS_PERMISSION
        else -> MissingClipCause.PERMANENTLY_GONE
    }
}

internal enum class DirectTrashUpdate { DONE, ZERO, NEEDS_CONSENT, UNSUPPORTED }

/**
 * Pure transition logic for [MediaStoreFilmchenMedia.setTrashed] (#113):
 * - deduplicates URIs
 * - treats rows already in the target trash state as done without calling `update` (which can return 0)
 * - skips non-MediaStore URIs and rows confirmed absent so they never poison a `createTrashRequest` batch
 * - escalates both `SecurityException` and `update == 0` (on a confirmed-opposite or hidden row) to one consent batch.
 */
internal suspend fun executeTrashTransition(
    uris: List<String>,
    trashed: Boolean,
    ask: Boolean,
    queriedTrashed: Map<String, Boolean>,
    canSeeEarlierInstalls: Boolean,
    directUpdate: (String) -> DirectTrashUpdate,
    batchConsent: suspend (List<String>) -> List<String>,
): List<String> {
    val unique = uris.distinct()
    val done = ArrayList<String>()
    val foreign = ArrayList<String>()
    for (uri in unique) {
        if (queriedTrashed[uri] == trashed) {
            done += uri
            continue
        }
        if (!isExternalMediaStoreUri(uri)) continue
        val present = uri in queriedTrashed
        if (!present && canSeeEarlierInstalls) continue
        when (directUpdate(uri)) {
            DirectTrashUpdate.DONE -> done += uri
            DirectTrashUpdate.NEEDS_CONSENT -> foreign += uri
            // On a row confirmed in the opposite state (or hidden without read permission), update == 0 means
            // MediaStore refused/hid the row from direct update; let createTrashRequest handle it with user consent.
            DirectTrashUpdate.ZERO -> if (present || !canSeeEarlierInstalls) foreign += uri
            DirectTrashUpdate.UNSUPPORTED -> Unit
        }
    }
    val consented = if (ask && foreign.isNotEmpty()) batchConsent(foreign) else emptyList()
    return done + consented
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

/** Whether a media row at [path] lies directly in a Filmchen folder of whatever album: "Movies/<album>/Filmchen/<folder>/". */
internal fun inFilmchenFolder(path: String?): Boolean {
    val parts = path?.removeSuffix("/")?.split('/') ?: return false
    return parts.size == 4 && parts[2] == FilmchenNaming.ROOT && parts[3].isNotEmpty()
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
    name: String? = null,
    probe: () -> Long,
): ScannedClip? {
    val folder = folderOfPath(prefix, path) ?: return null
    val duration = when {
        photo -> 0L
        durationMs == null -> probe()
        else -> durationMs.takeIf { d -> d > 0 } ?: probe()
    }
    return ScannedClip(uri, folder, dateAddedSec * 1000, duration, photo, takenMsOfName(name))
}
