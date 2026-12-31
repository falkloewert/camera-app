package de.falkloewert.cameraapp.scan

import java.io.InputStream
import java.io.OutputStream
import java.util.BitSet
import kotlin.math.*

internal const val MINI_DEPTH_W = 32
internal const val MINI_DEPTH_H = 18
private val PARALLAX_COS = cos(Math.toRadians(8.0)).toFloat()
private const val EDGE_MARGIN = 0.05f
private const val MIN_VIEW_Z = 0.25f
private const val MAX_VIEW_Z = 6.0f

internal enum class CoverageLevel(val byteValue: Byte) {
    MISSING(0),
    FEW(1),
    ENOUGH(2);

    /** Brightness in the live mesh. */
    val light get() = byteValue / 2f
}

/** Nearest valid return per tile. At mixed edges prefer a missed view to seeing through a wall. */
internal class MiniDepth(
    val width: Int,
    val height: Int,
    val mm: ShortArray,
    val lens: CameraIntrinsicsData,
) {
    fun mmAtNormalized(nx: Float, ny: Float): Int {
        val x = (nx * width).toInt().coerceIn(0, width - 1)
        val y = (ny * height).toInt().coerceIn(0, height - 1)
        return mm[y * width + x].toInt() and 0xffff
    }

    companion object {
        fun fromDepthGrid(grid: DepthGrid, lens: CameraIntrinsicsData): MiniDepth {
            val out = ShortArray(MINI_DEPTH_W * MINI_DEPTH_H)
            for (cy in 0 until MINI_DEPTH_H) {
                val y0 = cy * grid.height / MINI_DEPTH_H
                val y1 = ((cy + 1) * grid.height / MINI_DEPTH_H).coerceAtLeast(y0 + 1)
                for (cx in 0 until MINI_DEPTH_W) {
                    val x0 = cx * grid.width / MINI_DEPTH_W
                    val x1 = ((cx + 1) * grid.width / MINI_DEPTH_W).coerceAtLeast(x0 + 1)
                    var nearest = 0
                    for (y in y0 until y1) {
                        for (x in x0 until x1) {
                            val d = grid.mm(x, y)
                            if (d in 1..6500 && (nearest == 0 || d < nearest)) nearest = d
                        }
                    }
                    out[cy * MINI_DEPTH_W + cx] = nearest.toShort()
                }
            }
            return MiniDepth(MINI_DEPTH_W, MINI_DEPTH_H, out, lens)
        }
    }
}

internal data class CoveragePhoto(
    val id: Int,
    val pose: LensPose,
    val intrinsics: CameraIntrinsicsData,
    val depth: MiniDepth?,
)

internal object CoverageModel {
    fun sees(photo: CoveragePhoto, mark: CoverageMap.Mark): Boolean {
        val d = photo.depth ?: return false
        val p = mark.point
        val pose = photo.pose
        val dx = p.x - pose.eye.x
        val dy = p.y - pose.eye.y
        val dz = p.z - pose.eye.z
        // Quick squared-distance reject before dot products.
        val dist2 = dx * dx + dy * dy + dz * dz
        if (dist2 < MIN_VIEW_Z * MIN_VIEW_Z || dist2 > MAX_VIEW_Z * MAX_VIEW_Z) return false
        val back = dx * pose.back.x + dy * pose.back.y + dz * pose.back.z
        val z = -back
        if (z < MIN_VIEW_Z || z > MAX_VIEW_Z) return false
        val px = dx * pose.right.x + dy * pose.right.y + dz * pose.right.z
        val py = dx * pose.up.x + dy * pose.up.y + dz * pose.up.z
        val k = photo.intrinsics
        val u = k.cx + k.fx * (px / z)
        val v = k.cy - k.fy * (py / z)
        val mx = k.width * EDGE_MARGIN
        val my = k.height * EDGE_MARGIN
        if (u < mx || u > k.width - mx || v < my || v > k.height - my) return false

        // Depth and JPEG can have different crops. Project independently in native axes.
        val t = d.lens
        val nx = (t.cx + t.fx * px / z) / t.width
        val ny = (t.cy - t.fy * py / z) / t.height
        if (nx !in 0f..1f || ny !in 0f..1f) return false
        val mm = d.mmAtNormalized(nx, ny)
        if (mm == 0 || z * 1000 > mm + 180) return false
        val n = mark.normal
        return -(dx * n.x + dy * n.y + dz * n.z) >= .15f * sqrt(dist2)
    }

    private const val MAGIC = 0x52435601 // RCV, version 1

    fun writeCoverageBin(out: OutputStream, marks: Collection<CoverageMap.Mark>) {
        java.io.DataOutputStream(out).apply {
            writeInt(MAGIC)
            writeInt(marks.size)
            for (mark in marks) writeByte(mark.level.byteValue.toInt())
        }
    }

    fun readCoverageBin(input: InputStream, expectedCount: Int): ByteArray? {
        if (expectedCount !in 1..POINT_BUDGET) return null
        val data = java.io.DataInputStream(input.buffered())
        return try {
            if (data.readInt() != MAGIC || data.readInt() != expectedCount) return null
            ByteArray(expectedCount).also { bytes ->
                data.readFully(bytes)
                if (data.read() != -1 || bytes.any { it !in 0..2 }) return null
            }
        } catch (_: java.io.EOFException) { null }
    }
}

