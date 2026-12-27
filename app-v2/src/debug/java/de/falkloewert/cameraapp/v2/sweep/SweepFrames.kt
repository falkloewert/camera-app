package de.falkloewert.cameraapp.v2.sweep

import android.graphics.Bitmap
import android.media.Image
import java.util.stream.IntStream

/** Turns the small camera frames upright, in colour for the picture and in grey for the movement. Reuses its memory. */
internal class SweepFrames(sensorWidth: Int, sensorHeight: Int, private val orientation: Int) {
    val width = sensorHeight
    val height = sensorWidth
    private val pixels = IntArray(width * height)
    /** In turns: the one before may still be painted from. */
    private val bitmaps = List(3) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
    private var turn = 0
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)

    fun read(image: Image): Pair<Bitmap, Gray> {
        val (py, pu, pv) = image.planes
        y = py.buffer.let { b -> (if (y.size == b.remaining()) y else ByteArray(b.remaining())).also(b::get) }
        u = pu.buffer.let { b -> (if (u.size == b.remaining()) u else ByteArray(b.remaining())).also(b::get) }
        v = pv.buffer.let { b -> (if (v.size == b.remaining()) v else ByteArray(b.remaining())).also(b::get) }
        val back = orientation == 270
        // Four parts at once, each in blocks that stay in the processor's cache: a frame has 33 ms for everything.
        val (yy, uu, vv) = Triple(y, u, v)
        val (yRow, yStep) = py.rowStride to py.pixelStride
        val (cRow, cStep) = pu.rowStride to pu.pixelStride
        IntStream.range(0, 4).parallel().forEach { part ->
            for (first in part * height / 4 until (part + 1) * height / 4 step BLOCK) {
                block(yy, uu, vv, yRow, yStep, cRow, cStep, first, minOf(first + BLOCK, (part + 1) * height / 4), pixels)
            }
        }
        val bitmap = bitmaps[turn++ % bitmaps.size]
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap to gray(pixels, width, height)
    }

    /** The upright rows [first] until [end]: a few columns of the sensor picture, read line by line. */
    @Suppress("LongParameterList")
    private fun block(y: ByteArray, u: ByteArray, v: ByteArray, yRow: Int, yStep: Int, cRow: Int, cStep: Int, first: Int, end: Int, out: IntArray) {
        val w = width; val h = height; val back = orientation == 270
        for (col in 0 until w) {
            val sy = if (back) col else w - 1 - col
            val yLine = sy * yRow
            val cLine = (sy shr 1) * cRow
            var at = first * w + col
            for (row in first until end) {
                val sx = if (back) h - 1 - row else row
                val l = (y[yLine + sx * yStep].toInt() and 255) shl 10
                val c = cLine + (sx shr 1) * cStep
                val cb = (u[c].toInt() and 255) - 128
                val cr = (v[c].toInt() and 255) - 128
                var r = (l + 1436 * cr) shr 10
                var g = (l - 352 * cb - 731 * cr) shr 10
                var b = (l + 1815 * cb) shr 10
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255
                out[at] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                at += w
            }
        }
    }

    companion object {
        private const val BLOCK = 32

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
