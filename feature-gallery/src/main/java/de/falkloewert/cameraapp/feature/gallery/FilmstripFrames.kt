package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.media.MediaMetadataRetriever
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
 * Serial thumbnail decoder and single-map access-ordered LRU cache for the *active* video's floating filmstrip.
 *
 * - Keyed by fixed video-time tile index `k` (`tile k` covers `[k * tileDurationMs, (k + 1) * tileDurationMs]`) so
 *   tiles glide smoothly with the video instead of swapping content in place.
 * - One single `LinkedHashMap` in access order (evicts oldest-used, cleared on URI or tile-duration change) so cache
 *   and lookup can never diverge or retain stale videos.
 * - [nearest] only falls back to neighbors within [MAX_NEAREST_MS] so wrong distant frames never appear.
 * - [close] dispatches `retriever.release()` onto the same serial IO dispatcher (mirroring [DetailReader]).
 */
internal class FilmstripCache(context: Context) {
    private val appContext = context.applicationContext
    private val decoding = Dispatchers.IO.limitedParallelism(1)

    private val lock = Any()
    private var cachedUri: String? = null
    private var cachedTileMs: Long = 0L
    private val tiles = object : LinkedHashMap<Int, CachedTile>(MAX_TILES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CachedTile>): Boolean = size > MAX_TILES
    }

    @Volatile
    private var closed = false
    private var openUri: String? = null
    private var retriever: MediaMetadataRetriever? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    /** Incremented on the main thread when a new frame arrives, triggering a Canvas redraw. */
    var version by mutableIntStateOf(0)
        private set

    /** Switches cache scope to `(uri, tileDurationMs)`, discarding tiles of any previous video or tile grid. */
    fun bind(uri: String, tileDurationMs: Long) {
        synchronized(lock) {
            if (cachedUri == uri && cachedTileMs == tileDurationMs) return
            cachedUri = uri
            cachedTileMs = tileDurationMs
            tiles.clear()
        }
    }

    /**
     * Returns the decoded frame for [tileIndex] or the temporally closest cached neighbor within [MAX_NEAREST_MS],
     * or null if none exist nearby (tile stays dark rather than showing a distant frame).
     */
    fun nearest(uri: String, tileDurationMs: Long, tileIndex: Int): ImageBitmap? {
        if (tileDurationMs <= 0L) return null
        val maxStep = (MAX_NEAREST_MS / tileDurationMs).toInt().coerceAtLeast(1)
        synchronized(lock) {
            if (cachedUri != uri || cachedTileMs != tileDurationMs) return null
            tiles[tileIndex]?.let { return it.image }
            var best: ImageBitmap? = null
            var bestDist = Int.MAX_VALUE
            for ((k, entry) in tiles) {
                val dist = abs(k - tileIndex)
                if (dist <= maxStep && dist < bestDist) {
                    bestDist = dist
                    best = entry.image
                }
            }
            return best
        }
    }

    /**
     * Decodes tile [tileIndex] centered at [timeMs] (keyframe when [precise] is false, exact frame when true) sized so
     * its shorter upright side covers [stripHeightPx].
     */
    suspend fun load(
        uri: String,
        tileDurationMs: Long,
        tileIndex: Int,
        timeMs: Long,
        stripHeightPx: Int,
        precise: Boolean,
    ): ImageBitmap? {
        synchronized(lock) {
            if (cachedUri == uri && cachedTileMs == tileDurationMs) {
                val existing = tiles[tileIndex]
                if (existing != null && (!precise || existing.precise)) return existing.image
            }
        }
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

        val stored = synchronized(lock) {
            if (cachedUri != uri || cachedTileMs != tileDurationMs) return@synchronized false
            val current = tiles[tileIndex]
            if (current != null && current.precise && !precise) return@synchronized false
            tiles[tileIndex] = CachedTile(decoded, precise)
            true
        }
        if (stored) version++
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
        synchronized(lock) {
            tiles.clear()
            cachedUri = null
            cachedTileMs = 0L
        }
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

    private class CachedTile(val image: ImageBitmap, val precise: Boolean)

    private companion object {
        const val MAX_TILES = 96
        const val MAX_NEAREST_MS = 1_500L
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
