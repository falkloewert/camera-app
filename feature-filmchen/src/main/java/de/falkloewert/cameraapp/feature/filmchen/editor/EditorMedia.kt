package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import de.falkloewert.cameraapp.core.media.gallery.captureRateText
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * What the editor needs to know about a clip file; [portrait] after the rotation tag, [shortSide] in pixels (0 =
 * unknown), [width] and [height] too. A [photo] has no duration (0), its piece holds the time it stands; [mimeType] tells the player its kind,
 * a content URI has no file extension. [frameMs] is one frame's length (average over the clip, 30 fps if unknown).
 * [realTimeRate]: how fast the file has to run for real time, see [realTimeRateOf]. [captureFps]: frames per second the
 * camera took, null if the file does not say.
 */
data class ClipInfo(
    val durationMs: Long,
    val portrait: Boolean,
    val shortSide: Int = 0,
    val photo: Boolean = false,
    val mimeType: String? = null,
    val frameMs: Double = DEFAULT_FRAME_MS,
    val width: Int = 0,
    val height: Int = 0,
    val realTimeRate: Double = 1.0,
    val captureFps: Float? = null,
) {
    /** By the file alone, null for all that runs as it was taken. */
    internal val kind: ClipKind?
        get() = when {
            realTimeRate > 1.0 -> ClipKind.SLOW_MOTION
            captureFps != null && captureFps > 0f && captureFps * frameMs / 1000 < 0.67 -> ClipKind.TIME_LAPSE
            else -> null
        }
}

/** Videos taken faster or slower than they play: the editor names them, so its 1x is not taken for a normal video's. */
internal enum class ClipKind(val label: Int, val icon: Int) {
    SLOW_MOTION(R.string.filmchen_editor_slow_motion, CoreUiR.drawable.ic_shutter_slow_motion),
    TIME_LAPSE(R.string.filmchen_editor_time_lapse, CoreUiR.drawable.ic_shutter_time_lapse),
    ;

    /** "120 fps", "5×"; null if the file does not say. */
    fun rateText(captureFps: Float?): String? = captureRateText(this == SLOW_MOTION, this == TIME_LAPSE, captureFps)
}

internal const val DEFAULT_FRAME_MS = 1000.0 / 30

/** One frame's length from a clip's length and frame count; 30 fps when the count is missing. */
internal fun frameMsOf(durationMs: Long, frameCount: Int?): Double =
    if (frameCount != null && frameCount > 0 && durationMs > 0) durationMs.toDouble() / frameCount else DEFAULT_FRAME_MS

/**
 * How much slower than life a file plays: 4 for a slow motion taken at [captureFps] 120 and saved with 30 frames a second
 * ([frameMs]), 1 for all that is not slowed down, time lapses too. Snapped, as the average frame length is a little off.
 */
internal fun realTimeRateOf(captureFps: Float?, frameMs: Double): Double {
    val rate = (captureFps ?: return 1.0) * frameMs / 1000
    if (!rate.isFinite() || rate < 1.5 || rate > FilmchenEdit.RATES.last()) return 1.0
    return SLOW_MOTIONS.firstOrNull { kotlin.math.abs(rate / it - 1) < 0.12 } ?: rate
}

private val SLOW_MOTIONS = listOf(2.0, 4.0, 8.0, 16.0)

/**
 * The next film time [step] frames from [offsetMs] within a piece starting at [spanStartMs] on the timeline (with
 * its [speeds], timeline length [pieceFilmMs]). Stepping past the start lands 1 ms
 * inside the previous piece (or 0). Stepping past the end lands at the next piece's first frame.
 * Snap to the clip's frame grid before rounding down to milliseconds to avoid drift across repeated steps.
 * The grid uses the average frame length, so variable frame rates can still skip a frame.
 */
