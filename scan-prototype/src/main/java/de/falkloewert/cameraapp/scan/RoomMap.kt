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
    private data class Candidate(val point: Point, val eye: Point, val timestamp: Long)
    data class Mark(val point: Point, val born: Float)

    private var spacing = .10f
    private fun cell(p: Point) = Cell(
        (p.x / spacing).roundToInt(), (p.y / spacing).roundToInt(), (p.z / spacing).roundToInt(),
    )
    private val pending = LinkedHashMap<Cell, Candidate>()
    private val confirmed = LinkedHashMap<Cell, Mark>()
    val marks: Collection<Mark> get() = confirmed.values
    private var lastTime = 0L
    private var lastEye: Point? = null
    private var sampling = false

    init { require(budget >= 4) }

    private val recent = ArrayDeque<Pair<Long, Point>>()
    private var lastFrame = 0L

    fun interrupt() {
        sampling = false
        pending.clear()
        recent.clear()
        lastEye = null
    }

    /** Reprojected frames and a stationary camera cannot contribute another observation. */
    fun begin(timestamp: Long, eye: Point): Boolean {
        sampling = false
        if (timestamp <= lastFrame) return false
        lastFrame = timestamp
        // Both a baseline and recent translation are required. Slow tracking drift over a
        // long standstill must not eventually add up to a step. Never sum frame-to-frame jitter.
        while (recent.isNotEmpty() && timestamp - recent.first().first > 600_000_000L) recent.removeFirst()
        val moving = recent.any { eye.distance2(it.second) >= .025f * .025f }
        recent.addLast(timestamp to eye)
        val previous = lastEye
        sampling = previous == null || (moving && eye.distance2(previous) >= .045f * .045f)
        if (sampling) {
            lastTime = timestamp
            lastEye = eye
        }
        return sampling
    }

    inline fun observe(p: Point, seconds: Float, color: () -> Int = { p.rgb }) {
        if (!sampling) return
        val eye = lastEye ?: return
        val key = cell(p)
        if (key in confirmed) return
        val old = pending[key]
        if (old == null || lastTime - old.timestamp > 4_000_000_000L) {
            if (pending.size >= budget * 2) pending.remove(pending.keys.first())
            pending[key] = Candidate(p, eye, lastTime)
            return
        }
        if (old.timestamp == lastTime || old.eye.distance2(eye) < .045f * .045f) return
        if (p.distance2(old.point) > .085f * .085f) return
        val mid = Point((p.x + old.point.x) / 2, (p.y + old.point.y) / 2, (p.z + old.point.z) / 2)
        pending.remove(key)
        // Reject duplicates across voxel boundaries and stop filling a densely sampled patch,
        // even if depth noise lands in an empty cell just behind the surface.
        var neighbours = 0
        val scale2 = spacing * spacing
        for (x in -1..1) for (y in -1..1) for (z in -1..1) {
            val near = confirmed[Cell(key.x + x, key.y + y, key.z + z)] ?: continue
            val distance = mid.distance2(near.point)
            if (distance < .64f * scale2) return
            if (distance < 2.25f * scale2 && ++neighbours >= 6) return
        }
        confirmed[key] = Mark(mid.copy(rgb = color()), seconds)
        if (confirmed.size >= budget) {
            pending.clear()
            do {
                spacing *= 1.4f
                val previous = confirmed.values.toList()
                confirmed.clear()
                for (mark in previous) confirmed.putIfAbsent(cell(mark.point), mark)
            } while (confirmed.size > budget * 3 / 4)
        }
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
