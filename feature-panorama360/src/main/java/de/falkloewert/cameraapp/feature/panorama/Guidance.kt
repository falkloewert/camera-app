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

    /** Looking almost straight up or down says nothing about how the phone is held, keep what was known [before]. */
    fun rotation(before: Int): Int = if (hypot(matrix[6], matrix[7]) < 0.35f) before else rotation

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

    /** Compass direction the user faces. Unlike the yaw it stays put when the camera points at the ceiling. */
    fun facing(rotation: Int, front: Boolean): Double {
        val (yaw, pitch, roll) = pose(rotation, front)
        // Level part of the viewing direction, tilted back from the image's up axis.
        val turned = atan2(-sin(roll.rad()) * sin(pitch.rad()), cos(pitch.rad()).pow(2) + sin(pitch.rad()).pow(2) * cos(roll.rad()))
        return wrap(yaw + turned.deg())
    }
}

internal data class TargetError(val right: Double, val up: Double, val roll: Double) {
    val centered get() = hypot(right, up) <= 2.8 && abs(roll) <= 5.0
}

/** Way from the image center to the target along the image axes, so nothing jumps near the poles. */
internal fun Pose.errorTo(target: Pose): TargetError {
    val turn = wrap(target.yaw - yaw).rad()
    val (from, to) = pitch.rad() to target.pitch.rad()
    val side = cos(to) * sin(turn)
    val height = sin(to) * cos(from) - cos(to) * cos(turn) * sin(from)
    val ahead = sin(to) * sin(from) + cos(to) * cos(turn) * cos(from)
    val length = hypot(side, height)
    val angle = if (length < 1e-9) 0.0 else atan2(length, ahead).deg() / length
    val (s, c) = sin(roll.rad()) to cos(roll.rad())
    return TargetError((side * c - height * s) * angle, (side * s + height * c) * angle, wrap(roll - target.roll))
}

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

/**
 * All targets of a series. The photos taken always form one gapless stretch of [targets], beginning at [start].
 * It grows at both ends: on the closed ring of a horizontal sweep, or up and down on the line of a vertical one.
 * A sphere is taken strictly in order.
 */
internal data class Sweep(
    val projection: Projection,
    val rotation: Int,
    val hfov: Double,
    val vfov: Double,
    val targets: List<Pose>,
    val start: Int = 0,
) {
    /** Indices that may follow the stretch of [count] photos beginning at [from], both may leave the ring's range. */
    fun next(from: Int, count: Int): List<Int> = when {
        count == 0 -> listOf(start)
        count == targets.size -> emptyList()
        projection == Projection.SPHERE -> listOf(count)
        projection == Projection.HORIZONTAL -> listOf(from + count, from - 1).distinctBy { it.mod(targets.size) }
        else -> listOf(from + count, from - 1).filter { it in targets.indices }
    }

    fun target(index: Int) = targets[index.mod(targets.size)]

    fun canFinish(from: Int, count: Int) = when (projection) {
        Projection.SPHERE -> count == targets.size
        Projection.HORIZONTAL -> count >= 2
        Projection.VERTICAL -> count >= 2 && target(from + count - 1).pitch - target(from).pitch + vfov * 0.8 > hfov + 8
    }
}

/** Reject an impossible calibrated FOV before offering a zoom step. */
internal fun validOptics(shortTangent: Double, zoom: Float): Boolean =
    zoom.isFinite() && zoom > 0 && shortTangent / zoom in 0.18..1.9

/** Last useful camera pitch of a vertical sweep, the frame then reaches past the pole. */
private fun poleStop(vfov: Double) = 90 - vfov * 0.36

/** Highest first target. Vertical series may be started beyond it, the first dot then waits a little lower. */
internal fun startLimit(vertical: Boolean, shortTangent: Double, zoom: Float): Double =
    if (vertical) poleStop(2 * atan(shortTangent / zoom).deg()) else 30.0

/** Wider lenses could turn further, but near objects then shift too much from photo to photo. */
private const val MAX_STEP = 32.0

/** Level line of the guided viewfinder: snaps at 1 degree, lets go above 2.5 (DESIGN-SYSTEM 6.2). */
internal fun levelled(roll: Double, before: Boolean) = abs(roll) <= if (before) 2.5 else 1.0

/**
 * A horizontal sweep keeps the start pitch all around, a vertical one reaches from pole to pole through the start.
 * Short-side tangent of the 4:3 half-angle comes from the main sensor width and focal length.
 */
internal fun planSweep(
    sphere: Boolean,
    rotation: Int,
    naturalLandscape: Boolean,
    start: Pose,
    shortTangent: Double,
    zoom: Float,
): Sweep {
    require(rotation in 0..3 && start.yaw.isFinite() && start.pitch.isFinite() && validOptics(shortTangent, zoom))
    val portrait = (rotation % 2 == 0) != naturalLandscape
    val short = 2 * atan(shortTangent / zoom).deg()
    val long = 2 * atan(shortTangent * 4 / 3 / zoom).deg()
    val h = if (portrait) short else long
    val v = if (portrait) long else short
    val targets = mutableListOf<Pose>()
    fun ring(pitch: Double, maxStep: Double, reverse: Boolean = false) {
        // Smaller circles towards the poles. Use the wider edge of each latitude band
        // to keep neighboring photos overlapping there as well as along the equator.
        val latitude = (abs(pitch) - v * 0.32).coerceAtLeast(0.0)
        val count = ceil(360 * cos(latitude.rad()) / maxStep).toInt().coerceAtLeast(4)
        val origin = targets.lastOrNull()?.yaw ?: start.yaw
        repeat(count) { i -> targets += Pose(wrap(origin + (if (reverse) -360.0 else 360.0) * i / count), pitch) }
    }
    if (sphere) {
        ring(0.0, h * 0.62)
        val end = 90 - short * 0.35
        val rows = ceil(end / (v * 0.58)).toInt()
        for (side in listOf(1, -1)) {
            for (i in 1..rows) ring(side * end * i / rows, h * 0.62, reverse = i % 2 == 1)
        }
        return Sweep(Projection.SPHERE, rotation, h, v, targets)
    }
    if (portrait) {
        ring(start.pitch, minOf(h * 0.62, MAX_STEP))
        return Sweep(Projection.HORIZONTAL, rotation, h, v, targets)
    }
    val stop = poleStop(v)
    val pitch = start.pitch.coerceIn(-stop, stop)
    fun steps(way: Double) = if (way < v * 0.1) 0 else ceil(way / minOf(v * 0.6, MAX_STEP)).toInt()
    val (down, up) = steps(pitch + stop) to steps(stop - pitch)
    for (i in down downTo 1) targets += Pose(start.yaw, pitch - (pitch + stop) * i / down)
    targets += Pose(start.yaw, pitch)
    for (i in 1..up) targets += Pose(start.yaw, pitch + (stop - pitch) * i / up)
    return Sweep(Projection.VERTICAL, rotation, h, v, targets, down)
}
