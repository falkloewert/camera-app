package de.falkloewert.cameraapp.v2

import android.content.Context
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

internal const val THUMBNAIL_PX = 256

private const val THUMBNAIL_CACHE_ENTRIES = 4

/**
 * Small LRU cache with in-flight request coalescing. Concurrent callers asking for the same key share one decode
 * on [scope] so a cancelled caller does not abort the load for other waiters; failures are never cached.
 */
internal class ThumbnailStore<T : Any>(
    private val maxEntries: Int = THUMBNAIL_CACHE_ENTRIES,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, T>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean = size > maxEntries
    }
    private val inFlight = HashMap<String, Deferred<Result<T>>>()

    suspend fun load(key: String, loader: suspend (String) -> T): Result<T> {
        val deferred = synchronized(lock) {
            cache[key]?.let { return Result.success(it) }
            inFlight.getOrPut(key) {
                scope.async {
                    try {
                        val value = loader(key)
                        synchronized(lock) {
                            cache[key] = value
                            inFlight.remove(key)
                        }
                        Result.success(value)
                    } catch (e: CancellationException) {
                        synchronized(lock) { inFlight.remove(key) }
                        throw e
                    } catch (t: Throwable) {
                        synchronized(lock) { inFlight.remove(key) }
                        Result.failure(t)
                    }
                }
            }
        }
        return deferred.await()
    }
}

/**
 * Shared decoded thumbnails for [CaptureFlight] and the last-capture button in [CameraScreen]: both observe the
 * same saved URI at the same time and reuse one decode instead of decoding the JPEG/MP4 twice in parallel.
 */
internal object ThumbnailCache {
    private val store = ThumbnailStore<ImageBitmap>()

    suspend fun loadThumbnail(context: Context, uri: String): Result<ImageBitmap> {
        val resolver = context.applicationContext.contentResolver
        return store.load(uri) { target ->
            resolver.loadThumbnail(target.toUri(), Size(THUMBNAIL_PX, THUMBNAIL_PX), null).asImageBitmap()
        }
    }
}
