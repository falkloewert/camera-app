package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the editor needs to know about a clip file; [portrait] after the rotation tag, [shortSide] in pixels (0 = unknown). */
data class ClipInfo(val durationMs: Long, val portrait: Boolean, val shortSide: Int = 0)

/** Null = no readable video (no duration). */
internal fun MediaMetadataRetriever.clipInfo(): ClipInfo? {
    val duration = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
    val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
    val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
    val rotation = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
    val turned = rotation % 180 != 0
    return ClipInfo(duration, if (turned) w > h else h > w, minOf(w, h))
}

/** [ClipInfo] of one clip outside the editor (the export sheet); null = missing, as in the editor. */
suspend fun probeClip(context: Context, uri: String): ClipInfo? = withContext(Dispatchers.IO) {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(context.applicationContext, uri.toUri())
        r.clipInfo()
    } catch (_: Exception) {
        null
    } finally {
        r.release()
    }
}

/**
 * The editor's reads of the clip files: facts, timeline frames (cached) and exact frames for trimming. One
 * retriever per clip for the [OPEN_RETRIEVERS] most recently read clips, all calls one at a time (retrievers are
 * not thread-safe and decoding is heavy). [close] when the editor goes.
 */
class EditorMedia(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private val retrievers = object : LinkedHashMap<String, MediaMetadataRetriever?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaMetadataRetriever?>): Boolean =
            (size > OPEN_RETRIEVERS).also { if (it) eldest.value?.release() }
    }
    private val frames = LruCache<String, Bitmap>(FRAME_CACHE)

    /** Null = the clip is gone or unreadable ("Clip fehlt"). */
    suspend fun info(uri: String): ClipInfo? = read(uri) { it.clipInfo() }

    /** A small frame near [timeMs] (nearest key frame) for the timeline. */
    suspend fun thumb(uri: String, timeMs: Long, sizePx: Int): Bitmap? {
        val key = "$uri@$timeMs/$sizePx"
        frames.get(key)?.let { return it }
        return read(uri) { r -> r.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sizePx, sizePx) }
            ?.also { frames.put(key, it) }
    }

    /** The exact frame at [timeMs], for the preview while a trim handle moves. */
    suspend fun exact(uri: String, timeMs: Long, sizePx: Int): Bitmap? =
        read(uri) { r -> r.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, sizePx, sizePx) }

    /**
     * A gallery video from the photo picker as a whole piece: keeps the read grant across restarts (not every
     * picker grants that, then it works until the next restart and shows as missing after), null if unreadable.
     */
    suspend fun import(uri: Uri, now: Long): FilmchenClip? {
        try {
            appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // no persistable grant offered
        }
        val info = info(uri.toString()) ?: return null
        return FilmchenClip(uri.toString(), addedAt = now, durationMs = info.durationMs, imported = true)
    }

    /** After the running read, so no retriever is released under it. */
    fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                retrievers.values.forEach { it?.release() }
                retrievers.clear()
            }
            frames.evictAll()
        }
    }

    private suspend fun <T> read(uri: String, block: (MediaMetadataRetriever) -> T?): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            val r = retrievers.getOrPut(uri) { open(uri) } ?: return@withLock null
            try {
                block(r)
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    private fun open(uri: String): MediaMetadataRetriever? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(appContext, uri.toUri())
            r
        } catch (_: Exception) {
            r.release()
            null
        }
    }

    private companion object {
        const val FRAME_CACHE = 160
        const val OPEN_RETRIEVERS = 8
    }
}
