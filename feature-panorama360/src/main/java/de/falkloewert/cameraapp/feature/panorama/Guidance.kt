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
    val centered get() = within(4.0, 5.0)

    fun within(way: Double, turn: Double) = hypot(right, up) <= way && abs(roll) <= turn
}

/**
 * Way from the image center to the target along the image axes, so nothing jumps near the poles. The roll is measured
 * against the horizon, or with [alongMeridian] against the target picture: at the poles there is no horizon.
 */
internal fun Pose.errorTo(target: Pose, alongMeridian: Boolean = false): TargetError {
    val turn = wrap(target.yaw - yaw).rad()
    val (from, to) = pitch.rad() to target.pitch.rad()
    val side = cos(to) * sin(turn)
    val height = sin(to) * cos(from) - cos(to) * cos(turn) * sin(from)
    val ahead = sin(to) * sin(from) + cos(to) * cos(turn) * cos(from)
    val length = hypot(side, height)
    val angle = if (length < 1e-9) 0.0 else atan2(length, ahead).deg() / length
    val (s, c) = sin(roll.rad()) to cos(roll.rad())
    // Direction of the target's up axis, seen in the unrolled picture.
    val lean = if (alongMeridian) atan2(-sin(to) * sin(turn), sin(to) * sin(from) * cos(turn) + cos(to) * cos(from)).deg() else 0.0
    return TargetError((side * c - height * s) * angle, (side * s + height * c) * angle, wrap(roll - target.roll - lean))
}

/**
 * Fires as soon as the phone rests in the reticle: 150 ms within half a degree, with the focus settled. Who cannot
 * hold it that still, or whose focus keeps searching, is served after 600 ms in the reticle.
 */
internal class Dwell {
    private var entered = 0L
    private var rested = 0L
    private var rest: TargetError? = null
    private var previous = Long.MIN_VALUE

    fun ready(nanos: Long, error: TargetError, sharp: Boolean = true): Boolean {
        val fresh = previous != Long.MIN_VALUE && nanos - previous in 1..150_000_000L
        previous = nanos
        if (!error.centered) {
            rest = null
            return false
        }
        val anchor = rest
        if (anchor == null || !fresh) entered = nanos
        if (anchor == null || !fresh || hypot(error.right - anchor.right, error.up - anchor.up) > 0.5) {
            rest = error
            rested = nanos
        }
        return sharp && nanos - rested >= 150_000_000L || nanos - entered >= 600_000_000L
    }
}

/** One end of the photographed stretch: where that photo really looked, and how far the next one may be away. */
internal data class End(val angle: Double, val step: Double)

/** The photos taken so far always form one gapless stretch between two [End]s: yaw (unwrapped) or pitch, in degrees. */
internal data class Stretch(val count: Int, val low: End, val high: End) {
    val span get() = high.angle - low.angle
}

/** A place for the next photo, before or after the ones in the stretch. */
internal data class Goal(val pose: Pose, val before: Boolean = false)

/**
 * Plan of a series that begins at [start]. It grows at both ends: around the closed ring of a horizontal sweep, or up
 * and down on the line of a vertical one, by steps that depend on how near things are. The fixed [sphere] is taken in order.
 */
