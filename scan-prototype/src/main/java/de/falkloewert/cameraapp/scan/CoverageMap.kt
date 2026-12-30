package de.falkloewert.cameraapp.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class Point(val x: Float, val y: Float, val z: Float, val rgb: Int = 0xffffff) {
    fun distance2(p: Point) =
        (x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) + (z - p.z) * (z - p.z)
}

/** Point clouds and coverage files hold at most this many points. */
internal const val POINT_BUDGET = 18_000

/** Surface patches of [ScanFusion] with the photos which see them. GL thread only. */
internal class CoverageMap(private val budget: Int = POINT_BUDGET) {
    class Mark(point: Point, normal: Point = Point(0f, 0f, 1f)) {
        var point = point
            private set
        var normal = normal
            private set
        // Where visibility was last checked. Comparing with the previous step would miss a slow drift.
        private var checkedPoint = point
        private var checkedNormal = normal
        val visibility = Visibility()
        val level get() = visibility.level

        /** True when the photos have to be checked again. A finished patch stays finished: its spare photos may be gone. */
        fun move(to: Point, direction: Point): Boolean {
            point = to
            normal = direction
            if (level == CoverageLevel.ENOUGH) return false
            if (to.distance2(checkedPoint) < .05f * .05f && direction.distance2(checkedNormal) < .1f) return false
            checkedPoint = to
            checkedNormal = direction
            return true
        }
    }

    val coverage = CoverageTracker()
    private val patches = LinkedHashMap<Long, Mark>()
    val marks: Collection<Mark> get() = patches.values
    val entries: Set<Map.Entry<Long, Mark>> get() = patches.entries
    var totalAdded = 0
        private set

    fun apply(change: PatchChange): Mark? {
        val point = change.point
        if (point == null) {
            if (patches.remove(change.key) != null) coverage.onPointsChanged()
            return null
        }
        val old = patches[change.key]
        if (old != null) {
            if (old.move(point, change.normal)) coverage.onPointAdded(old)
            return old
        }
        if (patches.size >= budget) return null
        totalAdded++
        return Mark(point, change.normal).also {
            coverage.onPointAdded(it)
            patches[change.key] = it
        }
    }

    private var lastEye: Point? = null
    private var lastForward: Point? = null
    var sample = Sample.NONE
        private set
    enum class Sample { NONE, FIRST, PAN, STEP }

    private var lastFrame = 0L

    fun interrupt() {
        sample = Sample.NONE
        lastEye = null
        lastForward = null
    }

    /** Depth errors repeat while the phone rests. Averaging them would only make a wrong wall more certain. */
    fun begin(timestamp: Long, eye: Point, forward: Point): Boolean {
        sample = Sample.NONE
        if (timestamp <= lastFrame) return false
        lastFrame = timestamp
        val previous = lastEye
        val direction = lastForward
        sample = when {
            previous == null || direction == null -> Sample.FIRST
            eye.distance2(previous) >= .015f * .015f -> Sample.STEP
            // Squared chord between viewing directions, about two degrees.
            forward.distance2(direction) >= .0012f -> Sample.PAN
            else -> return false
        }
        lastEye = eye
        lastForward = forward
        return true
    }
}

/** Little-endian millimetres. */
internal class DepthGrid(
    val width: Int, val height: Int, data: ByteBuffer, private val row: Int, private val pixel: Int,
) {
    private val buffer = data.slice().order(ByteOrder.LITTLE_ENDIAN)
    fun mm(x: Int, y: Int) = buffer.getShort(y * row + x * pixel).toInt() and 0xffff

    /** Row by row without padding. */
    fun copyTo(out: ShortArray) {
        for (y in 0 until height) for (x in 0 until width) out[y * width + x] = buffer.getShort(y * row + x * pixel)
    }
}
