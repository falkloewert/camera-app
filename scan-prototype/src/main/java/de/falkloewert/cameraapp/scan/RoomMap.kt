package de.falkloewert.cameraapp.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class Point(val x: Float, val y: Float, val z: Float, val rgb: Int = 0xffffff) {
    fun distance2(p: Point) =
        (x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) + (z - p.z) * (z - p.z)
}

internal const val POINT_BUDGET = 18_000

/** The grid indexes observations. Displayed coordinates never snap to a cell centre or move on revisit. */
internal class RoomMap(private val budget: Int = POINT_BUDGET) {
    private data class Cell(val x: Int, val y: Int, val z: Int)
    private data class Candidate(val point: Point, val eye: Point, val forward: Point?, val timestamp: Long)
    class Mark(val point: Point, val born: Float, val normal: Point = Point(0f, 0f, 1f)) {
        // Each edge belongs to its newer endpoint. References are rebuilt on grid thinning.
        val links = arrayOfNulls<Mark>(3)
        var vertex = -1
        val visibility = Visibility()
        val level get() = visibility.level
    }

    val coverage = CoverageTracker()

    var spacing = .10f
        private set
    private fun cell(p: Point) = Cell(
        (p.x / spacing).roundToInt(), (p.y / spacing).roundToInt(), (p.z / spacing).roundToInt(),
    )
    private val pending = LinkedHashMap<Cell, Candidate>()
    private val confirmed = LinkedHashMap<Cell, Mark>()
    val marks: Collection<Mark> get() = confirmed.values
    var totalAdded = 0
        private set
    private val nearby = arrayOfNulls<Mark>(6)

    // Keep a sparse wire surface. Avoid links across a depth step or around a corner.
    private fun connect(mark: Mark, count: Int) {
        mark.links.fill(null)
        val p = mark.point
        val n = mark.normal
        for (i in 0 until count) {
            val other = checkNotNull(nearby[i])
            val q = other.point
            val m = other.normal
            if (n.x * m.x + n.y * m.y + n.z * m.z < .55f) continue
            val offset = (q.x - p.x) * n.x + (q.y - p.y) * n.y + (q.z - p.z) * n.z
            if (abs(offset) > spacing * .65f) continue
            val d = p.distance2(q)
            for (j in mark.links.indices) {
                val current = mark.links[j]
                if (current != null && p.distance2(current.point) <= d) continue
                for (k in mark.links.lastIndex downTo j + 1) mark.links[k] = mark.links[k - 1]
                mark.links[j] = other
                break
            }
        }
    }

    private var lastTime = 0L
    private var lastEye: Point? = null
    private var translated = false
    private var lastForward: Point? = null
    var sample = Sample.NONE
        private set
    enum class Sample { NONE, FIRST, PAN, STEP }

    // Squared chord length between unit viewing directions, about five degrees.
    private fun turned(a: Point?, b: Point?) = a != null && b != null && a.distance2(b) >= .0076f

    init { require(budget >= 4) }

    private val recent = ArrayDeque<Pair<Long, Point>>()
    private var lastFrame = 0L

    fun interrupt() {
        sample = Sample.NONE
        pending.clear()
        recent.clear()
        lastEye = null
        lastForward = null
    }

    // Track motion on camera frames, even when depth is temporarily unavailable.
    fun track(timestamp: Long, eye: Point) {
        while (recent.isNotEmpty() && timestamp - recent.first().first > 600_000_000L) recent.removeFirst()
        if (recent.lastOrNull()?.first != timestamp) recent.addLast(timestamp to eye)
    }

    /** Rotation can seed candidates. Only displaced views can confirm them. */
    fun begin(timestamp: Long, eye: Point, forward: Point? = null, frameTime: Long = timestamp): Boolean {
        sample = Sample.NONE
        if (timestamp <= lastFrame) return false
        lastFrame = timestamp
        track(frameTime, eye)
        val previous = lastEye
        translated = recent.any { eye.distance2(it.second) >= .025f * .025f }
        sample = when {
            previous == null -> Sample.FIRST
            translated && eye.distance2(previous) >= .045f * .045f -> Sample.STEP
            turned(forward, lastForward) -> Sample.PAN
            else -> return false
        }
        lastTime = timestamp
        lastEye = eye
        lastForward = forward
        return true
    }

