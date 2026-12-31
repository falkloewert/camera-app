package de.falkloewert.cameraapp.scan

import kotlin.math.*

internal class ScanBounds(
    val x: ClosedFloatingPointRange<Float>,
    val y: ClosedFloatingPointRange<Float>,
    val z: ClosedFloatingPointRange<Float>,
) {
    fun clamp(p: Point) = Point(p.x.coerceIn(x), p.y.coerceIn(y), p.z.coerceIn(z))
}

/** A visitor in the room. Without a roll angle the horizon always stays level. Yaw zero looks along -Z, positive turns left. */
internal data class ScanPose(val eye: Point, val yaw: Float, val pitch: Float) {
    val forward get() = Point(-sin(yaw) * cos(pitch), sin(pitch), -cos(yaw) * cos(pitch))
    val right get() = Point(cos(yaw), 0f, -sin(yaw))
    val up get() = Point(sin(yaw) * sin(pitch), cos(pitch), cos(yaw) * sin(pitch))

    fun turn(left: Float, up: Float) = copy(yaw = yaw + left, pitch = (pitch + up).coerceIn(-MAX_PITCH, MAX_PITCH))

    /** Along the picture: to the right, up and into it. */
    fun shift(dx: Float, dy: Float, ahead: Float) = copy(eye = eye.plus(right, dx).plus(up, dy).plus(forward, ahead))

    /** On the level, however far one looks up or down. */
    fun walk(sideways: Float, ahead: Float, rise: Float) =
        copy(eye = eye.plus(right, sideways).plus(Point(-sin(yaw), 0f, -cos(yaw)), ahead).plus(Point(0f, 1f, 0f), rise))

    private fun Point.plus(axis: Point, amount: Float) = Point(x + axis.x * amount, y + axis.y * amount, z + axis.z * amount)

    companion object {
        private const val MAX_PITCH = 1.5f

        fun looking(eye: Point, direction: Point) =
            ScanPose(eye, atan2(-direction.x, -direction.z), atan2(direction.y, hypot(direction.x, direction.z)).coerceIn(-MAX_PITCH, MAX_PITCH))
    }
}
