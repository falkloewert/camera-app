package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Blend widths in output pixels for the three neighbor-photo blend levels. */
internal val BLEND_BANDS = floatArrayOf(0f, 8f, 18f, 34f)

/**
 * Builds the neighbor-photo blend at [level] (1..3) from the kept full frames and keeps the result in the cache so
 * switching back is instant. Rendered at a screen-friendly size; the caller scales it to its photo size.
 */
internal suspend fun sweepBlend(
    context: Context,
    captureName: String,
    dir: String,
    level: Int,
    targetW: Int,
    targetH: Int,
    onProgress: ((Float) -> Unit)? = null,
): Bitmap? {
    if (level !in 1..3) return null
    val folder = File(dir)
    if (!File(folder, "way.csv").isFile || !File(folder, "frames.csv").isFile) return null
    val cache = File(context.cacheDir, "sweep-blends/$captureName-$level.jpg")
    val stored = if (cache.isFile) BitmapFactory.decodeFile(cache.path) else null
    val rendered = stored ?: withContext(Dispatchers.Default) {
        runCatching {
            val bitmap = SweepFull.rebuild(folder, maxPixels = 2_000_000, maxSide = 2200, blendBand = BLEND_BANDS[level]) { done, total ->
                onProgress?.invoke(done.toFloat() / total.coerceAtLeast(1))
            }
            runCatching {
                cache.parentFile?.mkdirs()
                cache.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out) }
            }
            bitmap
        }.getOrNull()
    } ?: return null
    if (rendered.width == targetW && rendered.height == targetH) return rendered
    val scaled = Bitmap.createScaledBitmap(rendered, targetW, targetH, true)
    if (scaled !== rendered && stored == null) rendered.recycle()
    return scaled
}
