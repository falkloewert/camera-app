package de.falkloewert.cameraapp.scan

import java.io.InputStream
import java.io.OutputStream
import kotlin.math.*

internal const val MINI_DEPTH_W = 32
internal const val MINI_DEPTH_H = 18
internal const val COVERAGE_ENOUGH_VIEWS = 3
internal const val COVERAGE_PARALLAX_DEG = 8.0
internal val COVERAGE_PARALLAX_COS = cos(Math.toRadians(COVERAGE_PARALLAX_DEG)).toFloat()
private const val EDGE_MARGIN = 0.05f
private const val MIN_VIEW_Z = 0.25f
private const val MAX_VIEW_Z = 6.0f
private const val FAR_NO_DEPTH_Z = 5.0f

internal enum class CoverageLevel(val byteValue: Byte) {
    MISSING(0),
    FEW(1),
    ENOUGH(2);

    companion object {
        fun fromDistinctCount(count: Int): CoverageLevel = when {
            count <= 0 -> MISSING
            count < COVERAGE_ENOUGH_VIEWS -> FEW
            else -> ENOUGH
        }

        fun fromByte(b: Byte): CoverageLevel? = when (b.toInt()) {
            0 -> MISSING
            1 -> FEW
            2 -> ENOUGH
            else -> null
        }
    }
}

/** Four live viewfinder styles for comparing on-device; default is [DARK_HATCH] (variant 2). */
internal enum class OverlayStyle(val shaderMode: Int, val labelRes: Int) {
    DARK_HATCH(0, R.string.style_dark_hatch),
    DARKEN(1, R.string.style_darken),
    HATCH(2, R.string.style_hatch),
    COLOR(3, R.string.style_color);

    fun next(): OverlayStyle = entries[(ordinal + 1) % entries.size]
}

/**
 * Compact 32x18 depth snapshot (exact 5x5 downsample of ARCore's 160x90 depth) storing the MAX
 * valid depth in mm per cell so grazing floors and object edges are not falsely marked occluded.
 */
internal class MiniDepth(
    val width: Int,
    val height: Int,
    val mm: ShortArray,
) {
    fun mmAtNormalized(nx: Float, ny: Float): Int {
        val x = (nx * width).toInt().coerceIn(0, width - 1)
        val y = (ny * height).toInt().coerceIn(0, height - 1)
        return mm[y * width + x].toInt() and 0xffff
    }

    companion object {
        fun fromDepthGrid(grid: DepthGrid): MiniDepth {
            val out = ShortArray(MINI_DEPTH_W * MINI_DEPTH_H)
            for (cy in 0 until MINI_DEPTH_H) {
                val y0 = cy * grid.height / MINI_DEPTH_H
                val y1 = ((cy + 1) * grid.height / MINI_DEPTH_H).coerceAtLeast(y0 + 1)
                for (cx in 0 until MINI_DEPTH_W) {
                    val x0 = cx * grid.width / MINI_DEPTH_W
                    val x1 = ((cx + 1) * grid.width / MINI_DEPTH_W).coerceAtLeast(x0 + 1)
                    var maxMm = 0
                    for (y in y0 until y1) {
                        for (x in x0 until x1) {
                            val d = grid.mm(x, y)
                            if (d in 250..6500 && d > maxMm) maxMm = d
                        }
                    }
                    out[cy * MINI_DEPTH_W + cx] = maxMm.toShort()
                }
            }
            return MiniDepth(MINI_DEPTH_W, MINI_DEPTH_H, out)
        }
    }
}

internal data class CoveragePhoto(
    val id: Int,
    val pose: LensPose,
    val intrinsics: CameraIntrinsicsData,
    val depth: MiniDepth?,
)

/**
 * Pure, order-independent parallax coverage model.
 * Counts how many retained photos see a 3D surface point unoccluded from viewing rays separated
 * by at least [COVERAGE_PARALLAX_DEG] degrees. Rotating in place yields 1 distinct viewpoint.
 */
