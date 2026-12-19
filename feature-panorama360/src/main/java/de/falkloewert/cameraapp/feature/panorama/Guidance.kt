package de.falkloewert.cameraapp.feature.panorama

import kotlin.math.*

internal enum class Projection(val abi: Int) { HORIZONTAL(0), VERTICAL(1), SPHERE(2) }

internal data class Pose(val yaw: Double, val pitch: Double, val roll: Double = 0.0)

internal fun wrap(angle: Double) = (angle + 180.0).mod(360.0) - 180.0
private fun Double.rad() = Math.toRadians(this)
private fun Double.deg() = Math.toDegrees(this)

/** Android's row-major device -> east/north/up rotation. Freeze the JPEG's up axis for the whole sweep. */
internal class Attitude(private val matrix: FloatArray, val nanos: Long) {
    // Surface quarter turns, including reverse portrait and both landscape directions.
    val rotation: Int get() = if (abs(matrix[6]) > abs(matrix[7])) {
        if (matrix[6] > 0) 1 else 3
    } else if (matrix[7] > 0) 0 else 2

    fun pose(rotation: Int, front: Boolean): Pose {
        val sign = if (front) 1.0 else -1.0
        val yaw = atan2(sign * matrix[2], sign * matrix[5])
        val pitch = asin((sign * matrix[8]).coerceIn(-1.0, 1.0))
        // Project the image's up vector onto the unrolled camera right/up basis. Front JPEGs
        // are unmirrored, even though CameraX mirrors the front preview.
        val column = rotation % 2
        val upSign = if (rotation < 2) 1.0 else -1.0
        val east = matrix[1 - column] * upSign
        val north = matrix[4 - column] * upSign
        val up = matrix[7 - column] * upSign
        val right = east * cos(yaw) - north * sin(yaw)
        val vertical = up * cos(pitch) - sin(pitch) * (east * sin(yaw) + north * cos(yaw))
        return Pose(yaw.deg(), pitch.deg(), atan2(right, vertical).deg())
    }
}

internal data class TargetError(val right: Double, val up: Double, val roll: Double) {
    val centered get() = hypot(right, up) <= 2.8 && abs(roll) <= 5.0
}

internal fun Pose.errorTo(target: Pose) = TargetError(
    wrap(target.yaw - yaw) * cos(target.pitch.rad()), target.pitch - pitch, wrap(roll - target.roll),
)

/** A target must stay in the reticle over several fresh sensor readings, never a single pass through it. */
internal class Dwell {
    private var start: Long? = null
    private var previous: Long? = null
    fun ready(nanos: Long, error: TargetError): Boolean {
        if (!error.centered || previous?.let { nanos - it !in 1..150_000_000L } == true) start = null
        previous = nanos
        if (!error.centered) return false
        val since = start ?: nanos.also { start = it }
        return nanos - since >= 350_000_000L
    }
}

internal data class Sweep(
    val projection: Projection,
    val rotation: Int,
    val hfov: Double,
    val vfov: Double,
    val targets: List<Pose>,
) {
    fun canFinish(count: Int) = when (projection) {
        Projection.SPHERE -> count == targets.size
        Projection.HORIZONTAL -> count in 2..targets.size
        Projection.VERTICAL -> count in 2..targets.size &&
            targets[count - 1].pitch - targets.first().pitch + vfov * 0.8 > hfov + 8
    }
}

/** Reject an impossible calibrated FOV before offering a zoom step. */
internal fun validOptics(shortTangent: Double, zoom: Float): Boolean =
    zoom.isFinite() && zoom > 0 && shortTangent / zoom in 0.18..1.9

/** Short-side tangent of the 4:3 half-angle comes from the main sensor width and focal length. */
internal fun planSweep(
    sphere: Boolean,
    rotation: Int,
    naturalLandscape: Boolean,
    startYaw: Double,
    shortTangent: Double,
    zoom: Float,
): Sweep {
    require(rotation in 0..3 && startYaw.isFinite() && validOptics(shortTangent, zoom))
    val portrait = (rotation % 2 == 0) != naturalLandscape
    val short = 2 * atan(shortTangent / zoom).deg()
    val long = 2 * atan(shortTangent * 4 / 3 / zoom).deg()
    val h = if (portrait) short else long
    val v = if (portrait) long else short
    val projection = when {
        sphere -> Projection.SPHERE
        portrait -> Projection.HORIZONTAL
        else -> Projection.VERTICAL
    }
    val targets = buildList<Pose> {
        fun ring(pitch: Double, reverse: Boolean = false) {
            // Smaller circles towards the poles. Use the wider edge of each latitude band
            // to keep neighboring photos overlapping there as well as along the equator.
            val latitude = (abs(pitch) - v * 0.32).coerceAtLeast(0.0)
            val count = ceil(360 * cos(latitude.rad()) / (h * 0.62)).toInt().coerceAtLeast(4)
            val origin = lastOrNull()?.yaw ?: startYaw
            repeat(count) { i -> add(Pose(wrap(origin + (if (reverse) -360.0 else 360.0) * i / count), pitch)) }
        }
        when (projection) {
            Projection.HORIZONTAL -> ring(0.0)
            Projection.VERTICAL -> {
                val end = 90 - v * 0.36
                val steps = ceil(2 * end / (v * 0.6)).toInt()
                repeat(steps + 1) { add(Pose(startYaw, -end + 2 * end * it / steps)) }
            }
            Projection.SPHERE -> {
                ring(0.0)
                val end = 90 - short * 0.35
                val rows = ceil(end / (v * 0.58)).toInt()
                for (direction in listOf(1, -1)) {
                    for (i in 1..rows) ring(direction * end * i / rows, reverse = i % 2 == 1)
                }
            }
        }
    }
    return Sweep(projection, rotation, h, v, targets)
}
