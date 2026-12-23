package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * [scale]: one crop for the entire piece, times the correction of the zoom. Translations are in GL coordinates, y up. [angle] in radians,
 * clockwise as seen, in a frame of [aspect] width to height.
 */
internal data class Warp(val scale: Float, val x: Float, val y: Float, val angle: Float = 0f, val aspect: Float = 1f) {
    /** Row by row for android.graphics.Matrix. GL squeezes the frame into a square, so the turn needs its aspect. */
    fun matrix(): FloatArray {
        val c = scale * cos(angle)
        val s = scale * sin(angle)
        return floatArrayOf(c, s / aspect, x, -s * aspect, c, y, 0f, 0f, 1f)
    }
}

/**
 * The measured movement of a piece in source time, once for all levels; [smooth] makes the correction of one level.
 * [aspect]: width to height of the encoded frame.
 */
internal class MotionPath(private val aspect: Double = 16.0 / 9) {
    private class Step(val us: Long, val move: Move?)
    private val steps = mutableListOf<Step>()

    /** [move] from the frame before. Null = lost. */
    fun add(us: Long, move: Move?) {
        require(steps.isEmpty() || us > steps.last().us)
        steps += Step(us, move)
    }

    /** See [Smoothing]. A lost match starts a new shot, never smoothed across. [rotation]: how the encoded frames are turned for viewing. */
    fun smooth(rotation: Int, level: StabilizeLevel = StabilizeLevel.NORMAL, checkActive: () -> Unit = {}): CorrectionTrack {
        check(steps.isNotEmpty())
        val smoothing = when (level) {
            StabilizeLevel.NORMAL -> Smoothing(aspect, calmUs = 2_000_000L, maxMargin = 0.079)
            StabilizeLevel.STRONG -> Smoothing(aspect, calmUs = 4_000_000L, maxMargin = 0.149)
        }
        val poses = mutableListOf<Pose>()
        var from = 0
        for (i in 1..steps.size) {
            if (i < steps.size && steps[i].move != null && steps[i].us - steps[i - 1].us <= MAX_GAP_US) continue
            val shot = steps.subList(from, i)
            val moves = shot.drop(1).map { s ->
                s.move!!.let { Pose(it.shift.x * aspect, it.shift.y.toDouble(), it.angle.toDouble(), ln(1.0 + it.zoom)) }
            }
            poses += smoothing.correct(LongArray(shot.size) { shot[it].us }, moves, checkActive)
            from = i
        }
        val samples = poses.mapIndexed { i, p ->
            val x = (p.x / aspect).toFloat()
            val y = p.y.toFloat()
            // The decoder gives unrotated buffers. Media3 effects see upright video.
            val upright = when (rotation) {
                90 -> Shift(-y, x)
                180 -> Shift(-x, -y)
                270 -> Shift(y, -x)
                else -> Shift(x, y)
            }
            Correction(steps[i].us - steps.first().us, upright, p.angle.toFloat(), p.zoom.toFloat())
        }
        // Only as much as the piece needs. A small allowance avoids edge sampling at the extreme shift.
        val margin = poses.maxOf { it.margin(aspect) }
        val scale = if (margin < 1e-6) 1f else (1 / (1 - 2 * (margin + 0.001))).toFloat()
        val turned = rotation == 90 || rotation == 270
        return CorrectionTrack(samples, scale, (if (turned) 1 / aspect else aspect).toFloat())
    }

    private companion object {
        /** A longer gap between two frames starts a new shot. */
        const val MAX_GAP_US = 250_000L
    }
}

/** A movement, a correction or a place on the path, in frame heights and radians, [zoom] as a logarithm so that it adds up. */
private class Pose(val x: Double, val y: Double, val angle: Double, val zoom: Double) {
    operator fun plus(o: Pose) = Pose(x + o.x, y + o.y, angle + o.angle, zoom + o.zoom)
    operator fun minus(o: Pose) = Pose(x - o.x, y - o.y, angle - o.angle, zoom - o.zoom)
    operator fun times(f: Double) = Pose(x * f, y * f, angle * f, zoom * f)

    /** What must go on each side so that no corner of the picture shows the outside: more than the shift once it turns or shrinks. */
    fun margin(aspect: Double): Double {
        val c = cos(angle)
        val s = sin(angle)
        // Seen from the turned source: the shown frame is a tilted box, moved by the shift.
        val left = abs(c * x + s * y)
        val up = abs(c * y - s * x)
        val size = exp(zoom)
        return (1 - minOf((aspect * size - 2 * left) / (c * aspect + abs(s)), (size - 2 * up) / (c + abs(s) * aspect))) / 2
    }
}

/**
 * The calmest path through a shot that the margin allows (#291). It bends as little as possible (least squares on its
 * acceleration, like a dolly) and may leave the real camera path by up to [maxMargin]. Sway faster than [calmUs]
 * disappears, a steady pan stays as it is. Where the margin does not suffice, the real path pulls harder on just that
 * spot, and the calm path swings by it instead of jerking along. So the whole margin that is cut away is also used.
 */
