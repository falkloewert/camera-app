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
    data class Mark(val point: Point, val born: Float)

    private var spacing = .10f
    private fun cell(p: Point) = Cell(
        (p.x / spacing).roundToInt(), (p.y / spacing).roundToInt(), (p.z / spacing).roundToInt(),
    )
    private val pending = LinkedHashMap<Cell, Candidate>()
    private val confirmed = LinkedHashMap<Cell, Mark>()
    val marks: Collection<Mark> get() = confirmed.values
    var totalAdded = 0
        private set
    var lastAddedMark: Mark? = null
        private set
    var thinned = false
        private set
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
    fun observe(p: Point, seconds: Float, color: () -> Int = { p.rgb }): Boolean {
        lastAddedMark = null
        thinned = false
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
            if (distance < 2.25f * scale2 && ++neighbours >= 6) return false
        }
        totalAdded++
        val mark = Mark(mid.copy(rgb = color()), seconds)
        confirmed[key] = mark
        lastAddedMark = mark
        if (confirmed.size >= budget) {
            pending.clear()
            thinned = true
            do {
                spacing *= 1.4f
                val previous = confirmed.values.toList()
                confirmed.clear()
                for (m in previous) confirmed.putIfAbsent(cell(m.point), m)
            } while (confirmed.size > budget * 3 / 4)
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

    fun surface(x: Int, y: Int): Int {
        val depth = mm(x, y)
        if (depth !in 300..6000) return 0
        val limit = maxOf(75, depth / 25)
        if (abs(mm(x - 1, y) - depth) > limit || abs(mm(x + 1, y) - depth) > limit ||
            abs(mm(x, y - 1) - depth) > limit || abs(mm(x, y + 1) - depth) > limit) return 0
        return depth
    }
}
