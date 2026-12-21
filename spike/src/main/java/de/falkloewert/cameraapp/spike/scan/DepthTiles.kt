package de.falkloewert.cameraapp.spike.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Depth maps give one sample per tile. Prefer the pixel closest to the tile centre to keep the grid even. */
internal class DepthTiles(
    val width: Int,
    val height: Int,
    depth: ByteBuffer,
    private val depthRow: Int,
    private val depthPixel: Int,
) {
    private val distances = depth.order(ByteOrder.LITTLE_ENDIAN)
    private val depthBase = depth.position()
    val step = (width / 40).coerceAtLeast(1)
    val columns = (width + step - 1) / step
    var bestX = 0
        private set
    var bestY = 0
        private set
    var inRange = 0
        private set

    /** Returns depth in mm, or zero. The selected pixel's actual coordinates are used for projection. */
    fun select(left: Int, top: Int): Int {
        val right = minOf(left + step, width)
        val bottom = minOf(top + step, height)
        val centerX = (left + right) / 2
        val centerY = (top + bottom) / 2
        var best = 0
        var nearest = Int.MAX_VALUE
        for (y in top until bottom) {
            val row = depthBase + y * depthRow
            for (x in left until right) {
                val mm = distances.getShort(row + x * depthPixel).toInt() and 0xffff
                if (mm !in 300..6000) continue
                inRange++
                val distance = (x - centerX) * (x - centerX) + (y - centerY) * (y - centerY)
                if (distance >= nearest) continue
                bestX = x
                bestY = y
                best = mm
                nearest = distance
            }
        }
        return best
    }
}