private class Smoothing(private val aspect: Double, private val calmUs: Long, private val maxMargin: Double) {
    /** The corrections at the times [us] of one shot; [moves] lead from each frame to the next. */
    fun correct(us: LongArray, moves: List<Pose>, checkActive: () -> Unit): List<Pose> {
        val n = us.size
        if (n < 3) return List(n) { STILL }
        val aim = maxMargin * 0.96 // the search ends near its aim, not on it
        var steps = moves
        var out = emptyList<Pose>()
        repeat(CHAINS) {
            val path = steps.runningFold(STILL, Pose::plus)
            val pull = DoubleArray(n) { 1.0 }
            repeat(ROUNDS) { round ->
                checkActive()
                val calm = calm(us, path, pull)
                out = List(n) { calm[it] - path[it] }
                if (round < ROUNDS - 1) for (i in 0 until n) pull[i] = maxOf(1.0, pull[i] * (out[i].margin(aspect) / aim).coerceIn(0.05, 20.0).pow(1.5))
            }
            // Turning about the middle also moves what is off it, so movements do not simply add up: what is really
            // left between the corrected frames is the path for the next go.
            steps = moves.indices.map { i -> left(moves[i], out[i], out[i + 1]) - (out[i + 1] - out[i]) }
        }
        return out.map { p ->
            var q = p
            while (q.margin(aspect) > maxMargin) q *= 0.98
            q
        }
    }

    /** [move] as seen when the frame before is shown with [a] and the one after with [b]. */
    private fun left(move: Pose, a: Pose, b: Pose): Pose {
        val angle = b.angle + move.angle - a.angle
        val zoom = b.zoom + move.zoom - a.zoom
        val g = exp(b.zoom)
        val h = exp(zoom)
        val x = g * (move.x * cos(b.angle) - move.y * sin(b.angle)) + b.x
        val y = g * (move.x * sin(b.angle) + move.y * cos(b.angle)) + b.y
        return Pose(x - h * (a.x * cos(angle) - a.y * sin(angle)), y - h * (a.x * sin(angle) + a.y * cos(angle)), angle, zoom)
    }

    /** Smallest sum of [pull] times the squared distance from [path] and the squared acceleration: a band matrix, solved in one pass. */
    private fun calm(us: LongArray, path: List<Pose>, pull: DoubleArray): List<Pose> {
        val n = us.size
        val unit = calmUs / (2 * PI)
        fun gap(i: Int) = (us[i + 1] - us[i]) / unit
        // The band: diagonal and the two beside it.
        val d = DoubleArray(n)
        val e = DoubleArray(n)
        val f = DoubleArray(n)
        val rhs = Array(n) { i ->
            val w = pull[i] * (gap(maxOf(i - 1, 0)) + gap(minOf(i, n - 2))) / 2
            d[i] = w
            path[i] * w
        }
        for (i in 0..n - 3) {
            val g = gap(i)
            val h = gap(i + 1)
            val a = 2 / (g * (g + h))
            val b = -2 / (g * h)
            val c = 2 / (h * (g + h))
            val w = (g + h) / 2
            d[i] += w * a * a
            d[i + 1] += w * b * b
            d[i + 2] += w * c * c
            e[i] += w * a * b
            e[i + 1] += w * b * c
            f[i] += w * a * c
        }
        // L D Lt, forwards and back.
        for (i in 0 until n) {
            if (i + 1 < n) {
                val q = e[i] / d[i]
                d[i + 1] -= q * e[i]
                e[i + 1] -= q * f[i]
                rhs[i + 1] -= rhs[i] * q
            }
            if (i + 2 < n) {
                val q = f[i] / d[i]
                d[i + 2] -= q * f[i]
                rhs[i + 2] -= rhs[i] * q
            }
        }
        for (i in n - 1 downTo 0) {
            var r = rhs[i]
            if (i + 1 < n) r -= rhs[i + 1] * e[i]
            if (i + 2 < n) r -= rhs[i + 2] * f[i]
            rhs[i] = r * (1 / d[i])
        }
        return rhs.toList()
    }

    private companion object {
        val STILL = Pose(0.0, 0.0, 0.0, 0.0)
        const val CHAINS = 2
        const val ROUNDS = 80
    }
}

internal data class Correction(val us: Long, val shift: Shift, val angle: Float, val zoom: Float)

internal class CorrectionTrack(private val samples: List<Correction>, private val scale: Float, private val aspect: Float) {
    /** Media3 delivers speed-adjusted times. Anchor to this item's first visible frame, just like analysis. */
    fun warp(elapsedUs: Long, rate: Double): Warp {
        val sourceUs = (elapsedUs * rate).roundToLong()
        val index = samples.binarySearchBy(sourceUs) { it.us }
        val next = if (index >= 0) index else -index - 1
        val b = samples[next.coerceAtMost(samples.lastIndex)]
        val a = samples[(next - 1).coerceAtLeast(0)]
        val f = if (a == b) 0f else ((sourceUs - a.us).toFloat() / (b.us - a.us)).coerceIn(0f, 1f)
        val x = a.shift.x + (b.shift.x - a.shift.x) * f
        val y = a.shift.y + (b.shift.y - a.shift.y) * f
        // The crop stays the same for the whole piece, only a swaying distance is evened out.
        return Warp(scale * exp(a.zoom + (b.zoom - a.zoom) * f), 2 * scale * x, -2 * scale * y, a.angle + (b.angle - a.angle) * f, aspect)
    }
}
