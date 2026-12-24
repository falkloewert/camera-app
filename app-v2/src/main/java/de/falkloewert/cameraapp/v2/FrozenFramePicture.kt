package de.falkloewert.cameraapp.v2

import android.graphics.Bitmap
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt

/** Longest edge of the pre-blurred frozen preview frame: tiny so downscale + box blur finish in ~1 ms off-thread. */
internal const val FROZEN_CAPTURE_MAX_EDGE = 128
private const val FROZEN_BLUR_RADIUS = 2
private const val FROZEN_BLUR_PASSES = 2

/** Target dimensions preserving aspect ratio with the longest edge capped at [maxEdge]. */
internal fun scaledDimensions(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return maxOf(1, width) to maxOf(1, height)
    val edge = maxOf(width, height)
    if (edge <= maxEdge) return width to height
    val scale = maxEdge.toFloat() / edge
    return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
}

/**
 * In-place separable box blur on an ARGB [pixels] buffer with clamped edges. Running [passes] iterations of a
 * small [radius] on a ~128 px thumbnail produces a soft pre-blurred image in < 1 ms on `Dispatchers.Default` and
 * avoids a live GPU RenderEffect blur on every animation frame.
 */
internal fun boxBlurArgb(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int = 1) {
    if (width <= 0 || height <= 0 || radius <= 0 || passes <= 0 || pixels.size < width * height) return
    val window = 2 * radius + 1
    val half = window / 2
    val temp = IntArray(width * height)
    repeat(passes) {
        for (y in 0 until height) {
            val row = y * width
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dx in -radius..radius) {
                val p = pixels[row + dx.coerceIn(0, width - 1)]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until width) {
                temp[row + x] = (((aSum + half) / window) shl 24) or
                    (((rSum + half) / window) shl 16) or
                    (((gSum + half) / window) shl 8) or
                    ((bSum + half) / window)
                val outP = pixels[row + (x - radius).coerceIn(0, width - 1)]
                val inP = pixels[row + (x + radius + 1).coerceIn(0, width - 1)]
                aSum += ((inP ushr 24) and 0xFF) - ((outP ushr 24) and 0xFF)
                rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
        for (x in 0 until width) {
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dy in -radius..radius) {
                val p = temp[dy.coerceIn(0, height - 1) * width + x]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until height) {
                pixels[y * width + x] = (((aSum + half) / window) shl 24) or
                    (((rSum + half) / window) shl 16) or
                    (((gSum + half) / window) shl 8) or
                    ((bSum + half) / window)
                val outP = temp[(y - radius).coerceIn(0, height - 1) * width + x]
                val inP = temp[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                aSum += ((inP ushr 24) and 0xFF) - ((outP ushr 24) and 0xFF)
                rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }
}

/** True when a captured preview frame is already at or below the pre-blurred target size. */
internal fun isFrozenCaptureSized(width: Int, height: Int): Boolean =
    width > 0 && height > 0 && maxOf(width, height) <= FROZEN_CAPTURE_MAX_EDGE

/** Compose may still be drawing [picture], even if createScaledBitmap returns the original. */
internal fun prepareFrozenFrame(picture: Bitmap): ImageBitmap {
    val (width, height) = scaledDimensions(picture.width, picture.height, FROZEN_CAPTURE_MAX_EDGE)
    val scaled = if (width == picture.width && height == picture.height) {
        picture
    } else {
        Bitmap.createScaledBitmap(picture, width, height, true)
    }
    val pixels = IntArray(width * height)
    scaled.getPixels(pixels, 0, width, 0, 0, width, height)
    if (scaled !== picture) scaled.recycle()
    boxBlurArgb(pixels, width, height, radius = FROZEN_BLUR_RADIUS, passes = FROZEN_BLUR_PASSES)
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