    /** True when this ray agrees with a retained point. */
    fun observe(p: Point, seconds: Float, normal: () -> Point = { Point(0f, 0f, 1f) }, color: () -> Int = { p.rgb }): Boolean {
        if (sample == Sample.NONE) return false
        val eye = lastEye ?: return false
        val key = cell(p)
        confirmed[key]?.let { return p.distance2(it.point) <= .085f * .085f }
        val old = pending[key]
        if (old == null || lastTime - old.timestamp > 4_000_000_000L) {
            if (pending.size >= budget * 2) pending.remove(pending.keys.first())
            pending[key] = Candidate(p, eye, lastForward, lastTime)
            return false
        }
        if (!translated || old.timestamp == lastTime) return false
        val baseline = old.eye.distance2(eye)
        // A short arm arc needs closer agreement than a full step. Do not accumulate
        // small tracking errors across a long pan to fake a change in viewpoint.
        val shortArc = baseline < .045f * .045f
        if (shortArc && (baseline < .025f * .025f || !turned(old.forward, lastForward))) return false
        val tolerance = if (shortArc) .05f else .085f
        if (p.distance2(old.point) > tolerance * tolerance) return false
        val mid = Point((p.x + old.point.x) / 2, (p.y + old.point.y) / 2, (p.z + old.point.z) / 2)
        pending.remove(key)
        // Reject duplicates across voxel boundaries and stop filling a densely sampled patch,
        // even if depth noise lands in an empty cell just behind the surface.
        var neighbours = 0
        val scale2 = spacing * spacing
        for (x in -1..1) for (y in -1..1) for (z in -1..1) {
            val near = confirmed[Cell(key.x + x, key.y + y, key.z + z)] ?: continue
            val distance = mid.distance2(near.point)
            if (distance < .64f * scale2) return false
            if (distance < 2.25f * scale2) {
                nearby[neighbours++] = near
                if (neighbours >= nearby.size) return false
            }
        }
        totalAdded++
        val mark = Mark(mid.copy(rgb = color()), seconds, normal())
        connect(mark, neighbours)
        coverage.onPointAdded(mark)
        confirmed[key] = mark
        if (confirmed.size >= budget) {
            pending.clear()
            do {
                spacing *= 1.4f
                val previous = confirmed.values.toList()
                confirmed.clear()
                for (mark in previous) confirmed.putIfAbsent(cell(mark.point), mark)
            } while (confirmed.size > budget * 3 / 4)
            for (m in confirmed.values) m.vertex = -1
            var index = 0
            for ((cell, m) in confirmed) {
                var count = 0
                for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                    val prev = confirmed[Cell(cell.x + dx, cell.y + dy, cell.z + dz)] ?: continue
                    if (prev.vertex < 0 || count == nearby.size) continue
                    if (prev.point.distance2(m.point) < 2.25f * spacing * spacing) nearby[count++] = prev
                }
                connect(m, count)
                m.vertex = index++
            }
            nearby.fill(null)
        }
        return true
    }
}

/** Little-endian millimetres. Reject holes and discontinuities before projecting into the room. */
internal class DepthGrid(
    val width: Int, val height: Int, data: ByteBuffer, private val row: Int, private val pixel: Int,
) {
    private val buffer = data.slice().order(ByteOrder.LITTLE_ENDIAN)
    fun mm(x: Int, y: Int) = buffer.getShort(y * row + x * pixel).toInt() and 0xffff

    fun packed(scratch: ByteBuffer): ByteBuffer {
        if (buffer.isDirect && pixel == 2 && row == width * 2) return buffer
        scratch.clear()
        for (y in 0 until height) for (x in 0 until width) scratch.putShort(mm(x, y).toShort())
        scratch.flip()
        return scratch
    }

    // Cross the two central differences in native camera axes, then rotate into the anchor.
    fun normal(x: Int, y: Int, k: CameraIntrinsicsData, pose: LensPose): Point {
        val l = mm(x - 1, y)
        val r = mm(x + 1, y)
        val t = mm(x, y - 1)
        val b = mm(x, y + 1)
        val u = x + .5f - k.cx
        val v = k.cy - y - .5f
        val ax = (r + l + u * (r - l)) / k.fx
        val ay = v * (r - l) / k.fy
        val az = (l - r).toFloat()
        val bx = u * (t - b) / k.fx
        val by = (t + b + v * (t - b)) / k.fy
        val bz = (b - t).toFloat()
        val nx = ay * bz - az * by
        val ny = az * bx - ax * bz
        val nz = ax * by - ay * bx
        val length = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
        if (length < 1e-5f) return pose.back
        fun component(a: Float, b: Float, c: Float) = (a * nx + b * ny + c * nz) / length
        return Point(component(pose.right.x, pose.up.x, pose.back.x),
            component(pose.right.y, pose.up.y, pose.back.y), component(pose.right.z, pose.up.z, pose.back.z))
    }

    fun surface(x: Int, y: Int): Int {
        val depth = mm(x, y)
        if (depth !in 300..6000) return 0
        val limit = maxOf(75, depth / 25)
        if (abs(mm(x - 1, y) - depth) > limit || abs(mm(x + 1, y) - depth) > limit ||
            abs(mm(x, y - 1) - depth) > limit || abs(mm(x, y + 1) - depth) > limit) return 0
        return depth
    }
}
