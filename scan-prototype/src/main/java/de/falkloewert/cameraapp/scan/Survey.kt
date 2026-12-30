package de.falkloewert.cameraapp.scan

import kotlin.math.*

internal const val SECTORS = 24
private const val TURN = 2 * PI
internal data class PlanPoint(val x: Float, val z: Float) {
    fun distance(p: PlanPoint) = hypot(x - p.x, z - p.z)
}
internal data class FloorPlan(
    val walls: List<PlanPoint>, val eye: PlanPoint,
    val heading: Float?, val partial: Int, val enough: Int, val gap: Int?,
)

/** North is the initial horizontal view. Directions belong to a local viewpoint, not the whole room. */
internal class Survey {
    private class Station(val center: PlanPoint, var seen: Int = 0, var measured: Int = 0)
    private val stations = ArrayDeque<Station>()
    private var station: Station? = null
    private var north: Float? = null
    private var c = 1f
    private var s = 0f
    private var eye = PlanPoint(0f, 0f)
    private var heading: Float? = null
    private var sector = 0
    private var direction = 1
    var maxSeen = 0
        private set
    var maxMeasured = 0
        private set
    var furthest = 0f
        private set

    private fun project(p: Point) = PlanPoint(c * p.x + s * p.z, -s * p.x + c * p.z)

    fun interrupt() {
        heading = null
    }

    fun aim(position: Point, forward: Point) {
        val horizontal = hypot(forward.x, forward.z) > .55f
        val yaw = atan2(forward.x, -forward.z)
        if (north == null) {
            if (!horizontal) return
            north = yaw
            c = cos(yaw)
            s = sin(yaw)
        }
        eye = project(position)
        furthest = max(furthest, hypot(eye.x, eye.z))
        // Keep the current station through small boundary crossings and arm movements.
        if ((station?.center?.distance(eye) ?: 2f) > .95f) {
            station = stations.minByOrNull { it.center.distance(eye) }?.takeIf { it.center.distance(eye) < .75f }
                ?: Station(eye).also {
                    if (stations.size >= 64) stations.removeFirst()
                    stations.addLast(it)
                }
        }
        if (!horizontal) {
            heading = null
            return
        }
        val angle = yaw - checkNotNull(north)
        val next = (angle * SECTORS / TURN).roundToInt().mod(SECTORS)
        if (heading != null && next != sector) direction = if ((next - sector).mod(SECTORS) <= SECTORS / 2) 1 else -1
        heading = angle
        sector = next
        station?.apply {
            seen = seen or (1 shl sector)
            maxSeen = max(maxSeen, seen.countOneBits())
        }
    }

    fun confirmDirection() {
        if (heading != null) station?.apply {
            measured = measured or (1 shl sector)
            maxMeasured = max(maxMeasured, measured.countOneBits())
        }
    }

    private fun gapOffset(covered: Int): Int? {
        if (heading == null) return null
        for (i in 1..SECTORS / 2) {
            for (step in listOf(i * direction, -i * direction)) {
                if (covered and (1 shl (sector + step).mod(SECTORS)) == 0) return step
            }
        }
        return null
    }

    fun hint(elapsed: Long, dwell: Long, center: CoverageLevel?, plan: FloorPlan?): Int {
        if (elapsed < 2500) return R.string.arc
        if (center == null) return if (dwell >= 1500) R.string.no_depth else 0
        if (center != CoverageLevel.ENOUGH) return if (dwell >= 1800) R.string.offset else 0
        if (dwell < 1200 || plan == null || heading == null) return 0
        val step = gapOffset(plan.enough) ?: return R.string.next_area
        return if (step > 0) R.string.right_gap else R.string.left_gap
    }

    fun snapshot(marks: Collection<CoverageMap.Mark>): FloorPlan? {
        if (station == null) return null
        val walls = HashSet<PlanPoint>()
        val total = IntArray(SECTORS)
        val ready = IntArray(SECTORS)
        var partial = 0
        for (m in marks) {
            val p = m.point
            if (abs(p.y) > 1.1f) continue
            val x = c * p.x + s * p.z
            val z = -s * p.x + c * p.z
            val dx = x - eye.x
            val dz = z - eye.z
            if (dx * dx + dz * dz !in .0625f..36f) continue
            walls.add(PlanPoint(round(x / .15f) * .15f, round(z / .15f) * .15f))
            val index = (atan2(dx, -dz) * SECTORS / TURN).roundToInt().mod(SECTORS)
            total[index]++
            if (m.level != CoverageLevel.MISSING) partial = partial or (1 shl index)
            if (m.level == CoverageLevel.ENOUGH) ready[index]++
        }
        var enough = 0
        for (i in total.indices) {
            if (total[i] >= 3 && ready[i] * 5 >= total[i] * 3) enough = enough or (1 shl i)
        }
        return FloorPlan(walls.toList(), eye, heading, partial, enough,
            gapOffset(enough)?.let { (sector + it).mod(SECTORS) })
    }
}