internal fun stepFilmTime(
    spanStartMs: Long,
    speeds: PieceSpeeds,
    pieceFilmMs: Long,
    offsetMs: Long,
    frameMs: Double,
    step: Int,
): Long {
    if (step < 0 && offsetMs <= 0L) return (spanStartMs - 1).coerceAtLeast(0)
    // Film time is whole ms while a frame boundary lies between: at rate r the rounding of offsetMs moves the
    // clip time by up to r/2 ms, so the 1 ms tolerance of the 1x case grows with the rate.
    val source = speeds.clipAt(offsetMs.toDouble())
    val tolerance = maxOf(1.0, speeds.rateAt(source))
    val rawNext = ((kotlin.math.ceil((source - tolerance) / frameMs) + step) * frameMs).toLong()
    if (rawNext < speeds.startMs) return (spanStartMs - 1).coerceAtLeast(0)
    val target = speeds.filmAt(rawNext.toDouble()).roundToLong()
    return when {
        target < 0 -> (spanStartMs - 1).coerceAtLeast(0)
        target >= pieceFilmMs -> spanStartMs + pieceFilmMs
        else -> spanStartMs + target
    }
}

/** Null = no readable video (no positive duration). */
internal fun MediaMetadataRetriever.clipInfo(): ClipInfo? {
    val duration = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
    val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
    val rotation = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
    val turned = rotation % 180 != 0
    val frames = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
    val frameMs = frameMsOf(duration, frames)
    val captureFps = extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
    return ClipInfo(
        duration, if (turned) w > h else h > w, minOf(w, h), frameMs = frameMs,
        width = if (turned) h else w, height = if (turned) w else h, realTimeRate = realTimeRateOf(captureFps, frameMs), captureFps = captureFps,
    )
}

/** Whether [uri] is a photo; asks the provider, so off the main thread. */
internal fun isPhoto(context: Context, uri: String): Boolean = mimeTypeOf(context, uri)?.startsWith("image/") == true

/** The provider's MIME type of [uri], null if unknown or gone; off the main thread. */
internal fun mimeTypeOf(context: Context, uri: String): String? = runCatching { context.contentResolver.getType(uri.toUri()) }.getOrNull()

/** Size and orientation (EXIF) of a photo without decoding it; null = gone or no image. */
internal fun photoInfo(context: Context, uri: String): ClipInfo? = try {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri.toUri())?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) {
        null
    } else {
        val orientation = resolver.openInputStream(uri.toUri())?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        // 5 to 8: turned by 90 or 270 degrees (with or without mirroring).
        val turned = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
        ClipInfo(0, if (turned) w > h else h > w, minOf(w, h), photo = true, mimeType = mimeTypeOf(context, uri))
    }
} catch (_: Exception) {
    null
}

