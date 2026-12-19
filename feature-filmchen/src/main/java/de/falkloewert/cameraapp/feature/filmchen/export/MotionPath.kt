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
        points += if (prev == null || shift == null || us - prev.us > WINDOW_US) {
            Point(us, 0.0, 0.0, points.size)
        } else {
            Point(us, prev.x + shift.x, prev.y + shift.y, prev.shot)
        }
    }

    /** Triangular time window, not a frame count. A steady pan through the window stays a pan. */
    fun smooth(rotation: Int, checkActive: () -> Unit = {}): CorrectionTrack {
        check(points.isNotEmpty())
        var margin = 0f
        val samples = points.mapIndexed { i, p ->
            checkActive()
            var dx = 0.0
            var dy = 0.0
            var total = 0.0
            var first = i
            while (first > p.shot && p.us - points[first - 1].us < WINDOW_US) first--
            for (j in first..points.lastIndex) {
                val q = points[j]
                val weight = WINDOW_US - abs(q.us - p.us)
                if (q.shot != p.shot || weight <= 0) break
                dx += (q.x - p.x) * weight
                dy += (q.y - p.y) * weight
                total += weight
            }
            val x = (dx / total).toFloat().coerceIn(-MAX_MARGIN, MAX_MARGIN)
            val y = (dy / total).toFloat().coerceIn(-MAX_MARGIN, MAX_MARGIN)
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
        // At most 5% on each side. A small allowance avoids edge sampling at the extreme shift.
        val scale = if (margin == 0f) 1f else 1f / (1f - 2f * (margin + 0.001f))
        return CorrectionTrack(samples, scale)
    }

    private companion object {
        const val WINDOW_US = 250_000L
        const val MAX_MARGIN = 0.049f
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
