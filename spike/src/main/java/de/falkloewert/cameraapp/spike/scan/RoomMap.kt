package de.falkloewert.cameraapp.spike.scan

import kotlin.math.floor
import kotlin.math.sqrt

internal data class Point(val x: Float, val y: Float, val z: Float) {
    fun distanceSquared(p: Point) =
        (x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) + (z - p.z) * (z - p.z)
}

/** A sparse sketch, not a reconstruction. All positions are in metres relative to one room anchor. */
internal class RoomMap {
    companion object {
        const val MAX_POINTS = 12_000
        const val MAX_FACES = 16_000
        private const val CELL = 0.12f
    }

    class Mark(val id: Int, val point: Point, val eye: Point, val born: Float) {
        var confirmed = false
    }
    class Face(val a: Point, val b: Point, val c: Point, val born: Float)

    val points = ArrayList<Mark>()
    val faces = ArrayList<Face>()
    private val landmarkIds = HashSet<Int>()
    val landmarks get() = landmarkIds.size
    private val cells = HashMap<Triple<Int, Int, Int>, Mark>()
    private val triangles = HashSet<Long>()
    private var lastDepth = 0L
    private var lastPhoto: Point? = null
    private var lastPhotoTime = -2f

    // A reprojected depth image does not constitute a second observation.
    fun fresh(timestamp: Long): Boolean {
        if (timestamp <= lastDepth) return false
        lastDepth = timestamp
        return true
    }

    // SLAM landmarks give early feedback while depth warms up. Keep them out of the depth grid:
    // neither observing a landmark twice nor moving past it can confirm an entire surface.
    fun landmark(id: Int, p: Point, confidence: Float, eye: Point, time: Float) {
        if (landmarks >= MAX_POINTS / 10 || points.size >= MAX_POINTS) return
        if (confidence !in 0.1f..1f || p.distanceSquared(eye) !in 0.09f..36f) return
        if (landmarkIds.add(id)) points.add(Mark(points.size, p, eye, time))
    }

    fun observe(p: Point, eye: Point, time: Float): Mark? {
        val key = Triple(floor(p.x / CELL).toInt(), floor(p.y / CELL).toInt(), floor(p.z / CELL).toInt())
        val old = cells[key]
        if (old != null) {
            if (eye.distanceSquared(old.eye) >= 0.18f * 0.18f) old.confirmed = true
            return old
        }
        if (points.size >= MAX_POINTS) return null
        return Mark(points.size, p, eye, time).also {
            points.add(it)
            cells[key] = it
        }
    }

    // Only join neighbours from the same depth image. Never span a missing sample or a depth edge.
    fun connect(a: Mark?, b: Mark?, c: Mark?, time: Float) {
        if (a == null || b == null || c == null || !a.confirmed || !b.confirmed || !c.confirmed) return
        if (a === b || b === c || a === c || faces.size >= MAX_FACES) return
        val edgeLimit = 0.32f * 0.32f
        if (a.point.distanceSquared(b.point) > edgeLimit || a.point.distanceSquared(c.point) > edgeLimit ||
            b.point.distanceSquared(c.point) > edgeLimit) return
        val lo = minOf(a.id, b.id, c.id)
        val hi = maxOf(a.id, b.id, c.id)
        val mid = a.id + b.id + c.id - lo - hi
        val key = (lo.toLong() shl 32) or (mid.toLong() shl 16) or hi.toLong()
        if (triangles.add(key)) faces.add(Face(a.point, b.point, c.point, time))
    }

    fun takeThumbnail(eye: Point, time: Float): Boolean {
        if (time - lastPhotoTime < 1.6f || points.isEmpty()) return false
        if (lastPhoto?.let { eye.distanceSquared(it) < 0.25f * 0.25f } == true) return false
        lastPhoto = eye
        lastPhotoTime = time
        return true
    }

    data class Bounds(val center: Point, val radius: Float)

    fun bounds(): Bounds? {
        if (points.isEmpty()) return null
        val center = Point(
            (points.minOf { it.point.x } + points.maxOf { it.point.x }) / 2,
            (points.minOf { it.point.y } + points.maxOf { it.point.y }) / 2,
            (points.minOf { it.point.z } + points.maxOf { it.point.z }) / 2,
        )
        return Bounds(center, sqrt(points.maxOf { it.point.distanceSquared(center) }).coerceAtLeast(0.5f))
    }
}