/** [ClipInfo] of one clip outside the editor (the export sheet); null = missing, as in the editor. */
suspend fun probeClip(context: Context, uri: String): ClipInfo? = withContext(Dispatchers.IO) {
    if (isPhoto(context, uri)) return@withContext photoInfo(context, uri)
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
 * The editor's reads of the clip files: facts, timeline frames (cached) and exact frames for trimming. For frames one
 * retriever per clip for the [OPEN_RETRIEVERS] most recently read clips, one read at a time (retrievers are
 * not thread-safe and decoding is heavy). Photos are read by the content resolver instead, their frame is the
 * system thumbnail. [close] when the editor goes.
 */
class EditorMedia(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private val retrievers = object : LinkedHashMap<String, MediaMetadataRetriever?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaMetadataRetriever?>): Boolean =
            (size > OPEN_RETRIEVERS).also { if (it) eldest.value?.release() }
    }
    private val frames = LruCache<String, Bitmap>(FRAME_CACHE)
    private val photos = ConcurrentHashMap<String, Boolean>()
    private val playerReady = CompletableDeferred<Unit>()
    @Volatile
    private var closed = false

    /** The player is ready or failed: from now on the timeline's frames may take the processor and the decoders. */
    fun playerStarted() {
        playerReady.complete(Unit)
    }

    /** Until [playerStarted], but not forever. */
    suspend fun awaitPlayer() {
        withTimeoutOrNull(PLAYER_FIRST_MS) { playerReady.await() }
    }

    /** Null = the clip is gone or unreadable ("Clip fehlt"). Does not queue behind the timeline's frames (#336). */
    suspend fun info(uri: String): ClipInfo? = probeClip(appContext, uri)

    /** What kind of photo each of [uris] is, for the player; one that is gone is left out. */
    suspend fun photoTypes(uris: Collection<String>): Map<String, String> = withContext(Dispatchers.IO) {
        uris.mapNotNull { uri -> mimeTypeOf(appContext, uri)?.let { uri to it } }.toMap()
    }

    /** A small frame near [timeMs] (nearest key frame) for the timeline; a photo's thumbnail. */
    suspend fun thumb(uri: String, timeMs: Long, sizePx: Int): Bitmap? {
        val photo = photo(uri)
        val key = if (photo) "$uri/$sizePx" else "$uri@$timeMs/$sizePx"
        frames.get(key)?.let { return it }
        val frame = if (photo) {
            still(uri, sizePx)
        } else {
            // The film first: decoding the frames beside it held up its start (#336).
            awaitPlayer()
            read(uri) { r -> r.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sizePx, sizePx) }
        }
        return frame?.also { frames.put(key, it) }
    }

    /** A photo in preview size (upright), not cached: the editor keeps the few near the playhead. */
    suspend fun still(uri: String, sizePx: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching { appContext.contentResolver.loadThumbnail(uri.toUri(), Size(sizePx, sizePx), null) }.getOrNull()
    }

    /** The exact frame at [timeMs], for the preview while a trim handle moves; a photo is always the same. */
    suspend fun exact(uri: String, timeMs: Long, sizePx: Int): Bitmap? =
        if (photo(uri)) {
            thumb(uri, 0, sizePx)
        } else {
            read(uri) { r -> r.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, sizePx, sizePx) }
        }

    /**
     * A gallery video from the photo picker as a whole piece, a gallery photo at the default hold time: keeps the
     * read grant across restarts (not every picker grants that, then it works until the next restart and shows as
     * missing after), null if unreadable.
     */
    suspend fun import(uri: Uri, now: Long): FilmchenClip? {
        try {
            appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // no persistable grant offered
        }
        val info = info(uri.toString()) ?: return null
        if (info.photo) return FilmchenEdit.photoPiece(uri.toString(), now, imported = true)
        return FilmchenClip(uri.toString(), addedAt = now, durationMs = info.durationMs, imported = true)
    }

    private suspend fun photo(uri: String): Boolean {
        photos[uri]?.let { return it }
        val mime = withContext(Dispatchers.IO) { mimeTypeOf(appContext, uri) }
        val image = mime?.startsWith("image/") == true
        // Only cache when the provider actually answered: a trashed photo returns null and must not stay pinned as video (#113).
        if (mime != null) photos[uri] = image
        return image
    }

    /** Clears cached retrievers and MIME guesses for [uris], e.g. after restoring clips from the trash (#113). */
    suspend fun invalidate(uris: Collection<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            uris.forEach { uri ->
                retrievers.remove(uri)?.release()
                photos.remove(uri)
            }
        }
    }

    /** After the running read, so no retriever is released under it. */
    fun close() {
        closed = true
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                retrievers.values.forEach { it?.release() }
                retrievers.clear()
            }
            frames.evictAll()
        }
    }

    private suspend fun <T> read(uri: String, block: (MediaMetadataRetriever) -> T?): T? = withContext(Dispatchers.IO) {
        if (closed) return@withContext null
        lock.withLock {
            if (closed) return@withLock null
            // Never cache null: a clip restored from the trash must open on the next probe (#113).
            val r = retrievers[uri] ?: open(uri)?.also { retrievers[uri] = it } ?: return@withLock null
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
        const val PLAYER_FIRST_MS = 1_500L
    }
}
