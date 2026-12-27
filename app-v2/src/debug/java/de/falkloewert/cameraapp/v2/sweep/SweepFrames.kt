package de.falkloewert.cameraapp.v2.sweep

import android.graphics.Bitmap
import android.media.Image
import java.util.stream.IntStream

/** Turns the small camera frames upright, in colour for the picture and in grey for the movement. Reuses its memory. */
internal class SweepFrames(sensorWidth: Int, sensorHeight: Int, private val orientation: Int) {
    val width = sensorHeight
    val height = sensorWidth
    private val pixels = IntArray(width * height)
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)

    fun read(image: Image): Pair<Bitmap, Gray> {
        val (py, pu, pv) = image.planes
        y = py.buffer.let { b -> (if (y.size == b.remaining()) y else ByteArray(b.remaining())).also(b::get) }
        u = pu.buffer.let { b -> (if (u.size == b.remaining()) u else ByteArray(b.remaining())).also(b::get) }
        v = pv.buffer.let { b -> (if (v.size == b.remaining()) v else ByteArray(b.remaining())).also(b::get) }
        val back = orientation == 270
        // Four parts at once: a frame has 33 ms for everything.
        IntStream.range(0, 4).parallel().forEach { part -> for (row in part * height / 4 until (part + 1) * height / 4) {
            val sx = if (back) height - 1 - row else row
            val cx = (sx shr 1) * pu.pixelStride
            var at = row * width
            for (col in 0 until width) {
                val sy = if (back) col else width - 1 - col
                val l = (y[sy * py.rowStride + sx * py.pixelStride].toInt() and 255) shl 10
                val c = (sy shr 1) * pu.rowStride + cx
                val cb = (u[c].toInt() and 255) - 128
                val cr = (v[c].toInt() and 255) - 128
                var r = (l + 1436 * cr) shr 10
                var g = (l - 352 * cb - 731 * cr) shr 10
                var b = (l + 1815 * cb) shr 10
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255
                pixels[at++] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
        } }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap to gray(pixels, width, height)
    }

    companion object {
        /** About a hundred pixels wide; green stands for the brightness. */
        fun gray(pixels: IntArray, width: Int, height: Int): Gray {
            val n = (width / 100).coerceAtLeast(1)
            val out = Gray(width / n, height / n)
            for (gy in 0 until out.height) for (gx in 0 until out.width) {
                var sum = 0
                for (dy in 0 until n) {
                    val at = (gy * n + dy) * width + gx * n
                    for (dx in 0 until n) sum += (pixels[at + dx] shr 8) and 255
                }
                out.v[gy * out.width + gx] = sum.toFloat() / (n * n)
            }
            return out
        }
    }
}
