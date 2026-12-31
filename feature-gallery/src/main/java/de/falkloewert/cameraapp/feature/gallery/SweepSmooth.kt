package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Direction and kept raw folder of a saved sweep; only newer captures have a folder for neighbor blending. */
internal data class SweepMeta(val angle: Float, val dir: String?)

internal fun sweepMeta(context: Context, displayName: String): SweepMeta {
    val text = runCatching { File(context.filesDir, "sweep-meta/$displayName").readText().trim() }.getOrNull() ?: return SweepMeta(0f, null)
    runCatching {
        val json = JSONObject(text)
        return SweepMeta(json.optDouble("angle", 0.0).toFloat(), json.optString("dir").takeIf { it.isNotEmpty() })
    }
    return SweepMeta(text.toFloatOrNull() ?: 0f, null)
}

/**
 * Smooths the stripes of a sweep along its motion direction. [level] 1..3 widens the averaging window; 0 returns the
 * source unchanged. Runs on a background dispatcher; the bitmap is for looking, nothing is saved.
 */
internal fun smoothSweep(source: Bitmap, level: Int, angleDeg: Float): Bitmap {
    val radius = when (level.coerceIn(0, 3)) {
        0 -> return source
        1 -> 2
        2 -> 5
        else -> 9
    }
    val readable = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
    val w = readable.width
    val h = readable.height
    val src = IntArray(w * h)
    readable.getPixels(src, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    val rad = Math.toRadians(angleDeg.toDouble())
    val dx = cos(rad)
    val dy = sin(rad)
    if (abs(dx) >= 0.9) {
        // Nearly horizontal: prefix sums per row.
        val span = radius
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var r = 0; var g = 0; var b = 0; var n = 0
            for (k in -span..span) {
                val c = src[row + k.coerceIn(0, w - 1)]
                a += (c ushr 24) and 255; r += (c ushr 16) and 255; g += (c ushr 8) and 255; b += c and 255; n++
            }
            for (x in 0 until w) {
                out[row + x] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                val add = src[row + (x + span + 1).coerceIn(0, w - 1)]
                val sub = src[row + (x - span).coerceIn(0, w - 1)]
                a += ((add ushr 24) and 255) - ((sub ushr 24) and 255)
                r += ((add ushr 16) and 255) - ((sub ushr 16) and 255)
                g += ((add ushr 8) and 255) - ((sub ushr 8) and 255)
                b += (add and 255) - (sub and 255)
            }
        }
    } else if (abs(dy) >= 0.9) {
        val span = radius
        for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0; var n = 0
            for (k in -span..span) {
                val c = src[k.coerceIn(0, h - 1) * w + x]
                a += (c ushr 24) and 255; r += (c ushr 16) and 255; g += (c ushr 8) and 255; b += c and 255; n++
            }
            for (y in 0 until h) {
                out[y * w + x] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                val add = src[(y + span + 1).coerceIn(0, h - 1) * w + x]
                val sub = src[(y - span).coerceIn(0, h - 1) * w + x]
                a += ((add ushr 24) and 255) - ((sub ushr 24) and 255)
                r += ((add ushr 16) and 255) - ((sub ushr 16) and 255)
                g += ((add ushr 8) and 255) - ((sub ushr 8) and 255)
                b += (add and 255) - (sub and 255)
            }
        }
    } else {
        val span = radius.coerceAtMost(5)
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0; var n = 0
            for (k in -span..span) {
                val sx = (x + k * dx).roundToInt().coerceIn(0, w - 1)
                val sy = (y + k * dy).roundToInt().coerceIn(0, h - 1)
                val c = src[sy * w + sx]
                a += (c ushr 24) and 255; r += (c ushr 16) and 255; g += (c ushr 8) and 255; b += c and 255; n++
            }
            out[y * w + x] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}