internal object CoverageModel {
    /** True if [photo] sees [p] inside its inner frame and unoccluded by closer surfaces. */
    fun sees(photo: CoveragePhoto, p: Point): Boolean {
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

        val d = photo.depth
        if (d == null) {
            // Without depth, occlusion is unknown: do not claim unoccluded visibility on near indoor surfaces.
            return z >= FAR_NO_DEPTH_Z
        }
        val dMm = d.mmAtNormalized(u / k.width, v / k.height)
        if (dMm == 0) return z >= FAR_NO_DEPTH_Z
        val zMm = z * 1000f
        val tolMm = maxOf(200f, zMm * 0.12f)
        return zMm <= dMm + tolMm
    }

    /**
     * Deterministic, permutation-invariant count of parallax-distinct viewpoints seeing [p].
     * Picks the ray farthest from the mean direction first, then greedily adds rays whose
     * minimum angle to all already-chosen rays is >= [COVERAGE_PARALLAX_DEG], up to [limit].
     */
    fun distinctCount(p: Point, photos: List<CoveragePhoto>, limit: Int = COVERAGE_ENOUGH_VIEWS): Int {
        if (photos.isEmpty()) return 0
        var rx = FloatArray(16)
        var ry = FloatArray(16)
        var rz = FloatArray(16)
        var n = 0
        for (i in photos.indices) {
            val ph = photos[i]
            if (!sees(ph, p)) continue
            val vx = ph.pose.eye.x - p.x
            val vy = ph.pose.eye.y - p.y
            val vz = ph.pose.eye.z - p.z
            val len = sqrt(vx * vx + vy * vy + vz * vz)
            if (len < 1e-4f) continue
            if (n == rx.size) {
                rx = rx.copyOf(n * 2)
                ry = ry.copyOf(n * 2)
                rz = rz.copyOf(n * 2)
            }
            rx[n] = vx / len
            ry[n] = vy / len
            rz[n] = vz / len
            n++
        }
        return countDistinctRays(rx, ry, rz, n, limit)
    }

    internal fun countDistinctRays(
        rx: FloatArray,
        ry: FloatArray,
        rz: FloatArray,
        n: Int,
        limit: Int = COVERAGE_ENOUGH_VIEWS,
    ): Int {
        if (n <= 1) return n
        // 1) Compute mean direction to pick a deterministic extremal seed independent of arrival order.
        var mx = 0f
        var my = 0f
        var mz = 0f
        for (i in 0 until n) {
            mx += rx[i]
            my += ry[i]
            mz += rz[i]
        }
        val mLen = sqrt(mx * mx + my * my + mz * mz)
        var seed = 0
        if (mLen > 1e-5f) {
            mx /= mLen; my /= mLen; mz /= mLen
            var minDot = Float.MAX_VALUE
            for (i in 0 until n) {
                val d = rx[i] * mx + ry[i] * my + rz[i] * mz
                if (d < minDot - 1e-5f || (abs(d - minDot) <= 1e-5f && lexLess(rx, ry, rz, i, seed))) {
                    minDot = d
                    seed = i
                }
            }
        } else {
            for (i in 1 until n) if (lexLess(rx, ry, rz, i, seed)) seed = i
        }

        val chosen = IntArray(limit)
        chosen[0] = seed
        var count = 1
        while (count < limit) {
            var bestIdx = -1
            var bestMaxDot = COVERAGE_PARALLAX_COS
            for (i in 0 until n) {
                var maxDotToChosen = -2f
                for (c in 0 until count) {
                    val ci = chosen[c]
                    val dot = rx[i] * rx[ci] + ry[i] * ry[ci] + rz[i] * rz[ci]
                    if (dot > maxDotToChosen) maxDotToChosen = dot
                }
                // Smaller maxDot = larger minimum angle to all already-chosen viewpoints.
                if (maxDotToChosen <= COVERAGE_PARALLAX_COS) {
                    if (bestIdx == -1 || maxDotToChosen < bestMaxDot - 1e-5f ||
                        (abs(maxDotToChosen - bestMaxDot) <= 1e-5f && lexLess(rx, ry, rz, i, bestIdx))
                    ) {
                        bestMaxDot = maxDotToChosen
                        bestIdx = i
                    }
                }
            }
            if (bestIdx == -1) break
            chosen[count++] = bestIdx
        }
        return count
    }

    private fun lexLess(rx: FloatArray, ry: FloatArray, rz: FloatArray, a: Int, b: Int): Boolean {
        if (abs(rx[a] - rx[b]) > 1e-5f) return rx[a] < rx[b]
        if (abs(ry[a] - ry[b]) > 1e-5f) return ry[a] < ry[b]
        return rz[a] < rz[b]
    }

