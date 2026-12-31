package de.falkloewert.cameraapp.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.*

internal const val VOXEL = .04f
private const val SIDE = 8
private const val CELLS = SIDE * SIDE * SIDE
private const val TRUNCATION = .12f
// Overshooting depth fills free space behind a wall. Undershooting depth must push back equally far, or walls drift away.
private const val BEHIND = 2 * TRUNCATION
private const val MAX_WEIGHT = 60f
private const val WEIGHT_UNIT = 1f / 512
/** Smoothed depth is partly guessed. Measured depth is about a quarter more accurate and has to prevail. */
private const val GUESSED = .25f
private const val KNOWN = 3 * 128 // Three close and steady guesses.
/** One steady guess at the far end. Enough for a draft, which is drawn but counts for nothing. */
private const val DRAFT = 8
private const val DISTANCE_UNIT = 1f / 32767
private const val EDGE = .10f
private const val FAR = 4.5f
private const val MAX_BLOCKS = 8000
/** Loose fragments below roughly a tenth of a square metre are noise. */
private const val MIN_PATCH = 80
private const val MIN_MARK_VERTICES = 4
private const val FADE_SECONDS = .7f

/** One depth image with its pose. Reused, so it belongs to either the camera thread or the fusion at any time. */
internal class DepthFrame {
    var width = 0
        private set
    var height = 0
        private set
    var mm = ShortArray(0)
        private set
    var rgb = IntArray(0)
        private set
    /** Pixels with measured depth instead of smoothed depth. */
    var measured = BooleanArray(0)
        private set
    lateinit var k: CameraIntrinsicsData
    lateinit var pose: LensPose

    fun resize(w: Int, h: Int) {
        width = w
        height = h
        if (mm.size != w * h) {
            mm = ShortArray(w * h)
            rgb = IntArray(w * h)
            measured = BooleanArray(w * h)
        }
        rgb.fill(-1)
        measured.fill(false)
    }

    /** Prefers raw depth wherever ARCore is confident of it. */
    fun prefer(raw: ShortArray, confidence: ByteArray) {
        if (raw.size != mm.size || confidence.size != mm.size) return
        for (i in mm.indices) if (raw[i] != 0.toShort() && confidence[i] < 0) { // 128 to 255 as an unsigned byte
            mm[i] = raw[i]
            measured[i] = true
        }
    }
}

/**
 * Triangles, wire and light of the whole room, ready for the GPU. Position as three floats, then light before and now.
 * The [drafts] are wires over places measured too seldom to be sure of.
 */
internal class MeshSnapshot {
    var vertices: ByteBuffer = bytes(0)
        private set
    var triangles: IntBuffer = bytes(0).asIntBuffer()
        private set
    var lines: IntBuffer = bytes(0).asIntBuffer()
        private set
    var drafts: IntBuffer = bytes(0).asIntBuffer()
        private set

    fun reserve(vertexCount: Int, triangleIndices: Int, lineIndices: Int) {
        if (vertices.capacity() < vertexCount * STRIDE) vertices = bytes(vertexCount * STRIDE * 5 / 4)
        if (triangles.capacity() < triangleIndices) triangles = bytes(triangleIndices * 5).asIntBuffer()
        if (lines.capacity() < lineIndices) lines = bytes(lineIndices * 5).asIntBuffer()
        if (drafts.capacity() < lineIndices) drafts = bytes(lineIndices * 5).asIntBuffer()
        vertices.clear()
        triangles.clear()
        lines.clear()
        drafts.clear()
    }

    companion object {
        const val STRIDE = 16
        private fun bytes(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    }
}

/** A surface patch of 16 cm appeared, moved or vanished ([point] is null). */
internal class PatchChange(val key: Long, val point: Point?, val normal: Point)

/**
 * Averages all depth images in one signed distance volume (Curless and Levoy) and extracts its surface with surface nets.
 * A single ARCore depth image is off by more than ten centimetres, but differently from every viewpoint.
 * Not thread safe, see [FusionWorker].
 */
internal class RoomFusion {
    private class Block(val x: Int, val y: Int, val z: Int) {
        val distance = ShortArray(CELLS) { Short.MAX_VALUE }
        val weight = ShortArray(CELLS)
        val near = arrayOfNulls<Block>(27)
        var dirty = false
        var queued = false

