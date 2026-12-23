package de.falkloewert.cameraapp.feature.filmchen.export

import kotlin.math.abs
import kotlin.math.sqrt

/** Displacement of scene detail as a fraction of the encoded frame, right and down positive. */
internal data class Shift(val x: Float, val y: Float)

/** [shift] of the middle of the frame, a turn about it in radians, clockwise positive, and how much larger the scene got, 0.01 = 1 % (#291). */
internal data class Move(val shift: Shift, val angle: Float = 0f, val zoom: Float = 0f)

/**
 * Camera movement between two frames from the whole picture (#291): the best plain shift on a small copy, refined to
 * shift, turn and zoom on ever larger ones. Uses every bit of structure, so it holds on through hard shaking, blur
 * and dim light, where matching small blocks lost it. What does not follow the camera (a moving subject) loses its
 * weight. No image data leaves the pair. The grid covers the whole encoded frame, even when its aspect ratio differs.
 */
internal object MotionTracker {
    const val WIDTH = 288
    const val HEIGHT = 160

    internal class Level(val w: Int, val h: Int, val px: FloatArray)

    /** [aspect]: width to height of the encoded frame, which the grid stretches. */
    class Frame(val pixels: IntArray, val aspect: Double = WIDTH.toDouble() / HEIGHT) {
        private val levels = buildList {
            add(Level(WIDTH, HEIGHT, FloatArray(pixels.size) { pixels[it].toFloat() }))
            repeat(2) { add(half(last())) }
        }

        private fun half(l: Level): Level {
            val w = l.w / 2
            return Level(w, l.h / 2, FloatArray(w * (l.h / 2)) { i ->
                val j = i / w * 2 * l.w + i % w * 2
                (l.px[j] + l.px[j + 1] + l.px[j + l.w] + l.px[j + l.w + 1]) / 4
            })
        }

        /** 0 = the grid itself, each further one half as large. */
        fun at(i: Int): Level = levels[i]
    }

    /** What both frames show inside bars or empty borders, in fractions of the frame. */
    private class Box(val left: Double, val top: Double, val right: Double, val bottom: Double)

    /** A [Move] with the shift in frame heights. */
    private class Fit(val x: Double, val y: Double, val angle: Double, val zoom: Double)

    /** Null breaks the trajectory at cuts and featureless images. */
    fun track(before: Frame, after: Frame): Move? {
        val aspect = before.aspect
        val box = box(before, after) ?: return null
        var move = search(before.at(2), after.at(2), box, aspect)
        move = refine(before.at(2), after.at(2), box, aspect, move, rounds = 10, step = 1)
        move = refine(before.at(1), after.at(1), box, aspect, move, rounds = 5, step = 1)
        move = refine(before.at(0), after.at(0), box, aspect, move, rounds = 3, step = 2)
        if (likeness(before.at(1), after.at(1), box, aspect, move) < MIN_LIKENESS) return null
        return Move(Shift((move.x / aspect).toFloat(), move.y.toFloat()), move.angle.toFloat(), move.zoom.toFloat())
    }

    /** Flat rows and columns at the edges say nothing, and the edge of a bar would hold the picture still. */
    private fun box(a: Frame, b: Frame): Box? {
        fun flat(start: Int, step: Int, count: Int): Boolean = listOf(a.pixels, b.pixels).any { px ->
            var low = 255
            var high = 0
            for (i in 0 until count) {
                val v = px[start + i * step]
                low = minOf(low, v)
                high = maxOf(high, v)
            }
            high - low < FLAT
        }
        fun row(y: Int) = flat(y * WIDTH, 1, WIDTH)
        fun col(x: Int) = flat(x, WIDTH, HEIGHT)
        val top = (0 until HEIGHT).firstOrNull { !row(it) } ?: return null
        val bottom = (HEIGHT - 1 downTo 0).first { !row(it) }
        val left = (0 until WIDTH).firstOrNull { !col(it) } ?: return null
        val right = (WIDTH - 1 downTo 0).first { !col(it) }
        fun inset(edge: Int, cut: Boolean) = if (cut) edge + 4 else 0 // past the soft edge, on the small copies too
        val box = Box(
            inset(left, left > 0).toDouble() / WIDTH, inset(top, top > 0).toDouble() / HEIGHT,
            1 - inset(WIDTH - 1 - right, right < WIDTH - 1).toDouble() / WIDTH, 1 - inset(HEIGHT - 1 - bottom, bottom < HEIGHT - 1).toDouble() / HEIGHT,
        )
        return box.takeIf { it.right - it.left > 0.25 && it.bottom - it.top > 0.25 }
    }