    fun writeCoverageBin(out: OutputStream, points: List<Point>, photos: List<CoveragePhoto>) {
        val bytes = ByteArray(points.size)
        for (i in points.indices) {
            bytes[i] = CoverageLevel.fromDistinctCount(distinctCount(points[i], photos)).byteValue
        }
        out.write(bytes)
    }

    fun readCoverageBin(input: InputStream, expectedCount: Int): ByteArray? {
        if (expectedCount <= 0) return null
        val bytes = input.readBytes()
        if (bytes.size != expectedCount) return null
        for (b in bytes) {
            if (CoverageLevel.fromByte(b) == null) return null
        }
        return bytes
    }
}

/**
 * Tracks per-point 150-bit visibility sets on the GL thread so photo additions, evictions, and
 * eviction-safety checks stay fast (<1 ms) even at 18,000 points.
 */
internal class CoverageTracker(private val maxSlots: Int = MAX_CAPTURE_FRAMES) {
    private val slots = arrayOfNulls<CoveragePhoto>(maxSlots)
    private val idToSlot = HashMap<Int, Int>()
    private val activeList = ArrayList<CoveragePhoto>(maxSlots)
    private val words = (maxSlots + 63) / 64

    // Keyed by mark identity so RoomMap voxel-coarsening never orphans or aliases states.
    private class Entry(val bits: LongArray, var level: CoverageLevel)
    private val entries = java.util.IdentityHashMap<RoomMap.Mark, Entry>()

    // Scratch arrays to avoid per-point allocations during recomputation.
    private var rx = FloatArray(32)
    private var ry = FloatArray(32)
    private var rz = FloatArray(32)

    val photos: List<CoveragePhoto> get() = activeList

    fun onPointAdded(mark: RoomMap.Mark) {
        val bits = LongArray(words)
        var n = 0
        for (slot in 0 until maxSlots) {
            val ph = slots[slot] ?: continue
            if (CoverageModel.sees(ph, mark.point)) {
                bits[slot ushr 6] = bits[slot ushr 6] or (1L shl (slot and 63))
                n++
            }
        }
        val level = if (n == 0) CoverageLevel.MISSING else recomputeLevel(mark.point, bits)
        entries[mark] = Entry(bits, level)
    }

    fun pruneDeletedMarks(liveMarks: Collection<RoomMap.Mark>) {
        if (entries.size <= liveMarks.size + 64) return
        val live = java.util.IdentityHashMap<RoomMap.Mark, Boolean>(liveMarks.size)
        for (m in liveMarks) live[m] = true
        entries.keys.retainAll(live.keys)
    }

    fun onPhotoKept(photo: CoveragePhoto, evictedId: Int?, marks: Collection<RoomMap.Mark>) {
        if (evictedId != null) {
            removePhoto(evictedId, marks)
        }
        val slot = (0 until maxSlots).firstOrNull { slots[it] == null } ?: return
        slots[slot] = photo
        idToSlot[photo.id] = slot
        rebuildActiveList()

        val word = slot ushr 6
        val mask = 1L shl (slot and 63)
        for (m in marks) {
            val entry = entries[m] ?: Entry(LongArray(words), CoverageLevel.MISSING).also { entries[m] = it }
            if (CoverageModel.sees(photo, m.point)) {
                entry.bits[word] = entry.bits[word] or mask
                if (entry.level != CoverageLevel.ENOUGH) {
                    entry.level = recomputeLevel(m.point, entry.bits)
                }
            }
        }
    }

    fun removePhoto(frameId: Int, marks: Collection<RoomMap.Mark>) {
        val slot = idToSlot.remove(frameId) ?: return
        slots[slot] = null
        rebuildActiveList()

        val word = slot ushr 6
        val mask = 1L shl (slot and 63)
        val clear = mask.inv()
        for (m in marks) {
            val entry = entries[m] ?: continue
            if ((entry.bits[word] and mask) != 0L) {
                entry.bits[word] = entry.bits[word] and clear
                entry.level = recomputeLevel(m.point, entry.bits)
            }
        }
    }