        // Surface: one vertex per cell which the surface crosses. References elsewhere name the cell, not the vertex.
        var count = 0
        var vertexOf = NONE
        var cellOf = NONE
        var links = ByteArray(0)
        /** All corners of the cell are [KNOWN]. The others only make up the draft and never touch these. */
        var sure = BooleanArray(0)
        val position = Array(3) { FloatArray(0) }
        var normal = FloatArray(0)
        var quads = IntArray(0)
        var base = 0

        val color = IntArray(PATCHES * 4)
        val light = FloatArray(PATCHES)
        val before = FloatArray(PATCHES)
        val sent = arrayOfNulls<Point>(PATCHES)
        val sentNormal = arrayOfNulls<Point>(PATCHES)
        var reported = 0
    }

    private val blocks = HashMap<Long, Block>()
    private val all = ArrayList<Block>()
    val blockCount get() = all.size
    var vertexCount = 0
        private set
    /** Light still fades towards its target, so another snapshot is needed even without new depth. */
    var fading = false
        private set

    private var quality = FloatArray(0)

    fun integrate(frame: DepthFrame) {
        weigh(frame)
        allocate(frame)
        for (block in all) update(block, frame)
    }

    /** Smoothed depth ramps across object edges. Those pixels would hang in the air. */
    private fun weigh(frame: DepthFrame) {
        val w = frame.width
        val h = frame.height
        val mm = frame.mm
        if (quality.size != w * h) quality = FloatArray(w * h)
        quality.fill(0f)
        fun at(i: Int) = mm[i].toInt() and 0xffff
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val d = at(i)
            if (d < 300 || d > FAR * 1000) continue
            val jump = max(max(abs(at(i - 1) - d), abs(at(i + 1) - d)), max(abs(at(i - w) - d), abs(at(i + w) - d)))
            val r = jump / (d * EDGE)
            if (r < 1) quality[i] = (1 - r * r) * min(1f, 2.25e6f / (d.toFloat() * d)) * if (frame.measured[i]) 1f else GUESSED
        }
    }

    private fun allocate(frame: DepthFrame) {
        val k = frame.k
        val p = frame.pose
        var last: Block? = null
        for (y in 0 until frame.height step 2) for (x in 0 until frame.width step 2) {
            val i = y * frame.width + x
            if (quality[i] <= 0) continue
            val depth = (frame.mm[i].toInt() and 0xffff) * .001f
            val u = (x + .5f - k.cx) / k.fx
            val v = (k.cy - y - .5f) / k.fy
            val dx = u * p.right.x + v * p.up.x - p.back.x
            val dy = u * p.right.y + v * p.up.y - p.back.y
            val dz = u * p.right.z + v * p.up.z - p.back.z
            for (step in -2..2) {
                val z = depth + step * TRUNCATION / 2
                val px = (p.eye.x + z * dx) / VOXEL
                val py = (p.eye.y + z * dy) / VOXEL
                val pz = (p.eye.z + z * dz) / VOXEL
                val bx = floor(px / SIDE).toInt()
                val by = floor(py / SIDE).toInt()
                val bz = floor(pz / SIDE).toInt()
                var block = last
                if (block == null || block.x != bx || block.y != by || block.z != bz) {
                    block = blocks[key(bx, by, bz)] ?: create(bx, by, bz) ?: continue
                    last = block
                }
                if (step == 0 && frame.rgb[i] >= 0) {
                    val patch = patch((px - bx * SIDE).toInt(), (py - by * SIDE).toInt(), (pz - bz * SIDE).toInt())
                    addColor(block.color, patch * 4, frame.rgb[i])
                }
            }
        }
    }

