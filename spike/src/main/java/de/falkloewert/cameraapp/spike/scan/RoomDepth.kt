package de.falkloewert.cameraapp.spike.scan

import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteOrder

/** Raw depth is unrotated, in millimetres along -Z. Scale texture intrinsics, not viewfinder pixels. */
internal fun RoomMap.measure(frame: Frame, camera: Pose, eye: Point, time: Float): Boolean {
    try {
        frame.acquireRawDepthImage16Bits().use { depth ->
            frame.acquireRawDepthConfidenceImage().use { confidence ->
                if (depth.timestamp != confidence.timestamp || !fresh(depth.timestamp)) return false
                val w = depth.width
                val h = depth.height
                if (confidence.width != w || confidence.height != h) return false
                val intrinsics = frame.camera.textureIntrinsics
                val (fx, fy) = intrinsics.focalLength
                val (cx, cy) = intrinsics.principalPoint
                val (iw, ih) = intrinsics.imageDimensions
                val d = depth.planes[0]
                val q = confidence.planes[0]
                val distances = d.buffer.order(ByteOrder.LITTLE_ENDIAN)
                val quality = q.buffer
                val step = (w / 40).coerceAtLeast(1)
                val above = arrayOfNulls<RoomMap.Mark>((w + step - 1) / step)
                val xyz = FloatArray(3)
                val local = FloatArray(3)
                var found = false
                for (y in 0 until h step step) {
                    var left: RoomMap.Mark? = null
                    var diagonal: RoomMap.Mark? = null
                    for (x in 0 until w step step) {
                        val mm = distances.getShort(y * d.rowStride + x * d.pixelStride).toInt() and 0xffff
                        val score = quality.get(y * q.rowStride + x * q.pixelStride).toInt() and 0xff
                        var mark: RoomMap.Mark? = null
                        if (mm in 300..6000 && score >= 128) {
                            val z = mm * 0.001f
                            xyz[0] = ((x + 0.5f) * iw / w - cx) * z / fx
                            xyz[1] = (cy - (y + 0.5f) * ih / h) * z / fy
                            xyz[2] = -z
                            camera.transformPoint(xyz, 0, local, 0)
                            mark = observe(Point(local[0], local[1], local[2]), eye, time)
                            if (mark != null) found = true
                        }
                        val up = above[x / step]
                        connect(diagonal, left, up, time)
                        connect(left, up, mark, time)
                        above[x / step] = mark
                        diagonal = up
                        left = mark
                    }
                }
                return found
            }
        }
    } catch (_: NotYetAvailableException) {
        return false
    }
}
