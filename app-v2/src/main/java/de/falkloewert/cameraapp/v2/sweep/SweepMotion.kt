package de.falkloewert.cameraapp.v2.sweep

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/** A small upright brightness picture, only for measuring how the view moved. */
internal class Gray(val width: Int, val height: Int, val v: FloatArray = FloatArray(width * height)) {
    fun half(): Gray {
        val out = Gray(width / 2, height / 2)
        for (y in 0 until out.height) for (x in 0 until out.width) {
            val at = 2 * y * width + 2 * x
            out.v[y * out.width + x] = (v[at] + v[at + 1] + v[at + width] + v[at + width + 1]) / 4
        }
        return out
    }
}

/** How the picture content moved around the middle: point p comes to `scale * turned(p) + (dx, dy)`, in [Gray] pixels. */
internal data class Motion(val dx: Float = 0f, val dy: Float = 0f, val turn: Float = 0f, val scale: Float = 1f)

/**
 * Compares the middle of two pictures, where the slit stands. A coarse search finds large steps, then a least squares
 * fit gets below one pixel. Moving things and near objects count less.
 */
internal fun measureMotion(from: Gray, to: Gray, guess: Motion = Motion()): Motion {
    val (dx, dy) = search(from.half(), to.half(), guess)
    var a = 0.0; var b = 0.0; var tx = 2.0 * dx; var ty = 2.0 * dy
    val w = from.width; val h = from.height
    val old = from.v; val new = to.v
    val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
    for (round in 1..10) {
        val m = Array(4) { DoubleArray(5) }
        val j = DoubleArray(4)
        // Every other point is plenty for four numbers.
        for (py in h / 5 until h - h / 5 step 2) for (px in w / 5 until w - w / 5 step 2) {
            val x = px - cx; val y = py - cy
            val u = ((1 + a) * x - b * y + tx + cx).toFloat()
            val v = (b * x + (1 + a) * y + ty + cy).toFloat()
            if (u < 1 || v < 1 || u >= w - 2 || v >= h - 2) continue
            val iu = u.toInt(); val iv = v.toInt(); val fu = u - iu; val fv = v - iv
            val at = iv * w + iu
            val p = new[at]; val q = new[at + 1]; val r = new[at + w]; val s = new[at + w + 1]
            val top = p + (q - p) * fu; val low = r + (s - r) * fu
            val gx = (q - p) * (1 - fv) + (s - r) * fv
            val gy = low - top
            val diff = old[py * w + px] - (top + gy * fv)
            val weight = 1.0 / (1 + diff * diff / 100.0)
            j[0] = (gx * x + gy * y).toDouble(); j[1] = (gy * x - gx * y).toDouble(); j[2] = gx.toDouble(); j[3] = gy.toDouble()
            for (row in 0..3) {
                val line = m[row]
                val k = weight * j[row]
                for (col in row..3) line[col] += k * j[col]
                line[4] += k * diff
            }
        }
        for (row in 0..3) for (col in 0 until row) m[row][col] = m[col][row]
        val step = solve(m) ?: return Motion(2f * dx, 2f * dy)
        a += step[0]; b += step[1]; tx += step[2]; ty += step[3]
        if (abs(step[2]) + abs(step[3]) + 30 * (abs(step[0]) + abs(step[1])) < 0.01) break
    }
    // A fit that ran away from the coarse search found nothing: a blank wall, or a hand before the lens.
    if (hypot(tx - 2 * dx, ty - 2 * dy) > 4 || abs(a) > 0.2 || abs(b) > 0.3) return Motion(2f * dx, 2f * dy)
    // Between the pixels noise is averaged, which alone makes a fit look a fifth better. Less than that is no movement;
    // a slow one shows a little later, as the comparison stays with the same picture until then.
    if (dx == 0 && dy == 0 && difference(from, to, a, b, tx, ty) > 0.75 * difference(from, to, 0.0, 0.0, 0.0, 0.0)) return Motion()
    return Motion(tx.toFloat(), ty.toFloat(), atan2(b, 1 + a).toFloat(), hypot(1 + a, b).toFloat())
}