    private fun addColor(sums: IntArray, at: Int, rgb: Int) {
        if (sums[at + 3] >= 256) for (i in at..at + 3) sums[i] /= 2
        sums[at] += rgb shr 16 and 255
        sums[at + 1] += rgb shr 8 and 255
        sums[at + 2] += rgb and 255
        sums[at + 3]++
    }

    private fun create(x: Int, y: Int, z: Int): Block? {
        if (all.size >= MAX_BLOCKS) return null
        val block = Block(x, y, z)
        for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
            val other = (if (dx == 0 && dy == 0 && dz == 0) block else blocks[key(x + dx, y + dy, z + dz)]) ?: continue
            block.near[near(dx, dy, dz)] = other
            other.near[near(-dx, -dy, -dz)] = block
        }
        blocks[key(x, y, z)] = block
        all.add(block)
        return block
    }

    private fun update(block: Block, frame: DepthFrame) {
        val k = frame.k
        val pose = frame.pose
        val r = pose.right
        val t = pose.up
        val b = pose.back
        val ox = block.x * SIDE * VOXEL - pose.eye.x
        val oy = block.y * SIDE * VOXEL - pose.eye.y
        val oz = block.z * SIDE * VOXEL - pose.eye.z
        // Camera coordinates of the first voxel.
        val cx = ox * r.x + oy * r.y + oz * r.z
        val cy = ox * t.x + oy * t.y + oz * t.z
        val cz = -(ox * b.x + oy * b.y + oz * b.z)
        // Bounding sphere against the picture.
        val half = SIDE * VOXEL / 2
        val mx = cx + half * (r.x + r.y + r.z)
        val my = cy + half * (t.x + t.y + t.z)
        val mz = cz - half * (b.x + b.y + b.z)
        val radius = half * 1.74f
        if (mz + radius < .2f || mz - radius > FAR + BEHIND) return
        if (mz > radius) {
            val u = k.cx + k.fx * mx / mz
            val v = k.cy - k.fy * my / mz
            val margin = max(k.fx, k.fy) * radius / (mz - radius) * 1.5f
            if (u < -margin || v < -margin || u > frame.width + margin || v > frame.height + margin) return
        }
        val distance = block.distance
        val weight = block.weight
        var index = 0
        var changed = false
        for (z in 0 until SIDE) for (y in 0 until SIDE) {
            var px = cx + VOXEL * (y * r.y + z * r.z)
            var py = cy + VOXEL * (y * t.y + z * t.z)
            var pz = cz - VOXEL * (y * b.y + z * b.z)
            for (x in 0 until SIDE) {
                val i = index++
                val qx = px
                val qy = py
                val qz = pz
                px += VOXEL * r.x
                py += VOXEL * t.x
                pz -= VOXEL * b.x
                if (qz < .2f) continue
                val u = k.cx + k.fx * qx / qz
                val v = k.cy - k.fy * qy / qz
                if (u < 0 || v < 0 || u >= frame.width || v >= frame.height) continue
                val pixel = v.toInt() * frame.width + u.toInt()
                val q = quality[pixel]
                if (q <= 0) continue
                val ahead = (frame.mm[pixel].toInt() and 0xffff) * .001f - qz
                if (ahead < -BEHIND) continue
                val s = (ahead / TRUNCATION).coerceIn(-1f, 1f)
                val old = distance[i] * DISTANCE_UNIT
                val w = weight[i] * WEIGHT_UNIT
                val next = (old * w + s * q) / (w + q)
                distance[i] = (next / DISTANCE_UNIT).roundToInt().toShort()
                weight[i] = (min(w + q, MAX_WEIGHT) / WEIGHT_UNIT).roundToInt().toShort()
                if (next < .999f || old < .999f) changed = true
            }
        }
        if (changed) block.dirty = true
    }

    // Instance copies: reading companion fields costs a check on every access in debug builds.
    private val across = ACROSS
    private val corners = CORNER
    private val faces = FACE
    private val sample = FloatArray(9 * 9 * 9)
    // 0 unknown, 1 in front of the surface, 2 behind it.
    private val state = IntArray(9 * 9 * 9)
    private val known = BooleanArray(9 * 9 * 9)
    private val work = ArrayList<Block>()
    private val scratchCells = ShortArray(CELLS)
    private val scratchLinks = ByteArray(CELLS)
    private val scratchSure = BooleanArray(CELLS)
    private val scratchPosition = FloatArray(CELLS * 3)
    private val scratchNormal = FloatArray(CELLS * 3)
    private val scratchQuads = IntArray(CELLS * 3 * 4)

    private fun remesh() {
        work.clear()
        for (block in all) {
            if (!block.dirty) continue
            block.dirty = false
            // Cells reach one voxel into the next block.
            for (dz in -1..0) for (dy in -1..0) for (dx in -1..0) {
                val other = block.near[near(dx, dy, dz)] ?: continue
                if (!other.queued) {
                    other.queued = true
                    work.add(other)
                }
            }
        }
        for (block in work) {
            block.queued = false
            extract(block)
        }
        for (stage in 0..1) for (block in work) relax(block, stage)
    }

    private fun extract(block: Block) {
        var negative = false
        var positive = false
        for (dz in 0..1) for (dy in 0..1) for (dx in 0..1) {
            val source = block.near[near(dx, dy, dz)]
            for (z in if (dz == 0) 0..7 else 8..8) for (y in if (dy == 0) 0..7 else 8..8) for (x in if (dx == 0) 0..7 else 8..8) {
                val i = corner(x, y, z)
                val j = cell(x and 7, y and 7, z and 7)
                if (source == null || source.weight[j] < DRAFT) {
                    state[i] = 0
                    continue
                }
                known[i] = source.weight[j] >= KNOWN
                val d = source.distance[j].toInt()
                sample[i] = d * DISTANCE_UNIT
                if (d < 0) negative = true else positive = true
                state[i] = if (d < 0) 2 else 1
            }
        }
        block.count = 0
        if (!negative || !positive) {
            block.quads = IntArray(0)
            return
        }
        if (block.vertexOf.isEmpty()) block.vertexOf = ShortArray(CELLS)
        block.vertexOf.fill(-1)
        var n = 0
        for (z in 0 until SIDE) for (y in 0 until SIDE) for (x in 0 until SIDE) {
            if (!place(x, y, z, n)) continue
            val c = cell(x, y, z)
            block.vertexOf[c] = n.toShort()
            scratchCells[n] = c.toShort()
            val ox = (block.x * SIDE + x) * VOXEL
            val oy = (block.y * SIDE + y) * VOXEL
            val oz = (block.z * SIDE + z) * VOXEL
            scratchPosition[3 * n] = ox + VOXEL * scratchPosition[3 * n]
            scratchPosition[3 * n + 1] = oy + VOXEL * scratchPosition[3 * n + 1]
            scratchPosition[3 * n + 2] = oz + VOXEL * scratchPosition[3 * n + 2]
            n++
        }
        block.count = n
        block.cellOf = scratchCells.copyOf(n)
        block.links = scratchLinks.copyOf(n)
        block.sure = scratchSure.copyOf(n)
        block.normal = scratchNormal.copyOf(n * 3)
        block.position[0] = scratchPosition.copyOf(n * 3)
        var q = 0
        for (z in 0 until SIDE) for (y in 0 until SIDE) for (x in 0 until SIDE) {
            val i = corner(x, y, z)
            val own = state[i]
            if (own == 0) continue
            for (axis in 0..2) {
                val other = state[i + if (axis == 0) 1 else if (axis == 1) 9 else 81]
                if (own + other != 3 || other == 0) continue
                // The four cells around this voxel edge, counterclockwise as seen from the free space.
                val reverse = (own == 1) != (axis == 1)
                for (step in 0..3) {
                    val turn = if (reverse) 3 - step else step
                    val a = if (turn == 1 || turn == 2) 0 else -1
                    val b = if (turn >= 2) 0 else -1
                    scratchQuads[q++] = when (axis) {
                        0 -> reference(x, y + a, z + b)
                        1 -> reference(x + a, y, z + b)
                        else -> reference(x + a, y + b, z)
                    }
                }
            }
        }
        block.quads = scratchQuads.copyOf(q)
    }

    /** Mean of the surface crossings on the twelve edges of a cell. False without a surface or with unknown corners. */
    private fun place(x: Int, y: Int, z: Int, n: Int): Boolean {
        val o = corner(x, y, z)
        val first = state[o]
        if (first == 0) return false
        var signs = 0
        var sure = true
        for (c in 0..7) {
            val at = state[o + corners[c]]
            if (at == 0) return false
            if (!known[o + corners[c]]) sure = false
            if (at == 2) signs = signs or (1 shl c)
        }
        if (signs == 0 || signs == 255) return false
        var crossings = 0
        var sx = 0f
        var sy = 0f
        var sz = 0f
        var gx = 0f
        var gy = 0f
        var gz = 0f
        for (c in 0..7) {
            val a = sample[o + corners[c]]
            gx += if (c and 1 != 0) a else -a
            gy += if (c and 2 != 0) a else -a
            gz += if (c and 4 != 0) a else -a
            for (axis in 0..2) {
                val bit = 1 shl axis
                if (c and bit != 0) continue
                val b = sample[o + corners[c or bit]]
                if ((a < 0) == (b < 0)) continue
                val t = a / (a - b)
                crossings++
                sx += (c and 1) + if (axis == 0) t else 0f
                sy += (c shr 1 and 1) + if (axis == 1) t else 0f
                sz += (c shr 2) + if (axis == 2) t else 0f
            }
        }
        scratchPosition[3 * n] = sx / crossings
        scratchPosition[3 * n + 1] = sy / crossings
        scratchPosition[3 * n + 2] = sz / crossings
        scratchNormal[3 * n] = gx
        scratchNormal[3 * n + 1] = gy
        scratchNormal[3 * n + 2] = gz
        var links = 0
        for (face in 0..5) {
            val part = signs and faces[face]
            if (part != 0 && part != faces[face]) links = links or (1 shl face)
        }
        scratchLinks[n] = links.toByte()
        scratchSure[n] = sure
        return true
    }

    /** Half a step towards the linked neighbours calms the leftover noise without moving walls. */
    private fun relax(block: Block, stage: Int) {
        val from = block.position[stage]
        val to = FloatArray(block.count * 3)
        block.position[stage + 1] = to
        for (v in 0 until block.count) {
            val c = block.cellOf[v].toInt()
            var sx = 0f
            var sy = 0f
            var sz = 0f
            var n = 0
            for (face in 0..5) {
                if (block.links[v].toInt() and (1 shl face) == 0) continue
                val ref = across[6 * c + face]
                val other = block.near[ref shr 9] ?: continue
                if (other.count == 0) continue
                val i = other.vertexOf[ref and 511].toInt()
                val p = other.position[stage]
                if (i < 0 || p.size <= 3 * i || (block.sure[v] && !other.sure[i])) continue
                sx += p[3 * i]
                sy += p[3 * i + 1]
                sz += p[3 * i + 2]
                n++
            }
            val own = if (n == 0) 1f else .5f
            val share = if (n == 0) 0f else .5f / n
            to[3 * v] = own * from[3 * v] + share * sx
            to[3 * v + 1] = own * from[3 * v + 1] + share * sy
            to[3 * v + 2] = own * from[3 * v + 2] + share * sz
        }
    }

    private var parent = IntArray(0)
    private var size = IntArray(0)
    private var used = BooleanArray(0)
    private var solid = BooleanArray(0)
    private var sure = BooleanArray(0)
    private var draft = BooleanArray(0)
    // Filling direct buffers value by value is slow on Android.
    private var buffer = IntArray(0)

    private fun root(i: Int): Int {
        var r = i
        while (parent[r] != r) {
            parent[r] = parent[parent[r]]
            r = parent[r]
        }
        return r
    }

    /**
     * [target] gives the light a patch should have, from 0 to 1. [seconds] have passed since the last snapshot.
     * Every change of a patch is reported exactly once.
     */
    fun snapshot(out: MeshSnapshot, seconds: Float, target: (Long) -> Float, change: (PatchChange) -> Unit) {
        remesh()
        var total = 0
        var quads = 0
        for (block in all) {
            block.base = total
            total += block.count
            quads += block.quads.size / 4
        }
        vertexCount = total
        if (parent.size < total) {
            parent = IntArray(total * 5 / 4)
            size = IntArray(parent.size)
            used = BooleanArray(parent.size)
            solid = BooleanArray(parent.size)
            sure = BooleanArray(parent.size)
            draft = BooleanArray(parent.size)
        }
        for (block in all) if (block.count > 0) block.sure.copyInto(sure, block.base, 0, block.count)
        used.fill(false, 0, total)
        out.reserve(total, quads * 6, total * 6)
        val longest = max(quads * 6, total * 6)
        if (buffer.size < longest) buffer = IntArray(longest * 5 / 4)
        // Sure pieces have to be large enough on their own. A draft may lean on them.
        join(total, onlySure = true)
        for (i in 0 until total) solid[i] = sure[i] && size[root(i)] >= MIN_PATCH
        join(total, onlySure = false)
        for (i in 0 until total) draft[i] = !solid[i] && size[root(i)] >= MIN_PATCH
        fading = false
        for (block in all) if (block.count > 0 || block.reported > 0) patches(block, seconds, target, change)
        var at = 0
        for (block in all) if (block.count > 0) at = vertices(block, at)
        out.vertices.asIntBuffer().put(buffer, 0, at)
        out.vertices.limit(at * 4)
        at = 0
        for (block in all) if (block.count > 0) at = faces(block, at)
        out.triangles.put(buffer, 0, at).flip()
        // No loose threads beyond the last closed face.
        at = 0
        for (block in all) for (v in 0 until block.count) {
            val id = block.base + v
            if (!used[id]) continue
            for (face in 1..5 step 2) {
                val other = linked(block, v, face)
                if (other < 0 || !used[other]) continue
                buffer[at++] = id
                buffer[at++] = other
            }
        }
        out.lines.put(buffer, 0, at).flip()
        at = 0
        for (block in all) for (v in 0 until block.count) for (face in 1..5 step 2) {
            val id = block.base + v
            val other = linked(block, v, face)
            if (other < 0 || !(draft[id] || draft[other]) || !(draft[id] || solid[id]) || !(draft[other] || solid[other])) continue
            buffer[at++] = id
            buffer[at++] = other
        }
        out.drafts.put(buffer, 0, at).flip()
    }

    /** Puts linked vertices into one piece each and counts them. */
    private fun join(total: Int, onlySure: Boolean) {
        for (i in 0 until total) {
            parent[i] = i
            size[i] = 0
        }
        for (block in all) for (v in 0 until block.count) {
            if (onlySure && !block.sure[v]) continue
            for (face in 1..5 step 2) {
                val other = linked(block, v, face)
                if (other >= 0 && (!onlySure || sure[other])) parent[root(block.base + v)] = root(other)
            }
        }
        for (i in 0 until total) size[root(i)]++
    }

    private fun vertices(block: Block, start: Int): Int {
        surround(block)
        val p = block.position[2]
        val cells = block.cellOf
        var at = start
        for (v in 0 until block.count) {
            buffer[at++] = p[3 * v].toRawBits()
            buffer[at++] = p[3 * v + 1].toRawBits()
            buffer[at++] = p[3 * v + 2].toRawBits()
            buffer[at++] = light(cells[v].toInt())
        }
        return at
    }

    private fun faces(block: Block, start: Int): Int {
        val quads = block.quads
        var at = start
        for (q in quads.indices step 4) {
            val a = vertex(block, quads[q])
            if (a < 0 || !solid[a]) continue
            val b = vertex(block, quads[q + 1])
            val c = vertex(block, quads[q + 2])
            val d = vertex(block, quads[q + 3])
            if (b < 0 || c < 0 || d < 0 || !sure[b] || !sure[c] || !sure[d]) continue
            buffer[at] = a
            buffer[at + 1] = b
            buffer[at + 2] = c
            buffer[at + 3] = a
            buffer[at + 4] = c
            buffer[at + 5] = d
            at += 6
            used[a] = true
            used[b] = true
            used[c] = true
            used[d] = true
        }
        return at
    }

    private fun linked(block: Block, v: Int, face: Int): Int =
        if (block.links[v].toInt() and (1 shl face) == 0) -1 else vertex(block, across[6 * block.cellOf[v] + face])

    private fun vertex(block: Block, ref: Int): Int {
        val other = block.near[ref shr 9] ?: return -1
        if (other.count == 0) return -1
        val v = other.vertexOf[ref and 511].toInt()
        return if (v < 0) -1 else other.base + v
    }

    private val sums = FloatArray(PATCHES * 7)

    private fun patches(block: Block, seconds: Float, target: (Long) -> Float, change: (PatchChange) -> Unit) {
        sums.fill(0f)
        val p = block.position[2]
        val n = block.normal
        for (v in 0 until block.count) {
            if (!solid[block.base + v]) continue
            val c = block.cellOf[v].toInt()
            val at = 7 * patch(c and 7, c shr 3 and 7, c shr 6)
            for (i in 0..2) {
                sums[at + i] += p[3 * v + i]
                sums[at + 3 + i] += n[3 * v + i]
            }
            sums[at + 6]++
        }
        for (i in 0 until PATCHES) {
            val at = 7 * i
            val key = key(block.x * 2 + (i and 1), block.y * 2 + (i shr 1 and 1), block.z * 2 + (i shr 2))
            val count = sums[at + 6]
            val old = block.sent[i]
            val length = sqrt(sums[at + 3] * sums[at + 3] + sums[at + 4] * sums[at + 4] + sums[at + 5] * sums[at + 5])
            if (count < MIN_MARK_VERTICES || length < 1e-4f) {
                if (old != null) {
                    block.reported--
                    change(PatchChange(key, null, ORIGIN))
                }
                block.sent[i] = null
                block.light[i] = 0f
                block.before[i] = 0f
                continue
            }
            val point = Point(sums[at] / count, sums[at + 1] / count, sums[at + 2] / count, color(block, i))
            val normal = Point(sums[at + 3] / length, sums[at + 4] / length, sums[at + 5] / length)
            val turned = block.sentNormal[i]?.let { it.distance2(normal) > .02f } ?: true
            if (old == null || turned || old.distance2(point) > 1e-4f) {
                if (old == null) block.reported++
                block.sent[i] = point
                block.sentNormal[i] = normal
                change(PatchChange(key, point, normal))
            }
            val goal = target(key)
            val now = block.light[i]
            val step = seconds / FADE_SECONDS
            block.before[i] = now
            block.light[i] = now + (goal - now).coerceIn(-step, step)
            if (block.light[i] != goal || block.before[i] != goal) fading = true
        }
    }

    private fun color(block: Block, patch: Int): Int {
        val at = patch * 4
        val n = block.color[at + 3]
        if (n == 0) return 0x808080
        return (block.color[at] / n shl 16) or (block.color[at + 1] / n shl 8) or (block.color[at + 2] / n)
    }

    // Patches of this block and one more on every side, 4 x 4 x 4. Weight 0 where there is none.
    private val aroundWeight = FloatArray(64)
    private val aroundBefore = FloatArray(64)
    private val aroundNow = FloatArray(64)

    private fun surround(block: Block) {
        for (z in 0..3) for (y in 0..3) for (x in 0..3) {
            val i = x + 4 * y + 16 * z
            val source = block.near[near((x - 1) shr 1, (y - 1) shr 1, (z - 1) shr 1)]
            val patch = (x - 1 and 1) or (y - 1 and 1 shl 1) or (z - 1 and 1 shl 2)
            val there = source?.sent?.get(patch) != null
            aroundWeight[i] = if (there) 1f else 0f
            aroundBefore[i] = if (there) source!!.before[patch] else 0f
            aroundNow[i] = if (there) source!!.light[patch] else 0f
        }
    }

    /** Blends the surrounding patches, so light never ends at a grid line. */
    private fun light(c: Int): Int {
        // Patch centres lie at voxel 2 and 6, so the lower neighbour is 0, 1 or 2 in the surroundings.
        val x = (c and 7) + 2
        val y = (c shr 3 and 7) + 2
        val z = (c shr 6) + 2
        val o = (x shr 2) + 4 * (y shr 2) + 16 * (z shr 2)
        val fx = ((x and 3) + .5f) / 4
        val fy = ((y and 3) + .5f) / 4
        val fz = ((z and 3) + .5f) / 4
        var before = 0f
        var now = 0f
        var sum = 0f
        for (i in 0..7) {
            val at = o + (i and 1) + 2 * (i and 2) + 4 * (i and 4)
            val w = aroundWeight[at] * (if (i and 1 == 0) 1 - fx else fx) *
                (if (i and 2 == 0) 1 - fy else fy) * (if (i and 4 == 0) 1 - fz else fz)
            before += w * aroundBefore[at]
            now += w * aroundNow[at]
            sum += w
        }
        if (sum <= 0) return 0
        val a = (255 * before / sum + .5f).toInt()
        val b = (255 * now / sum + .5f).toInt()
        // Bytes in memory order, also on a big endian machine.
        return if (littleEndian) a or (b shl 8) else (a shl 24) or (b shl 16)
    }

    private val littleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

    private companion object {
        const val PATCHES = 8
        val NONE = ShortArray(0)
        val ORIGIN = Point(0f, 0f, 0f)
        val CORNER = IntArray(8) { corner(it and 1, it shr 1 and 1, it shr 2) }
        // Corners on the faces -x, +x, -y, +y, -z, +z.
        val FACE = IntArray(6) { face ->
            (0..7).filter { (it shr (face / 2) and 1) == face % 2 }.sumOf { 1 shl it }
        }
        // The cell behind each face, looked up because this runs for every vertex.
        val ACROSS = IntArray(CELLS * 6) {
            val c = it / 6
            val face = it % 6
            val d = if (face % 2 == 0) -1 else 1
            reference((c and 7) + if (face < 2) d else 0, (c shr 3 and 7) + if (face in 2..3) d else 0,
                (c shr 6) + if (face > 3) d else 0)
        }

        fun corner(x: Int, y: Int, z: Int) = x + 9 * (y + 9 * z)
        fun cell(x: Int, y: Int, z: Int) = x or (y shl 3) or (z shl 6)
        fun near(x: Int, y: Int, z: Int) = x + 1 + 3 * (y + 1) + 9 * (z + 1)
        fun patch(x: Int, y: Int, z: Int) = (x shr 2) or (y shr 2 shl 1) or (z shr 2 shl 2)
        /** A cell of this or an adjoining block. */
        fun reference(x: Int, y: Int, z: Int) =
            (near(x shr 3, y shr 3, z shr 3) shl 9) or cell(x and 7, y and 7, z and 7)
        fun key(x: Int, y: Int, z: Int) =
            (x.toLong() and 0x1fffff) or (y.toLong() and 0x1fffff shl 21) or (z.toLong() and 0x1fffff shl 42)
    }
}
