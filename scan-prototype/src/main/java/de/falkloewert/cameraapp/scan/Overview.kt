package de.falkloewert.cameraapp.scan

import android.opengl.Matrix
import kotlin.math.*

private const val TILT = .96f // 55 degrees down
private const val HALF_HEIGHT = .47f // Half the vertical field of view as a tangent.

/** The camera above the room model while the scan is paused. The user looks up the screen. GL thread, except [turn]. */
internal class Overview {
    @Volatile private var turned = 0f
    private var centre: Point? = null
    private var radius = 1f
    var heading = 0f
        private set
    private var yaw = 0f
    private val projection = FloatArray(16)
    private val view = FloatArray(16)

    /** Called on the main thread only. */
    fun turn(radians: Float) {
        turned += radians
    }

    /** The next picture starts afresh. */
    fun reset() {
        centre = null
        turned = 0f
    }

    /** Also right while the phone points at the floor or the ceiling: then its upper edge shows the direction. */
    fun aim(forward: Point, up: Point) {
        val x = forward.x - forward.y * up.x
        val z = forward.z - forward.y * up.z
        if (hypot(x, z) > .2f) heading = atan2(x, -z)
    }

    /** Fits everything measured so far, without a few stray patches. */
    fun frame(marks: Collection<RoomMap.Mark>, eye: Point) {
        val low = FloatArray(3)
        val high = FloatArray(3)
        for (axis in 0..2) {
            fun of(p: Point) = if (axis == 0) p.x else if (axis == 1) p.y else p.z
            val values = FloatArray(marks.size)
            var n = 0
            for (mark in marks) values[n++] = of(mark.point)
            values.sort()
            low[axis] = min(of(eye), if (n == 0) of(eye) else values[n / 50])
            high[axis] = max(of(eye), if (n == 0) of(eye) else values[n - 1 - n / 50])
        }
        val goal = Point((low[0] + high[0]) / 2, (low[1] + high[1]) / 2, (low[2] + high[2]) / 2)
        val size = (.42f * sqrt((0..2).map { (high[it] - low[it]).pow(2) }.sum())).coerceAtLeast(.8f)
        val old = centre
        if (old == null) {
            centre = goal
            radius = size
            yaw = heading
            return
        }
        // The room grows while looking around. Follow gently.
        fun ease(a: Float, b: Float) = a + (b - a) * .2f
        centre = Point(ease(old.x, goal.x), ease(old.y, goal.y), ease(old.z, goal.z))
        radius = ease(radius, size)
    }

    fun matrix(out: FloatArray, aspect: Float, seconds: Float) {
        val c = centre ?: return Matrix.setIdentityM(out, 0)
        val away = (heading - yaw).let { atan2(sin(it), cos(it)) }
        yaw += away * min(1f, seconds * 6)
        val angle = yaw + turned
        val distance = radius / sin(atan(HALF_HEIGHT * min(1f, aspect)))
        val near = max(.1f, distance - 2 * radius)
        Matrix.frustumM(projection, 0, -HALF_HEIGHT * aspect * near, HALF_HEIGHT * aspect * near,
            -HALF_HEIGHT * near, HALF_HEIGHT * near, near, distance + 3 * radius)
        val flat = cos(TILT) * distance
        Matrix.setLookAtM(view, 0, c.x - sin(angle) * flat, c.y + sin(TILT) * distance, c.z + cos(angle) * flat,
            c.x, c.y, c.z, 0f, 1f, 0f)
        Matrix.multiplyMM(out, 0, projection, 0, view, 0)
    }
}
