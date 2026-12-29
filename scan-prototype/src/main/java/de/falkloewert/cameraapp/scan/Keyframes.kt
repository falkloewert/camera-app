package de.falkloewert.cameraapp.scan

import kotlin.math.*

internal const val MAX_VIEWS = 24
internal const val MIN_VIEWS = 5

/** Rotation columns in the room anchor frame, camera looks along -Z. */
internal class LensPose(val eye: Point, val right: Point, val up: Point, val back: Point) {
    fun world(x: Float, y: Float, depth: Float) = Point(
        eye.x + right.x * x + up.x * y - back.x * depth,
        eye.y + right.y * x + up.y * y - back.y * depth,
        eye.z + right.z * x + up.z * y - back.z * depth,
    )
    fun along(p: Point, axis: Point) =
        (p.x - eye.x) * axis.x + (p.y - eye.y) * axis.y + (p.z - eye.z) * axis.z
}

internal class Keyframe(
    val pose: LensPose, val w: Int, val h: Int,
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
    val rgb: IntArray, val depth: FloatArray,
) {
    fun unproject(x: Int, y: Int, z: Float) =
        pose.world((x + .5f - cx) * z / fx, (cy - y - .5f) * z / fy, z)

    fun supports(p: Point): Boolean {
        val z = -pose.along(p, pose.back)
        if (z < .25f) return false
        val u = cx + fx * pose.along(p, pose.right) / z
        val v = cy - fy * pose.along(p, pose.up) / z
        if (u < 0 || v < 0 || u >= w || v >= h) return false
        val d = depth[v.toInt() * w + u.toInt()]
        return abs(d - z) < .045f + z * .024f
    }

    // Mean absolute high-frequency response, rejecting dark and featureless frames.
    fun usable(): Boolean {
        var energy = 0L
        var n = 0
        var brightness = 0L
        fun green(i: Int) = (rgb[i] shr 8) and 255
        for (y in 1 until h - 1 step 2) for (x in 1 until w - 1 step 2) {
            val i = y * w + x
            if (depth[i] <= 0f) continue
            val g = green(i)
            brightness += g
            energy += abs(4 * g - green(i - 1) - green(i + 1) - green(i - w) - green(i + w))
            n++
        }
        return n > w * h / 60 && brightness > 14L * n && energy > 3L * n
    }
}

internal class Keyframes {
    val views = mutableListOf<Keyframe>()
    var attempts = 0
        private set
    var aligned = 0
        private set
    private var lastAttempt = -1_000_000_000L

    fun wants(time: Long, pose: LensPose): Boolean {
        if (views.size >= MAX_VIEWS || time - lastAttempt < 300_000_000L) return false
        if (views.any { it.pose.eye.distance2(pose.eye) < .09f * .09f &&
                it.pose.back.distance2(pose.back) < .15f * .15f }) return false
        attempts++
        lastAttempt = time
        return true
    }

    fun add(view: Keyframe) {
        aligned++
        if (views.size < MAX_VIEWS && view.usable()) views.add(view)
    }
}