    /** Best whole-pixel shift, up to an eighth of the width. Compared without the mean, so a change of exposure is no movement. */
    private fun search(a: Level, b: Level, box: Box, aspect: Double): Fit {
        val x0 = (box.left * a.w).toInt()
        val x1 = (box.right * a.w).toInt()
        val y0 = (box.top * a.h).toInt()
        val y1 = (box.bottom * a.h).toInt()
        var best = Float.MAX_VALUE
        var bx = 0
        var by = 0
        for (dy in -REACH..REACH) for (dx in -REACH..REACH) {
            val fromX = maxOf(x0, x0 - dx)
            val toX = minOf(x1, x1 - dx)
            val fromY = maxOf(y0, y0 - dy)
            val toY = minOf(y1, y1 - dy)
            val count = (toX - fromX) * (toY - fromY)
            if (toX - fromX < 4 || toY - fromY < 4) continue
            var mean = 0f
            for (y in fromY until toY) for (x in fromX until toX) mean += a.px[y * a.w + x] - b.px[(y + dy) * b.w + x + dx]
            mean /= count
            var cost = 0f
            for (y in fromY until toY) for (x in fromX until toX) cost += abs(a.px[y * a.w + x] - b.px[(y + dy) * b.w + x + dx] - mean)
            cost /= count
            if (cost < best) {
                best = cost
                bx = dx
                by = dy
            }
        }
        return Fit(bx * aspect / a.w, by.toDouble() / a.h, 0.0, 0.0)
    }

    /** Calls [visit] with the index in [a] and the value of [b] where [move] takes that pixel, for all that stay in the [box]. */
    private inline fun forMoved(a: Level, b: Level, box: Box, aspect: Double, move: Fit, step: Int, visit: (i: Int, x: Float, y: Float, value: Float) -> Unit) {
        val sx = a.w / aspect
        val left = maxOf(box.left * a.w, 0.0)
        val right = minOf(box.right * a.w, a.w.toDouble()) - 1
        val top = maxOf(box.top * a.h, 0.0)
        val bottom = minOf(box.bottom * a.h, a.h.toDouble()) - 1
        for (j in top.toInt() + step / 2..bottom.toInt() step step) {
            val y = (j - (a.h - 1) / 2.0) / a.h
            for (i in left.toInt() + step / 2..right.toInt() step step) {
                val x = (i - (a.w - 1) / 2.0) / sx
                val px = i + (move.x - move.angle * y + move.zoom * x) * sx
                val py = j + (move.y + move.angle * x + move.zoom * y) * a.h
                if (px < left || py < top || px >= right || py >= bottom) continue
                val ix = px.toInt()
                val iy = py.toInt()
                val fx = (px - ix).toFloat()
                val fy = (py - iy).toFloat()
                val o = iy * b.w + ix
                val value = (b.px[o] * (1 - fx) + b.px[o + 1] * fx) * (1 - fy) + (b.px[o + b.w] * (1 - fx) + b.px[o + b.w + 1] * fx) * fy
                visit(j * a.w + i, x.toFloat(), y.toFloat(), value)
            }
        }
    }

