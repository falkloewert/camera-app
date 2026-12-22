package de.falkloewert.cameraapp.core.ui.components

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/**
 * Scale of a fine wheel (`docs/DESIGN-SYSTEM.md` §6.3): evenly spaced strokes, [marks] on whole strokes with
 * [strokes] of them from one mark to the next, logarithmic in between. Positions count strokes from the first mark.
 */
class WheelScale(private val marks: List<Float>, private val strokes: List<Int>) {
    init {
        require(marks.size >= 2 && strokes.size == marks.size - 1)
        require(marks.first() > 0f && marks.zipWithNext().all { (a, b) -> a < b } && strokes.all { it > 0 })
    }

    private val starts = strokes.runningFold(0, Int::plus)

    fun position(value: Float): Float {
        val i = marks.indexOfLast { it <= value }.coerceIn(0, strokes.lastIndex)
        return starts[i] + strokes[i] * (ln(value / marks[i]) / ln(marks[i + 1] / marks[i]))
    }

    fun value(position: Float): Float {
        val i = starts.indexOfLast { it <= position }.coerceIn(0, strokes.lastIndex)
        return marks[i] * (marks[i + 1] / marks[i]).pow((position - starts[i]) / strokes[i])
    }

    /** The mark on [stroke], null for the plain strokes in between. */
    fun markAt(stroke: Int): Float? = starts.indexOf(stroke).takeIf { it >= 0 }?.let(marks::get)

    /** The strokes inside [range]; a camera that reports 0.51 instead of 0.5 keeps its end mark. */
    fun strokesIn(range: ClosedFloatingPointRange<Float>): IntRange =
        ceil(position(range.start) - EDGE_TOLERANCE).toInt()..floor(position(range.endInclusive) + EDGE_TOLERANCE).toInt()

    /** Whether a stroke passes the pointer on the way from one value to the other. */
    fun crossesStroke(from: Float, to: Float): Boolean = floor(position(from)) != floor(position(to))

    private companion object {
        const val EDGE_TOLERANCE = 0.2f
    }
}
