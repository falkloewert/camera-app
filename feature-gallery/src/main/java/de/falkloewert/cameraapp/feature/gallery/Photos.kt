package de.falkloewert.cameraapp.feature.gallery

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Tiles of the overview, kept in memory while the gallery is open. Failures are not kept. */
internal class Tiles(private val resolver: ContentResolver) {
    // A tenth of the heap: a few screens of tiles.
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cached(uri: String): Bitmap? = cache[uri]

    fun invalidate(uri: String) { cache.remove(uri) }

    /** Null if the medium cannot be read. A tile scrolled away stops loading. */
    suspend fun load(uri: Uri): Bitmap? = cached(uri.toString()) ?: withContext(loading) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            continuation.resumeWith(Result.success(runCatching { resolver.loadThumbnail(uri, Size(TILE_PX, TILE_PX), signal) }.getOrNull()))
        }
    }?.also { cache.put(uri.toString(), it) }

    private companion object {
        const val TILE_PX = 384
        val loading = Dispatchers.IO.limitedParallelism(4)
    }
}

/** A photo decoded for the screen; [size] is the file's own, upright like the [bitmap]. */
internal class LoadedPhoto(val bitmap: Bitmap, val size: IntSize)

/** The photo upright with its long side at most [longSide], so also a panorama of 170 megapixels fits the memory. Keeps the gain map of Ultra HDR. */
internal suspend fun loadPhoto(resolver: ContentResolver, uri: Uri, longSide: Int): LoadedPhoto = withContext(Dispatchers.IO) {
    var full = IntSize.Zero
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        full = IntSize(info.size.width, info.size.height)
        val shrink = longSide.toFloat() / max(full.width, full.height)
        if (shrink < 1f) {
            decoder.setTargetSize((full.width * shrink).roundToInt().coerceAtLeast(1), (full.height * shrink).roundToInt().coerceAtLeast(1))
        }
    }
    LoadedPhoto(bitmap, full)
}

/** A sharp part of a photo; [region] says which, in the upright photo's pixels. */
internal class Detail(val bitmap: Bitmap, val region: Region)

/** Reads parts of one photo in full resolution without ever decoding it whole. Close it when the photo leaves. */
internal class DetailReader(private val resolver: ContentResolver, private val uri: Uri) : AutoCloseable {
    private var decoder: BitmapRegionDecoder? = null
    private var orientation = ExifInterface.ORIENTATION_NORMAL
    private var closed = false

    /** [region] of the upright photo of [size], about as many pixels as its [shownWidth] on screen. Null if unreadable. */
    suspend fun read(region: Region, size: IntSize, shownWidth: Float): Detail? = withContext(reading) {
        val decoder = open() ?: return@withContext null
        val raw = region.inFile(size, orientation)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(region.width / shownWidth) }
        val part = runCatching { decoder.decodeRegion(Rect(raw.left, raw.top, raw.left + raw.width, raw.top + raw.height), options) }.getOrNull()
        part?.let { Detail(it.upright(orientation), region) }
    }

    private fun open(): BitmapRegionDecoder? {
        if (closed) return null
        decoder?.let { return it }
        return runCatching {
            orientation = resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
            resolver.openFileDescriptor(uri, "r")?.use { BitmapRegionDecoder.newInstance(it) }
        }.getOrNull().also { decoder = it }
    }

    /** In line with the reads, so none loses its decoder and the caller never waits for one. */
    override fun close() = reading.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
        closed = true
        decoder?.recycle()
        decoder = null
    }

    private companion object {
        val reading = Dispatchers.IO.limitedParallelism(1)
    }
}

/** Every [ratio] pixels of the file become one on screen: the power of two next to it, rather a little too sharp. */
internal fun sampleSize(ratio: Float): Int {
    var sample = 1
    while (ratio / (sample * 2) >= 0.75f) sample *= 2
    return sample
}

/** This part of the upright photo of [size] in the pixels of its file, which [orientation] (EXIF) turns upright. */
internal fun Region.inFile(size: IntSize, orientation: Int): Region {
    val fromRight = size.width - left - width
    val fromBottom = size.height - top - height
    return when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Region(fromRight, top, width, height)
        ExifInterface.ORIENTATION_ROTATE_180 -> Region(fromRight, fromBottom, width, height)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Region(left, fromBottom, width, height)
        ExifInterface.ORIENTATION_TRANSPOSE -> Region(top, left, height, width)
        ExifInterface.ORIENTATION_ROTATE_90 -> Region(top, fromRight, height, width)
        ExifInterface.ORIENTATION_TRANSVERSE -> Region(fromBottom, fromRight, height, width)
        ExifInterface.ORIENTATION_ROTATE_270 -> Region(fromBottom, left, height, width)
        else -> this
    }
}

private fun Bitmap.upright(orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply { setRotate(90f); postScale(1f, -1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        else -> return this
    }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}
