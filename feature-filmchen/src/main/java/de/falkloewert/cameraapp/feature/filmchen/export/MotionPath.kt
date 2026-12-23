package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * A single scale for the entire piece avoids breathing. Translations are in GL coordinates, y up. [angle] in radians,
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

/** A correction or a place on the path: shift as in [Shift], angle as in [Turn]. */
private class Pose(val x: Float, val y: Float, val angle: Float)

/**
 * The measured movement of a piece in source time, once for all levels; [smooth] makes the correction of one level.
 * [aspect]: width to height of the encoded frame.
 */
internal class MotionPath(private val aspect: Double = 16.0 / 9) {
    private class Step(val us: Long, val shift: Shift?, val turn: Turn?)
    private val steps = mutableListOf<Step>()

    /** From the frame before: [shift] alone, and with the turn separated out. Null = lost. */
    fun add(us: Long, shift: Shift?, turn: Turn? = null) {
        require(steps.isEmpty() || us > steps.last().us)
        steps += Step(us, shift, turn)
    }

    /** See [Smoothing.track]. [rotation]: how the encoded frames are turned for viewing. */
    fun smooth(rotation: Int, level: StabilizeLevel = StabilizeLevel.NORMAL, checkActive: () -> Unit = {}): CorrectionTrack {
        check(steps.isNotEmpty())
        val points = mutableListOf<Smoothing.Point>()
        for (s in steps) {
            // Strong follows the turn and is lost only where both are; normal stays with the shift alone.
            val move = if (level == StabilizeLevel.STRONG) s.turn ?: s.shift?.let { Turn(it, 0f) } else s.shift?.let { Turn(it, 0f) }
            val prev = points.lastOrNull()
            points += if (prev == null || move == null || s.us - prev.us > MAX_GAP_US) {
                Smoothing.Point(s.us, 0.0, 0.0, 0.0, points.size)
            } else {
                Smoothing.Point(s.us, prev.x + move.shift.x, prev.y + move.shift.y, prev.angle + move.angle, prev.shot)
            }
        }
        return when (level) {
            StabilizeLevel.NORMAL -> Smoothing(points, aspect, windowUs = 1_000_000L, maxMargin = 0.079f)
            StabilizeLevel.STRONG -> Smoothing(points, aspect, windowUs = 2_000_000L, maxMargin = 0.149f)
        }.track(rotation, checkActive)
    }

    private companion object {
        /** A longer gap between two frames starts a new shot. */
        const val MAX_GAP_US = 250_000L
    }
}

/** Scene trajectory of a piece. A lost match starts a new shot, never smoothed across. */
private class Smoothing(private val points: List<Point>, private val aspect: Double, private val windowUs: Long, private val maxMargin: Float) {
    class Point(val us: Long, val x: Double, val y: Double, val angle: Double, val shot: Int)

