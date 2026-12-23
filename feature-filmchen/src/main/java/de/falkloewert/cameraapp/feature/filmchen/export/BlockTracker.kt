package de.falkloewert.cameraapp.feature.filmchen.export

import kotlin.math.abs

/** Displacement of scene detail as a fraction of the encoded frame, right and down positive. */
internal data class Shift(val x: Float, val y: Float)

/**
 * Sparse block flow on two luma pyramid levels. Every region gets one vote so a moving subject with
 * many corners cannot overwhelm a quieter background. No tracked objects or image data leave the pair.
 * The analysis grid covers the whole encoded frame, even when its aspect ratio differs from the grid.
 */
internal object BlockTracker {
    const val WIDTH = 288
    const val HEIGHT = 160
    private const val HALF = WIDTH / 2
    private const val PATCH = 12

    class Frame(val pixels: IntArray) {
        val coarse = IntArray(HALF * (HEIGHT / 2)) { i ->
            val j = (i / HALF) * 2 * WIDTH + i % HALF * 2
            (pixels[j] + pixels[j + 1] + pixels[j + WIDTH] + pixels[j + WIDTH + 1]) / 4
        }
    }

    /** Null breaks the trajectory at cuts, featureless images and inconsistent flow. */
    fun track(before: Frame, after: Frame): Shift? {
        val votes = mutableListOf<Shift>()
        for (row in 0 until 4) {
            for (col in 0 until 6) {
                val x = 26 + col * 46
                val y = 26 + row * 36
                match(before, after, x, y)?.let(votes::add)
            }
        }
        if (votes.size < 4) return null
        val mx = votes.map { it.x }.sorted()[votes.size / 2]
        val my = votes.map { it.y }.sorted()[votes.size / 2]
        val consistent = votes.filter { abs(it.x - mx) <= 1.6f && abs(it.y - my) <= 1.6f }
        if (consistent.size < 4 || consistent.size * 2 < votes.size) return null
        return Shift(
            consistent.sumOf { it.x.toDouble() }.toFloat() / consistent.size / WIDTH,
            consistent.sumOf { it.y.toDouble() }.toFloat() / consistent.size / HEIGHT,
        )
    }

    private fun match(a: Frame, b: Frame, x: Int, y: Int): Shift? {
        val start = (y - PATCH / 2) * WIDTH + x - PATCH / 2
        // Reject flat blocks, including the bars of letterboxed input.
        var low = 255
        var high = 0
        for (r in 0 until PATCH) for (c in 0 until PATCH) {
            val value = a.pixels[start + r * WIDTH + c]
            low = minOf(low, value)
            high = maxOf(high, value)
        }
        if (high - low < 14) return null
        val coarseStart = (y / 2 - PATCH / 2) * HALF + x / 2 - PATCH / 2
        val rough = search(a.coarse, b.coarse, HALF, coarseStart, 0, 0, 7, 6)
        val fine = search(a.pixels, b.pixels, WIDTH, start, 2 * rough.x, 2 * rough.y, 2, 2)
        if (fine.cost > PATCH * PATCH * 28) return null
        val at = start + fine.y * WIDTH + fine.x
        // Quadratic minimum of the three adjacent costs for subpixel precision at output resolution.
        fun refine(step: Int): Float {
            val left = sad(a.pixels, b.pixels, WIDTH, start, at - step)
            val right = sad(a.pixels, b.pixels, WIDTH, start, at + step)
            val curvature = left + right - 2 * fine.cost
            if (curvature <= 0) return 0f
            return ((left - right) * 0.5f / curvature).coerceIn(-0.5f, 0.5f)
        }
        return Shift(fine.x + refine(1), fine.y + refine(WIDTH))
    }

    private data class Match(val x: Int, val y: Int, val cost: Int)

    private fun search(
        a: IntArray, b: IntArray, stride: Int, start: Int,
        cx: Int, cy: Int, rx: Int, ry: Int,
    ): Match {
        var bx = cx
        var by = cy
        var best = sad(a, b, stride, start, start + cy * stride + cx)
        for (dy in cy - ry..cy + ry) for (dx in cx - rx..cx + rx) {
            val cost = sad(a, b, stride, start, start + dy * stride + dx, best)
            if (cost < best) {
                bx = dx
                by = dy
                best = cost
            }
        }
        return Match(bx, by, best)
    }

    private fun sad(a: IntArray, b: IntArray, stride: Int, start: Int, at: Int, limit: Int = Int.MAX_VALUE): Int {
        var sum = 0
        for (r in 0 until PATCH) {
            val row = r * stride
            for (c in row until row + PATCH) sum += abs(a[start + c] - b[at + c])
            if (sum >= limit) break
        }
        return sum
    }
}