private fun difference(from: Gray, to: Gray, a: Double, b: Double, tx: Double, ty: Double): Double {
    val w = from.width; val h = from.height
    val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
    var sum = 0.0
    for (py in h / 5 until h - h / 5 step 2) for (px in w / 5 until w - w / 5 step 2) {
        val x = px - cx; val y = py - cy
        val u = ((1 + a) * x - b * y + tx + cx).toFloat().coerceIn(0f, w - 2f)
        val v = (b * x + (1 + a) * y + ty + cy).toFloat().coerceIn(0f, h - 2f)
        val at = v.toInt() * w + u.toInt()
        val fu = u - u.toInt(); val fv = v - v.toInt()
        val top = to.v[at] + (to.v[at + 1] - to.v[at]) * fu
        val low = to.v[at + w] + (to.v[at + w + 1] - to.v[at + w]) * fu
        sum += abs(from.v[py * w + px] - (top + (low - top) * fv))
    }
    return sum
}

/** Whole pixel search over a fifth of the picture in every direction, from the expected place on: that ends most early. */
private fun search(from: Gray, to: Gray, guess: Motion): Pair<Int, Int> {
    val w = from.width; val h = from.height
    val a = from.v; val b = to.v
    val rx = w / 5; val ry = h / 5
    val hopeX = (guess.dx / 2).roundToInt().coerceIn(-rx, rx)
    val hopeY = (guess.dy / 2).roundToInt().coerceIn(-ry, ry)
    var best = Float.MAX_VALUE; var bx = 0; var by = 0
    fun attempt(dx: Int, dy: Int, extra: Float) {
        // Where many places look alike, the hand rather keeps its pace.
        var sum = extra + (abs(dx - hopeX) + abs(dy - hopeY)) * w * h / 4 * 0.02f
        var y = ry
        while (y < h - ry && sum < best) {
            sum += lineDifference(a, y * w + rx, b, (y + dy) * w + rx + dx, w - 2 * rx)
            y += 2
        }
        if (sum < best) { best = sum; bx = dx; by = dy }
    }
    // In the dark every place fits equally badly. A movement must fit clearly better than standing still.
    attempt(0, 0, -(abs(hopeX) + abs(hopeY)) * w * h / 4 * 0.02f)
    best *= 0.8f
    attempt(hopeX, hopeY, 0f)
    for (dy in -ry..ry) for (dx in -rx..rx) attempt(dx, dy, 0f)
    return bx to by
}

private fun lineDifference(a: FloatArray, atA: Int, b: FloatArray, atB: Int, length: Int): Float {
    var sum = 0f
    var i = 0
    while (i < length) {
        val d = a[atA + i] - b[atB + i]
        sum += if (d < 0) -d else d
        i += 2
    }
    return sum
}

/** Gaussian elimination of four equations; null where the picture shows no structure to hold on to. */
private fun solve(m: Array<DoubleArray>): DoubleArray? {
    for (c in 0..3) {
        val pivot = (c..3).maxBy { abs(m[it][c]) }
        m[c] = m[pivot].also { m[pivot] = m[c] }
        if (abs(m[c][c]) < 1.0) return null
        for (r in 0..3) if (r != c) {
            val f = m[r][c] / m[c][c]
            for (k in c..4) m[r][k] -= f * m[c][k]
        }
    }
    return DoubleArray(4) { m[it][4] / m[it][it] }
}

/** Where the view is, in picture widths from the start. Turning around the lens and going nearer are ways too. */
internal data class Place(val x: Float = 0f, val y: Float = 0f, val turn: Float = 0f, val zoom: Float = 0f) {
    fun to(o: Place) = hypot(hypot(x - o.x, y - o.y), hypot(turn - o.turn, zoom - o.zoom) / 4)
}

/**
 * Tells a movement from a hand that tries to hold still. At rest the view must get [START] away from the last picture;
 * once it goes, every small step counts until the view stays within [START] for [PATIENCE]: trembling does not add up.
 */
