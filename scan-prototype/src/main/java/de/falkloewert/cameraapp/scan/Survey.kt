package de.falkloewert.cameraapp.scan

import kotlin.math.*

internal const val SECTORS = 24
private const val TURN = 2 * PI
internal data class PlanPoint(val x: Float, val z: Float) {
    fun distance(p: PlanPoint) = hypot(x - p.x, z - p.z)
}
internal data class FloorPlan(
    val path: List<PlanPoint?>, val walls: List<PlanPoint>, val eye: PlanPoint,
    val heading: Float?, val seen: Int, val measured: Int, val gap: Int?,
)

/** North is the initial horizontal view. Directions belong to a local viewpoint, not the whole room. */
internal class Survey {
    private class Station(val center: PlanPoint, var seen: Int = 0, var measured: Int = 0)
    private val stations = ArrayDeque<Station>()
    private var station: Station? = null
    private var north: Float? = null
    internal var c = 1f
        private set
    internal var s = 0f
        private set
    private val path = mutableListOf<PlanPoint?>()
    private var eye = PlanPoint(0f, 0f)
    private var heading: Float? = null
    private var lookingUp = false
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
        if (path.lastOrNull() != null) path.add(null)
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
        if ((path.lastOrNull()?.distance(eye) ?: 1f) >= .12f) {
            if (path.size >= 512) path.removeAt(0)
            path.add(eye)
        }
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
            lookingUp = forward.y > .45f
            return
        }
        lookingUp = false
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

    private fun gapOffset(coveredMask: Int? = null): Int? {
        val here = station ?: return null
        if (heading == null) return null
        val mask = coveredMask ?: here.seen
        for (i in 1..SECTORS / 2) {
            for (step in listOf(i * direction, -i * direction)) {
                if (mask and (1 shl (sector + step).mod(SECTORS)) == 0) return step
            }
        }
        return null
    }

    fun hint(elapsed: Long, sinceGrowth: Long, hasPoints: Boolean): Int {
        if (heading == null) return R.string.level
        if (elapsed < 3500 && !hasPoints) return R.string.arc
        if (sinceGrowth > 3000 && station?.measured?.and(1 shl sector) == 0) return R.string.offset
        val gap = gapOffset() ?: return if (sinceGrowth > 1800) R.string.next_area else 0
        if (sinceGrowth < 1200) return 0
        return if (gap > 0) R.string.right_gap else R.string.left_gap
    }

    /**
     * Coverage-aware hint: reports real capture blockers (speed, light, budget, out-of-range),
     * allows ceiling scanning without pushing back to horizon, and only nudges sideways after
     * dwelling 2.5 s on an under-covered surface.
     */
    fun coverageHint(
        elapsed: Long,
        centerLevel: CoverageLevel?,
        centerDwellMs: Long,
        movingTooFast: Boolean,
        recentBlurry: Boolean,
        budgetLocked: Boolean,
        enoughMask: Int,
    ): Int {
        if (budgetLocked) return R.string.budget_locked
        if (movingTooFast) return R.string.slow_down
        if (recentBlurry) return R.string.more_light
        if (centerLevel == null && centerDwellMs >= 1500) return R.string.too_far
        if (elapsed < 3000 && enoughMask == 0) return R.string.arc
        if (centerLevel == CoverageLevel.FEW && centerDwellMs >= 2500) return R.string.step_sideways
        if (heading == null) return if (lookingUp) 0 else R.string.level
        if (centerLevel == CoverageLevel.ENOUGH) {
            val gap = gapOffset(enoughMask) ?: return R.string.next_area
            return if (gap > 0) R.string.right_gap else R.string.left_gap
        }
        return 0
    }

    fun snapshot(
        marks: Collection<RoomMap.Mark>,
        coverageSectors: Pair<Int, Int>? = null,
    ): FloorPlan? {
        val here = station ?: return null
        // Collapse vertical stacks into 15 cm footprints before handing off to the UI.
        val walls = HashSet<PlanPoint>()
        for (mark in marks) {
            val p = mark.point
            if (abs(p.y) > 1.1f) continue
            walls.add(PlanPoint(round((c * p.x + s * p.z) / .15f) * .15f, round((-s * p.x + c * p.z) / .15f) * .15f))
        }
        val seenMask = coverageSectors?.first ?: here.seen
        val enoughMask = coverageSectors?.second ?: here.measured
        val gap = if (coverageSectors != null) gapOffset(enoughMask) else gapOffset()
        return FloorPlan(
            path.toList(), walls.toList(), eye, heading, seenMask, enoughMask,
            gap?.let { (sector + it).mod(SECTORS) },
        )
    }
}
