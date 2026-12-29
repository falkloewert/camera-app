package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Serial thumbnail decoder and LRU cache for the gallery video filmstrip.
 *
 * Mirrors [DetailReader] and `EditorMedia`:
 * - One [MediaMetadataRetriever] at a time on a single-threaded IO dispatcher; [close] dispatches `release()` onto the
 *   same dispatcher so an in-flight decode never loses its retriever underneath it.
 * - Target decode size scales from the video's upright aspect ratio so the *short* side fills the strip height cleanly.
 * - [nearest] returns the temporally closest already-decoded frame for the same URI so tiles stay filled and never
 *   stretch or flicker while sharper frames decode.
 */
internal class FilmstripCache(context: Context) {
    private val appContext = context.applicationContext
    private val decoding = Dispatchers.IO.limitedParallelism(1)
    private val cache = LruCache<FrameKey, ImageBitmap>(MAX_FRAMES)
    private val byUri = HashMap<String, MutableMap<Long, ImageBitmap>>()

    @Volatile
    private var closed = false
    private var openUri: String? = null
    private var retriever: MediaMetadataRetriever? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    /** Incremented on the main thread each time a new thumbnail lands in [cache], triggering a Canvas redraw. */
    var version by mutableIntStateOf(0)
        private set

    /** Temporally closest decoded frame already cached for [uri], or null if none exist yet. */
    fun nearest(uri: String, timeMs: Long): ImageBitmap? {
        synchronized(byUri) {
            val map = byUri[uri] ?: return null
            var best: ImageBitmap? = null
            var bestDist = Long.MAX_VALUE
            for ((t, bmp) in map) {
                val dist = abs(t - timeMs)
                if (dist < bestDist) {
                    bestDist = dist
                    best = bmp
                }
            }
            return best
        }
    }

    /**
     * Decodes a thumbnail near [timeMs] (keyframe when [precise] is false, exact frame when true) sized so its shorter
     * upright edge covers [stripHeightPx]. Returns immediately if already cached.
     */
    suspend fun load(uri: String, timeMs: Long, stripHeightPx: Int, precise: Boolean): ImageBitmap? {
        val key = FrameKey(uri, timeMs, precise)
        cache[key]?.let { return it }
        if (!precise) cache[FrameKey(uri, timeMs, precise = true)]?.let { return it }
        val decoded = try {
            withContext(decoding) {
                if (closed) return@withContext null
                val r = open(uri) ?: return@withContext null
                val (dstW, dstH) = targetBox(videoWidth, videoHeight, stripHeightPx)
                val option = if (precise) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                runCatching { r.getScaledFrameAtTime(timeMs * 1000L, option, dstW, dstH)?.asImageBitmap() }.getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null

        cache.put(key, decoded)
        synchronized(byUri) {
            val map = byUri.getOrPut(uri) { LinkedHashMap() }
            map[timeMs] = decoded
            while (map.size > MAX_FRAMES) {
                val firstKey = map.keys.firstOrNull() ?: break
                map.remove(firstKey)
            }
        }
        version++
        return decoded
    }

    /** Releases the retriever cleanly after any running decode completes (safe even if the UI scope was cancelled). */
    fun close() {
        closed = true
        decoding.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
            runCatching { retriever?.release() }
            retriever = null
            openUri = null
        }
        cache.evictAll()
        synchronized(byUri) { byUri.clear() }
    }

    private fun open(uri: String): MediaMetadataRetriever? {
        if (uri == openUri && retriever != null) return retriever
        runCatching { retriever?.release() }
        retriever = null
        openUri = null
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(appContext, uri.toUri())
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val turned = rot % 180 != 0
            videoWidth = if (turned) h else w
            videoHeight = if (turned) w else h
            retriever = r
            openUri = uri
            r
        } catch (_: Exception) {
            runCatching { r.release() }
            null
        }
    }

    private data class FrameKey(val uri: String, val timeMs: Long, val precise: Boolean)

    private companion object {
        const val MAX_FRAMES = 96
    }
}

/**
 * Computes `(dstW, dstH)` for `getScaledFrameAtTime` so the *shorter* upright edge fills [stripHeightPx] (capped at
 * 2× to avoid oversized decodes on ultra-wide panoramas).
 */
internal fun targetBox(videoWidth: Int, videoHeight: Int, stripHeightPx: Int): Pair<Int, Int> {
    val side = stripHeightPx.coerceAtLeast(32)
    if (videoWidth <= 0 || videoHeight <= 0) return side to side
    val short = min(videoWidth, videoHeight).toFloat()
    val scale = side / short
    val w = (videoWidth * scale).roundToInt().coerceIn(side, side * 2)
    val h = (videoHeight * scale).roundToInt().coerceIn(side, side * 2)
    return w to h
}