/** A witness is one complete triple of photo slots. */
internal class Visibility {
    val slots = BitSet(MAX_CAPTURE_FRAMES)
    val witness = IntArray(3) { -1 }
    val level get() = when {
        witness[0] >= 0 -> CoverageLevel.ENOUGH
        slots.isEmpty -> CoverageLevel.MISSING
        else -> CoverageLevel.FEW
    }
}

/** GL-thread only. Each slot contains a successfully written photo. */
internal class CoverageTracker {
    private val slots = arrayOfNulls<CoveragePhoto>(MAX_CAPTURE_FRAMES)
    private val indices = mutableMapOf<Int, Int>()
    private val witnesses = Array(MAX_CAPTURE_FRAMES) { ArrayList<CoverageMap.Mark>() }
    private var indexDirty = true
    val photos get() = slots.filterNotNull()
    val count get() = indices.size
    var revision = 0
        private set

    fun onPointsChanged() {
        indexDirty = true
    }

    /** Also for a mark that moved. */
    fun onPointAdded(mark: CoverageMap.Mark) {
        for (i in slots.indices) {
            val photo = slots[i]
            mark.visibility.slots.set(i, photo != null && CoverageModel.sees(photo, mark))
        }
        findTriple(mark)
        indexDirty = true
    }

    fun onPhotoKept(photo: CoveragePhoto, evictedId: Int?, marks: Collection<CoverageMap.Mark>) {
        val i = if (evictedId == null) slots.indexOf(null) else checkNotNull(indices.remove(evictedId))
        slots[i] = photo
        indices[photo.id] = i
        for (mark in marks) {
            val v = mark.visibility
            val seen = CoverageModel.sees(photo, mark)
            v.slots.set(i, seen)
            if (i in v.witness || (seen && v.level != CoverageLevel.ENOUGH)) findTriple(mark)
        }
        indexDirty = true
        revision++
    }

    fun canEvict(id: Int, marks: Collection<CoverageMap.Mark>): Boolean {
        val slot = indices[id] ?: return false
        // Only a member of the current witness can possibly break coverage.
        // Rebuild once for all candidates.
        if (indexDirty) {
            for (list in witnesses) list.clear()
            for (mark in marks) {
                if (mark.level != CoverageLevel.ENOUGH) continue
                for (i in mark.visibility.witness) witnesses[i].add(mark)
            }
            indexDirty = false
        }
        return witnesses[slot].all { findTriple(it, exclude = slot) }
    }

    private val x = FloatArray(MAX_CAPTURE_FRAMES)
    private val y = FloatArray(MAX_CAPTURE_FRAMES)
    private val z = FloatArray(MAX_CAPTURE_FRAMES)
    private val neighbors = Array(MAX_CAPTURE_FRAMES) { BitSet(MAX_CAPTURE_FRAMES) }

    // Exact triangle search: join rays separated by >= 8 degrees. Greedily picking three
    // can miss a valid triple or demote a completed wall when another photo is added.
    private fun findTriple(mark: CoverageMap.Mark, exclude: Int = -1): Boolean {
        val v = mark.visibility
        if (exclude < 0) v.witness.fill(-1)
        if (v.slots.cardinality() < 3) return false
        val p = mark.point
        var i = v.slots.nextSetBit(0)
        while (i >= 0) {
            if (i != exclude) {
                val eye = checkNotNull(slots[i]).pose.eye
                val inv = 1f / sqrt(eye.distance2(p))
                x[i] = (eye.x - p.x) * inv
                y[i] = (eye.y - p.y) * inv
                z[i] = (eye.z - p.z) * inv
                val edges = neighbors[i]
                edges.clear()
                var j = v.slots.nextSetBit(0)
                while (j < i) {
                    if (j != exclude && x[i] * x[j] + y[i] * y[j] + z[i] * z[j] <= PARALLAX_COS) {
                        if (edges.intersects(neighbors[j])) {
                            if (exclude < 0) {
                                edges.and(neighbors[j])
                                v.witness[0] = i
                                v.witness[1] = j
                                v.witness[2] = edges.nextSetBit(0)
                            }
                            return true
                        }
                        edges.set(j)
                    }
                    j = v.slots.nextSetBit(j + 1)
                }
            }
            i = v.slots.nextSetBit(i + 1)
        }
        return false
    }
}

/**
 * Level of the frontmost patch in the middle of the picture, or null without one. Patches are up to 16 cm apart, so close
 * walls need a wider search. The live depth image is too noisy to choose by distance. [view] looks along -Z.
 */
internal fun centerLevel(marks: Collection<CoverageMap.Mark>, view: FloatArray): CoverageLevel? {
    var front = Float.MAX_VALUE
    var level: CoverageLevel? = null
    var best = Float.MAX_VALUE
    // First the distance, then the patch closest to the middle at that distance.
    for (pass in 0..1) for (m in marks) {
        val p = m.point
        val z = -(view[2] * p.x + view[6] * p.y + view[10] * p.z + view[14])
        if (z < .2f || z > MAX_VIEW_Z || (pass == 1 && z > front + .2f)) continue
        val x = view[0] * p.x + view[4] * p.y + view[8] * p.z + view[12]
        val y = view[1] * p.x + view[5] * p.y + view[9] * p.z + view[13]
        val r = x * x + y * y
        val reach = max(.12f * z, .13f)
        if (r > reach * reach) continue
        if (pass == 0) front = min(front, z)
        else if (r < best) {
            best = r
            level = m.level
        }
    }
    return level
}
