package de.falkloewert.cameraapp.feature.filmchen.export

import kotlin.math.abs
import kotlin.math.roundToLong

/** A single scale for the entire piece avoids breathing. Translations are in GL coordinates, y up. */
internal data class Warp(val scale: Float, val x: Float, val y: Float)

/** Timestamped scene trajectory in source time. A lost match starts a new shot, never smoothed across. */
internal class MotionPath {
    private data class Point(val us: Long, val x: Double, val y: Double, val shot: Int)
    private val points = mutableListOf<Point>()

    fun add(us: Long, shift: Shift?) {
        val prev = points.lastOrNull()
        require(prev == null || us > prev.us)
        points += if (prev == null || shift == null || us - prev.us > MAX_GAP_US) {
            Point(us, 0.0, 0.0, points.size)
        } else {
            Point(us, prev.x + shift.x, prev.y + shift.y, prev.shot)
        }
    }

    /**
     * Triangular time window of up to [WINDOW_US] on both sides: long enough for the sway and steps of a handheld
     * walk (0.5 to 2 Hz), while a steady pan stays a pan. Where the correction would leave the margin (a fast turn),
     * the window narrows, and gradually before and after, so the picture neither jumps nor sticks at the margin.
     */
    fun smooth(rotation: Int, checkActive: () -> Unit = {}): CorrectionTrack {
        check(points.isNotEmpty())
        val ends = IntArray(points.size)
        for (i in points.indices.reversed()) {
            ends[i] = if (i < points.lastIndex && points[i + 1].shot == points[i].shot) ends[i + 1] else i
        }
        val windows = LongArray(points.size) { i ->
            checkActive()
            // Not longer than the shot, so mirroring it once fills the window on both sides.
            var window = (points[ends[i]].us - points[points[i].shot].us).coerceIn(1L, WINDOW_US)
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
            val x = raw.x.coerceIn(-MAX_MARGIN, MAX_MARGIN)
            val y = raw.y.coerceIn(-MAX_MARGIN, MAX_MARGIN)
            margin = maxOf(margin, abs(x), abs(y))
            // The decoder gives unrotated buffers. Media3 effects see upright video.
            val upright = when (rotation) {
                90 -> Shift(-y, x)
                180 -> Shift(-x, -y)
                270 -> Shift(y, -x)
                else -> Shift(x, y)
            }
            Correction(p.us - points.first().us, upright)
        }
        // At most 8% on each side. A small allowance avoids edge sampling at the extreme shift.
        val scale = if (margin == 0f) 1f else 1f / (1f - 2f * (margin + 0.001f))
        return CorrectionTrack(samples, scale)
    }

    /** From point [i] to the smoothed path. Beyond its first and last point ([end]) the shot goes on point-mirrored. */
    private fun offset(i: Int, end: Int, window: Long): Shift {
        val p = points[i]
        var dx = 0.0
        var dy = 0.0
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
                total += weight
                j += step
            }
        }
        return Shift((dx / total).toFloat(), (dy / total).toFloat())
    }

    private fun Shift.fits() = abs(x) <= MAX_MARGIN && abs(y) <= MAX_MARGIN

    private companion object {
        const val WINDOW_US = 1_000_000L
        const val MIN_WINDOW_US = 60_000L
        /** A longer gap between two frames starts a new shot. */
        const val MAX_GAP_US = 250_000L
        const val MAX_MARGIN = 0.079f
    }
}

internal data class Correction(val us: Long, val shift: Shift)

internal class CorrectionTrack(private val samples: List<Correction>, private val scale: Float) {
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
        return Warp(scale, 2 * scale * x, -2 * scale * y)
    }
}