    /**
     * Triangular time window of up to [windowUs] on both sides: long enough for the sway and steps of a handheld
     * walk (0.5 to 2 Hz), while a steady pan stays a pan. Where the correction would leave the margin (a fast turn),
     * the window narrows, and gradually before and after, so the picture neither jumps nor sticks at the margin.
     */
    fun track(rotation: Int, checkActive: () -> Unit): CorrectionTrack {
        val ends = IntArray(points.size)
        for (i in points.indices.reversed()) {
            ends[i] = if (i < points.lastIndex && points[i + 1].shot == points[i].shot) ends[i + 1] else i
        }
        val windows = LongArray(points.size) { i ->
            checkActive()
            // Not longer than the shot, so mirroring it once fills the window on both sides.
            var window = (points[ends[i]].us - points[points[i].shot].us).coerceIn(1L, windowUs)
            while (window > MIN_WINDOW_US && !offset(i, ends[i], window).fits()) window = window * 3 / 4
            window
        }
        fun ease(i: Int, from: Int) {
            if (points[i].shot == points[from].shot) windows[i] = minOf(windows[i], windows[from] + abs(points[i].us - points[from].us) / 2)
        }
        for (i in 1..points.lastIndex) ease(i, i - 1)
        for (i in points.lastIndex - 1 downTo 0) ease(i, i + 1)

        var margin = 0f
        val samples = points.mapIndexed { i, p ->
            checkActive()
            val raw = offset(i, ends[i], windows[i])
            val x = raw.x.coerceIn(-maxMargin, maxMargin)
            val y = raw.y.coerceIn(-maxMargin, maxMargin)
            var angle = raw.angle
            // Rare: even the shortest window does not fit. The shift stays, the turn gives way.
            while (angle != 0f && !Pose(x, y, angle).fits()) angle = if (abs(angle) < 0.0005f) 0f else angle * 0.8f
            margin = maxOf(margin, margin(Pose(x, y, angle)))
            // The decoder gives unrotated buffers. Media3 effects see upright video.
            val upright = when (rotation) {
                90 -> Shift(-y, x)
                180 -> Shift(-x, -y)
                270 -> Shift(y, -x)
                else -> Shift(x, y)
            }
            Correction(p.us - points.first().us, upright, angle)
        }
        // At most [maxMargin] on each side. A small allowance avoids edge sampling at the extreme shift.
        val scale = if (margin == 0f) 1f else 1f / (1f - 2f * (margin + 0.001f))
        val turned = rotation == 90 || rotation == 270
        return CorrectionTrack(samples, scale, (if (turned) 1 / aspect else aspect).toFloat())
    }

    /** From point [i] to the smoothed path. Beyond its first and last point ([end]) the shot goes on point-mirrored. */
    private fun offset(i: Int, end: Int, window: Long): Pose {
        val p = points[i]
        var dx = 0.0
        var dy = 0.0
        var turn = 0.0
        var total = window.toDouble()
        for (step in intArrayOf(-1, 1)) {
            val edge = if (step < 0) p.shot else end
            var j = i + step
            while (true) {
                val inside = if (step < 0) j >= edge else j <= edge
                val q = points[if (inside) j else (2 * edge - j).takeIf { it in p.shot..end } ?: break]
                val e = points[edge]
                val weight = window - abs((if (inside) q.us else 2 * e.us - q.us) - p.us)
                if (weight <= 0) break
                dx += ((if (inside) q.x else 2 * e.x - q.x) - p.x) * weight
                dy += ((if (inside) q.y else 2 * e.y - q.y) - p.y) * weight
                // A tilt sways around level and does not go on like a pan: mirrored plainly, so it is calm at the ends too.
                turn += (q.angle - p.angle) * weight
                total += weight
                j += step
            }
        }
        return Pose((dx / total).toFloat(), (dy / total).toFloat(), (turn / total).toFloat())
    }

    private fun Pose.fits() = margin(this) <= maxMargin

    /** What must go on each side so that no corner of the picture shows the outside: more than the shift once it turns. */
    private fun margin(p: Pose): Float {
        if (p.angle == 0f) return maxOf(abs(p.x), abs(p.y))
        val c = cos(p.angle.toDouble())
        val s = sin(p.angle.toDouble())
        // Seen from the turned source: the shown frame is a tilted box, moved by the shift.
        val x = abs(c * p.x * aspect + s * p.y)
        val y = abs(c * p.y - s * p.x * aspect)
        val shown = minOf((aspect - 2 * x) / (c * aspect + abs(s)), (1 - 2 * y) / (c + abs(s) * aspect))
        return ((1 - shown) / 2).toFloat()
    }

    private companion object {
        const val MIN_WINDOW_US = 60_000L
    }
}

internal data class Correction(val us: Long, val shift: Shift, val angle: Float)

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
        return Warp(scale, 2 * scale * x, -2 * scale * y, a.angle + (b.angle - a.angle) * f, aspect)
    }
}