internal class MoveGate {
    var moving = false
        private set
    private var last = Place()
    private val recent = ArrayDeque<Pair<Long, Place>>()

    /** Whether the picture taken at this [place] belongs to the sweep. */
    fun take(ns: Long, place: Place): Boolean {
        if (!moving) {
            if (place.to(last) < START) return false
            moving = true
            recent.clear()
        }
        recent += ns to place
        while (recent.size > 1 && ns - recent[1].first >= PATIENCE) recent.removeFirst()
        if (ns - recent.first().first >= PATIENCE && place.to(recent.first().second) < START) {
            moving = false
            return false
        }
        if (place.to(last) < STEP) return false
        last = place
        return true
    }

    companion object {
        const val START = 0.015f
        const val STEP = 0.0025f
        const val PATIENCE = 400_000_000L
    }
}

/**
 * How the phone leans against gravity: [turn] is clockwise from upright, as the user sees it. [trust] fades to 0 when
 * the lens looks straight down or up, where there is no upright.
 */
internal data class Lean(val turn: Float, val trust: Float) {
    companion object {
        /** From a rotation vector sensor: its third row tells where up is along the axes of the phone. */
        fun of(x: Float, y: Float, z: Float, w: Float): Lean {
            val upX = 2 * (x * z - w * y)
            val upY = 2 * (y * z + w * x)
            return Lean(atan2(-upX, upY), ((hypot(upX, upY) - 0.25f) / 0.25f).coerceIn(0f, 1f))
        }
    }
}

/**
 * Follows the view from picture to picture. The pictures alone are not enough for the turn: panning a tilted camera
 * turns its picture a little, and after a loop that adds up although the phone never turned. So gravity holds it.
 */
internal class SweepTracker {
    var place = Place()
        private set
    /** The way the view goes, smoothed over [DIRECTION_LENGTH], so a trembling hand does not swing the slit around. */
    var dirX = 0f
        private set
    var dirY = 0f
        private set
    val moving get() = gate.moving
    private val gate = MoveGate()
    private var last: Gray? = null
    private var lastMotion = Motion()
    /** What the turn is more than the [Lean], once that was known. */
    private var offset: Float? = null

    /** Moves on to the next picture. False at rest: then it does not belong to the sweep. */
    fun add(ns: Long, gray: Gray, lean: Lean?): Boolean {
        val before = last
        if (before == null) {
            last = gray
            if (lean != null && lean.trust == 1f) {
                // Held sideways the picture still comes out upright, a slight tilt stays as it was meant.
                val quarter = (Math.PI / 2).toFloat()
                place = Place(turn = (lean.turn / quarter).roundToInt() * quarter)
                offset = place.turn - lean.turn
            }
            return true
        }
        val motion = measureMotion(before, gray, if (gate.moving) lastMotion else Motion())
        // The content turns one way, so the view turned the other way.
        var turn = place.turn - motion.turn
        if (lean != null && lean.trust > 0) {
            val more = offset ?: (turn - lean.turn).also { offset = it }
            turn += PULL * lean.trust * wrap(lean.turn + more - turn)
        }
        val stepX = -(cos(turn) * motion.dx - sin(turn) * motion.dy) / gray.width
        val stepY = -(sin(turn) * motion.dx + cos(turn) * motion.dy) / gray.width
        val next = Place(place.x + stepX, place.y + stepY, turn, place.zoom + ln(motion.scale))
        if (!gate.take(ns, next)) return false
        val keep = exp(-hypot(stepX, stepY) / DIRECTION_LENGTH)
        dirX = dirX * keep + stepX
        dirY = dirY * keep + stepY
        place = next
        last = gray
        lastMotion = motion
        return true
    }

    private fun wrap(angle: Float) = atan2(sin(angle), cos(angle))

    private companion object {
        const val DIRECTION_LENGTH = 0.08f
        /** Part of the way back to upright per picture: soon enough for a pan, soft enough after looking straight down. */
        const val PULL = 0.3f
    }
}