internal data class Sweep(
    val projection: Projection,
    val rotation: Int,
    val hfov: Double,
    val vfov: Double,
    val start: Pose,
    val sphere: List<Pose> = emptyList(),
) {
    private val vertical = projection == Projection.VERTICAL

    /**
     * Turning the phone also moves it, and that shifts near things against far ones. So close by the photos have to
     * be denser. [diopters] is the focus distance as 1/m, null where the camera doesn't tell. Tilting lifts the phone
     * by the length of an arm, so there the steps stay below what the stitcher has proven to bridge in a small kitchen.
     */
    fun step(diopters: Float?): Double =
        minOf(if (vertical) minOf(vfov * 0.6, 28.0) else hfov * 0.62, if (diopters == null) 32.0 else (45.0 - 24 * diopters).coerceIn(20.0, 45.0))

    fun error(now: Pose, goal: Pose) = now.errorTo(goal, vertical)

    /** [done] with the photo for [goal], which really looked at [pose]. */
    fun add(done: Stretch?, goal: Goal, pose: Pose, diopters: Float?): Stretch {
        val near = if (goal.before) done?.low else done?.high
        val angle = if (vertical) pose.pitch else (near?.angle ?: start.yaw).let { it + wrap(pose.yaw - it) }
        val end = End(angle, step(diopters))
        return when {
            done == null -> Stretch(1, end, end)
            goal.before -> Stretch(done.count + 1, end, done.high)
            else -> Stretch(done.count + 1, done.low, end)
        }
    }

    /** What may follow, the end after the stretch first. Empty when everything is covered. */
    fun next(done: Stretch?): List<Goal> {
        if (projection == Projection.SPHERE) return listOfNotNull(sphere.getOrNull(done?.count ?: 0)).map { Goal(it) }
        if (done == null) return listOf(Goal(start))
        val (low, high) = done.low to done.high
        if (vertical) return listOfNotNull(
            // Up to the zenith and down to the ground, the last photo looks exactly there.
            (90 - high.angle).takeIf { it > SLACK }?.let { Goal(Pose(start.yaw, high.angle + part(it, high.step))) },
            (low.angle + 90).takeIf { it > SLACK }?.let { Goal(Pose(start.yaw, low.angle - part(it, low.step)), before = true) },
        )
        val gap = 360 - done.span
        val step = minOf(low.step, high.step)
        fun goal(yaw: Double, before: Boolean) = Goal(Pose(wrap(yaw), start.pitch), before)
        return when {
            gap <= step + SLACK -> emptyList()
            gap <= 2 * step + SLACK -> listOf(goal(high.angle + gap / 2, false))
            else -> listOf(goal(high.angle + part(gap, high.step, 2), false), goal(low.angle - part(gap, low.step, 2), true))
        }
    }

    /** Equal steps to the end of [way], none longer than [step] (or hardly). */
    private fun part(way: Double, step: Double, least: Int = 1) = way / ceil((way - SLACK) / step).coerceAtLeast(least.toDouble())

    /** Degrees done of [total]. */
    fun covered(done: Stretch): Double =
        if (next(done).isEmpty()) total else minOf(done.low.step, done.high.step).let { it + done.span * (1 - it / total) }.coerceIn(0.0, total)

    val total get() = if (vertical) 180.0 else 360.0

    fun canFinish(done: Stretch?) = done != null && when (projection) {
        Projection.SPHERE -> done.count == sphere.size
        Projection.HORIZONTAL -> done.count >= 2
        Projection.VERTICAL -> done.count >= 2 && done.span + vfov * 0.8 > hfov + 8
    }

    private companion object {
        /** Aiming is only good to a few degrees. That much less overlap does no harm, one more photo would annoy. */
        const val SLACK = 5.0
    }
}

/** Reject an impossible calibrated FOV before offering a zoom step. */
internal fun validOptics(shortTangent: Double, zoom: Float): Boolean =
    zoom.isFinite() && zoom > 0 && shortTangent / zoom in 0.18..1.9

/** Highest first target. A vertical series may begin anywhere, even at the ceiling. */
internal fun startLimit(vertical: Boolean) = if (vertical) 90.0 else 30.0

/**
 * How far the picture is turned, at every tilt. Up to 75 degrees the horizon tells. Beyond, gravity hardly points
 * along the picture any more, so from there on the turn since then counts. The gyroscope feels it even at the pole.
 */
internal class RollSense {
    private var known: Pose? = null

    /** [facing] as in [Attitude.facing], the new zero for a phone that has been turned on purpose. */
    fun roll(now: Pose, facing: Double): Double {
        if (abs(now.pitch) <= 75) {
            known = now.copy(roll = 0.0)
            return now.roll
        }
        val roll = known?.let { now.errorTo(it, alongMeridian = true).roll }
        if (roll != null && abs(roll) <= 45) return roll
        known = Pose(facing, now.pitch)
        return 0.0
    }
}

/** Looking so steeply up or down that a horizon means nothing. Lets go later than it starts, so it doesn't flicker. */
internal fun overhead(pitch: Double, before: Boolean) = abs(pitch) > if (before) 62 else 68

/** Way to straight up or straight down, whichever is nearer. */
internal fun Pose.plumb(): TargetError = errorTo(Pose(yaw, if (pitch < 0) -90.0 else 90.0))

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
        return Sweep(Projection.SPHERE, rotation, h, v, targets.first(), targets)
    }
    return Sweep(if (portrait) Projection.HORIZONTAL else Projection.VERTICAL, rotation, h, v, start.copy(roll = 0.0))
}