    /** Gauss-Newton on the brightness difference, with less weight the worse a pixel fits. */
    private fun refine(a: Level, b: Level, box: Box, aspect: Double, start: Fit, rounds: Int, step: Int): Fit {
        var move = start
        val gx = FloatArray(a.px.size)
        val gy = FloatArray(a.px.size)
        for (y in 1 until a.h - 1) for (x in 1 until a.w - 1) {
            val i = y * a.w + x
            gx[i] = (a.px[i + 1] - a.px[i - 1]) / 2 * (a.w / aspect).toFloat()
            gy[i] = (a.px[i + a.w] - a.px[i - a.w]) / 2 * a.h
        }
        repeat(rounds) {
            // Median and spread by counting in half grey levels: brighter as a whole is no movement.
            val counts = IntArray(1025)
            var n = 0
            forMoved(a, b, box, aspect, move, step) { i, _, _, v ->
                counts[((a.px[i] - v) * 2 + 512).toInt()]++
                n++
            }
            if (n < 100) return move
            val middle = (counts.median(n) - 512) / 2f + 0.25f
            val spread = IntArray(1025)
            for (k in counts.indices) spread[minOf(abs(k - (middle * 2 + 512).toInt()), 1024)] += counts[k]
            val soft = 2 * (1.4826f * spread.median(n) / 2f + 1f)

            val m = Array(5) { DoubleArray(6) }
            val g = FloatArray(5).also { it[4] = 1f }
            forMoved(a, b, box, aspect, move, step) { i, x, y, v ->
                val r = a.px[i] - v - middle
                val q = 1 / (1 + (r / soft) * (r / soft))
                val weight = q * q
                g[0] = gx[i]
                g[1] = gy[i]
                g[2] = gy[i] * x - gx[i] * y
                g[3] = gx[i] * x + gy[i] * y
                for (row in 0 until 5) {
                    val w = weight * g[row]
                    for (col in row until 5) m[row][col] += (w * g[col]).toDouble()
                    m[row][5] += (w * r).toDouble()
                }
            }
            for (row in 0 until 5) {
                for (col in 0 until row) m[row][col] = m[col][row]
            }
            for (row in 0 until 5) m[row][row] = m[row][row] * 1.0001 + 1e-3
            val d = solve(m)
            move = Fit(move.x + d[0], move.y + d[1], move.angle + d[2], move.zoom + d[3])
            if ((0 until 4).all { abs(d[it]) < 2e-5 }) return move
        }
        return move
    }

    private fun IntArray.median(n: Int): Int {
        var seen = 0
        return indices.first { seen += this[it]; seen * 2 >= n }
    }

    /** Gauss elimination with pivots; the last column is the right-hand side. */
    private fun solve(m: Array<DoubleArray>): DoubleArray {
        val n = m.size
        for (c in 0 until n) {
            val p = (c until n).maxBy { abs(m[it][c]) }
            m[c] = m[p].also { m[p] = m[c] }
            for (r in c + 1 until n) {
                val f = m[r][c] / m[c][c]
                for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) x[r] = (m[r][n] - (r + 1 until n).sumOf { m[r][it] * x[it] }) / m[r][r]
        return x
    }

    /**
     * How well the moved picture matches, 1 = the same: the median of the correlation in 24 fields, so every region has
     * one vote and a moving subject cannot call it off. Between two scenes it is near 0.
     */
    private fun likeness(a: Level, b: Level, box: Box, aspect: Double, move: Fit): Double {
        val s = Array(24) { DoubleArray(6) }
        forMoved(a, b, box, aspect, move, 1) { i, _, _, v ->
            val f = s[i / a.w * 4 / a.h * 6 + i % a.w * 6 / a.w]
            val p = a.px[i].toDouble()
            f[0] += 1.0
            f[1] += p
            f[2] += v.toDouble()
            f[3] += p * p
            f[4] += (v * v).toDouble()
            f[5] += p * v
        }
        val fields = s.mapNotNull { f ->
            if (f[0] < a.px.size / 24 * 0.5) return@mapNotNull null
            val before = f[3] / f[0] - f[1] * f[1] / f[0] / f[0]
            val after = f[4] / f[0] - f[2] * f[2] / f[0] / f[0]
            if (before < 4) null else if (after < 0.01) 0.0 else (f[5] / f[0] - f[1] * f[2] / f[0] / f[0]) / sqrt(before * after)
        }
        return if (fields.size < 4) 0.0 else fields.sorted()[fields.size / 2]
    }

    private const val REACH = 9
    private const val FLAT = 14
    private const val MIN_LIKENESS = 0.5
}
