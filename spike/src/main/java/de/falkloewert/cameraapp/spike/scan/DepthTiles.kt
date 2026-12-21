package de.falkloewert.cameraapp.spike.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Raw depth is sparse. Inspect the entire tile and keep the most confident valid observation. */
internal class DepthTiles(
    val width: Int,
    val height: Int,
    depth: ByteBuffer,
    private val depthRow: Int,
    private val depthPixel: Int,
    private val quality: ByteBuffer,
    private val qualityRow: Int,
    private val qualityPixel: Int,
) {
    private val distances = depth.order(ByteOrder.LITTLE_ENDIAN)
    private val depthBase = depth.position()
    private val qualityBase = quality.position()
    val step = (width / 40).coerceAtLeast(1)
    val columns = (width + step - 1) / step
    var bestX = 0
        private set
    var bestY = 0
        private set
    var inRange = 0
        private set
    var maxConfidence = 0
        private set

    /** Returns depth in mm, or zero. The selected pixel's actual coordinates are used for projection. */
    fun select(left: Int, top: Int): Int {
        var best = 0
        var score = 127
        val right = minOf(left + step, width)
        for (y in top until minOf(top + step, height)) {
            val row = depthBase + y * depthRow
            val confidenceRow = qualityBase + y * qualityRow
            for (x in left until right) {
                val mm = distances.getShort(row + x * depthPixel).toInt() and 0xffff
                if (mm !in 300..6000) continue
                inRange++
                val confidence = quality.get(confidenceRow + x * qualityPixel).toInt() and 255
                maxConfidence = maxOf(maxConfidence, confidence)
                if (confidence <= score) continue
                bestX = x
                bestY = y
                best = mm
                score = confidence
            }
        }
        return best
    }
}
