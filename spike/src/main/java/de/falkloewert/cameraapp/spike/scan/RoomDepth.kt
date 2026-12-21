package de.falkloewert.cameraapp.spike.scan

import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.exceptions.NotYetAvailableException

internal class DepthStats {
    var unavailable = 0
    var inconsistent = 0
    var fresh = 0
    var inRange = 0L
    var strongest = 0
    var used = 0

    fun report() = "Tiefenbilder $fresh · fehlen $unavailable · unpassend $inconsistent" +
        "\nIm Bereich $inRange · beste Konfidenz $strongest · genutzt $used"
}

/** Raw depth is unrotated, in millimetres along -Z. Scale texture intrinsics, not viewfinder pixels. */
internal fun RoomMap.measure(frame: Frame, camera: Pose, eye: Point, time: Float, stats: DepthStats): Boolean {
    try {
        frame.acquireRawDepthImage16Bits().use { depth ->
            frame.acquireRawDepthConfidenceImage().use { confidence ->
                val w = depth.width
                val h = depth.height
                if (depth.timestamp != confidence.timestamp || confidence.width != w || confidence.height != h) {
                    stats.inconsistent++
                    return false
                }
                if (!fresh(depth.timestamp)) return false
                stats.fresh++
                val intrinsics = frame.camera.textureIntrinsics
                val (fx, fy) = intrinsics.focalLength
                val (cx, cy) = intrinsics.principalPoint
                val (iw, ih) = intrinsics.imageDimensions
                val d = depth.planes[0]
                val q = confidence.planes[0]
                val tiles = DepthTiles(w, h, d.buffer, d.rowStride, d.pixelStride, q.buffer, q.rowStride, q.pixelStride)
                val above = arrayOfNulls<RoomMap.Mark>(tiles.columns)
                val xyz = FloatArray(3)
                val local = FloatArray(3)
                var found = false
                for (top in 0 until h step tiles.step) {
                    var left: RoomMap.Mark? = null
                    var diagonal: RoomMap.Mark? = null
                    for (leftX in 0 until w step tiles.step) {
                        val mm = tiles.select(leftX, top)
                        var mark: RoomMap.Mark? = null
                        if (mm != 0) {
                            val x = tiles.bestX
                            val y = tiles.bestY
                            val z = mm * 0.001f
                            xyz[0] = ((x + 0.5f) * iw / w - cx) * z / fx
                            xyz[1] = (cy - (y + 0.5f) * ih / h) * z / fy
                            xyz[2] = -z
                            camera.transformPoint(xyz, 0, local, 0)
                            mark = observe(Point(local[0], local[1], local[2]), eye, time)
                            if (mark != null) found = true
                        }
                        val up = above[leftX / tiles.step]
                        connect(diagonal, left, up, time)
                        connect(left, up, mark, time)
                        above[leftX / tiles.step] = mark
                        diagonal = up
                        left = mark
                    }
                }
                stats.inRange += tiles.inRange
                stats.strongest = maxOf(stats.strongest, tiles.maxConfidence)
                if (found) stats.used++
                return found
            }
        }
    } catch (_: NotYetAvailableException) {
        stats.unavailable++
        return false
    }
}
