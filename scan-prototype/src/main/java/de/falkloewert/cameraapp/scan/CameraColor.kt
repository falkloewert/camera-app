package de.falkloewert.cameraapp.scan

import java.nio.ByteBuffer

/** The three planes may have different strides and share a backing array on Android. */
internal class Channel(private val bytes: ByteBuffer, private val row: Int, private val step: Int) {
    fun at(x: Int, y: Int) = bytes[bytes.position() + y * row + x * step].toInt() and 255
}

internal fun yuvColor(luma: Int, cb: Int, cr: Int): Int {
    val y = 298 * (luma - 16) + 128
    val u = cb - 128
    val v = cr - 128
    val r = ((y + 409 * v) shr 8).coerceIn(0, 255)
    val g = ((y - 100 * u - 208 * v) shr 8).coerceIn(0, 255)
    val b = ((y + 516 * u) shr 8).coerceIn(0, 255)
    return (r shl 16) or (g shl 8) or b
}

/** Texture coordinates (0,0), (1,0) and (0,1) transformed by the frame into CPU image pixels. */
internal class CameraColor(
    private val width: Int, private val height: Int, private val axes: FloatArray,
    private val y: Channel, private val u: Channel, private val v: Channel,
) {
    fun sample(s: Float, t: Float): Int {
        val x = (axes[0] + s * (axes[2] - axes[0]) + t * (axes[4] - axes[0])).toInt().coerceIn(0, width - 1)
        val row = (axes[1] + s * (axes[3] - axes[1]) + t * (axes[5] - axes[1])).toInt().coerceIn(0, height - 1)
        return yuvColor(y.at(x, row), u.at(x / 2, row / 2), v.at(x / 2, row / 2))
    }
}