    /**
     * Returns true only if evicting [frameId] does NOT drop any currently-ENOUGH surface point
     * below ENOUGH (prevents completed walls from regressing when the 150-photo budget is full).
     */
    fun canEvictWithoutDegrading(frameId: Int, marks: Collection<RoomMap.Mark>): Boolean {
        val slot = idToSlot[frameId] ?: return true
        val word = slot ushr 6
        val mask = 1L shl (slot and 63)
        for (m in marks) {
            val entry = entries[m] ?: continue
            if (entry.level != CoverageLevel.ENOUGH) continue
            if ((entry.bits[word] and mask) == 0L) continue
            // Temporarily exclude this slot and check if point still has >= ENOUGH distinct views.
            val remaining = distinctCountFromBits(m.point, entry.bits, excludeSlot = slot)
            if (remaining < COVERAGE_ENOUGH_VIEWS) return false
        }
        return true
    }

    fun levelOf(mark: RoomMap.Mark): CoverageLevel = entries[mark]?.level ?: CoverageLevel.MISSING

    /** Direct live-surface evaluation (works immediately on blank walls with 0 confirmed points). */
    fun evaluateLivePoint(p: Point): CoverageLevel =
        CoverageLevel.fromDistinctCount(CoverageModel.distinctCount(p, activeList))

    /**
     * Computes 24-sector ring status around [eye] using north-aligned room coordinates.
     * Sectors without points remain 0 (missing); sectors where >= 60% of points are ENOUGH
     * become 2 (enough); sectors with some points/views become 1 (few).
     */
    fun sectorCoverage(
        eye: Point,
        northCos: Float,
        northSin: Float,
        marks: Collection<RoomMap.Mark>,
    ): Pair<Int, Int> {
        val total = IntArray(SECTORS)
        val withPhoto = IntArray(SECTORS)
        val enough = IntArray(SECTORS)
        for (m in marks) {
            val dx = m.point.x - eye.x
            val dz = m.point.z - eye.z
            val d2 = dx * dx + dz * dz
            if (d2 < 0.25f * 0.25f || d2 > 6.0f * 6.0f) continue
            // Rotate into north-aligned horizontal frame matching Survey.kt.
            val px = northCos * dx + northSin * dz
            val pz = -northSin * dx + northCos * dz
            val yaw = atan2(px, -pz)
            val sector = (yaw * SECTORS / (2 * PI)).roundToInt().mod(SECTORS)
            total[sector]++
            val lvl = levelOf(m)
            if (lvl != CoverageLevel.MISSING) withPhoto[sector]++
            if (lvl == CoverageLevel.ENOUGH) enough[sector]++
        }
        var partialMask = 0
        var enoughMask = 0
        for (i in 0 until SECTORS) {
            if (total[i] == 0) continue
            if (withPhoto[i] > 0) partialMask = partialMask or (1 shl i)
            if (total[i] >= 3 && enough[i] * 5 >= total[i] * 3) {
                enoughMask = enoughMask or (1 shl i)
            }
        }
        return partialMask to enoughMask
    }

    private fun rebuildActiveList() {
        activeList.clear()
        for (ph in slots) if (ph != null) activeList.add(ph)
    }

    private fun recomputeLevel(p: Point, bits: LongArray): CoverageLevel =
        CoverageLevel.fromDistinctCount(distinctCountFromBits(p, bits, excludeSlot = -1))

    private fun distinctCountFromBits(p: Point, bits: LongArray, excludeSlot: Int): Int {
        var n = 0
        for (w in 0 until words) {
            var word = bits[w]
            while (word != 0L) {
                val bit = java.lang.Long.numberOfTrailingZeros(word)
                word = word and (word - 1L)
                val slot = (w shl 6) + bit
                if (slot == excludeSlot) continue
                val ph = slots[slot] ?: continue
                val vx = ph.pose.eye.x - p.x
                val vy = ph.pose.eye.y - p.y
                val vz = ph.pose.eye.z - p.z
                val len = sqrt(vx * vx + vy * vy + vz * vz)
                if (len < 1e-4f) continue
                if (n == rx.size) {
                    rx = rx.copyOf(n * 2)
                    ry = ry.copyOf(n * 2)
                    rz = rz.copyOf(n * 2)
                }
                rx[n] = vx / len
                ry[n] = vy / len
                rz[n] = vz / len
                n++
            }
        }
        return CoverageModel.countDistinctRays(rx, ry, rz, n)
    }
}
