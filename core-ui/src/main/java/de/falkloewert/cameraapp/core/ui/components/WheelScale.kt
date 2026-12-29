package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** What a [WheelPill] turns: strokes on a line, counted from the first mark, and the value at each place. */
interface Wheel {
    /** Room between two strokes. */
    val spacing: Dp

    /** It glides after the finger, so a jump from step to step is a quick move; false: it sticks to the finger. */
    val glides: Boolean
    fun position(value: Float): Float
    fun value(position: Float): Float

    /** The mark on [stroke], null for a plain stroke. */
    fun markAt(stroke: Int): Float?

    /** The strokes inside [range]; a place left out stays empty. */
    fun strokesIn(range: ClosedFloatingPointRange<Float>): Iterable<Int>

    /** Whether to tick on the way from one value to the other. */
    fun crossesStroke(from: Float, to: Float): Boolean
}

/**
 * [count] fixed steps, the value is the step's index (#217, #377). The scale stands still on a step and jumps to the next,
 * all of them equally far apart whatever they stand for. The ones in [marks] have a big stroke, the others a small one.
 * With [wayOut] step 0 leaves the numbers (no limit, automatic) and stands [APART] strokes away, so a quick pull to the
 * lowest number does not end up there.
 */
class StepScale(private val count: Int, private val marks: Set<Int>, wayOut: Boolean = true) : Wheel {
    private val apart = if (wayOut) APART else 1

    init {
        require(count >= 2)
    }

    override val spacing = 12.dp
    override val glides = true
    override fun position(value: Float) = stroke(value.roundToInt()).toFloat()

    override fun value(position: Float): Float =
        if (position < apart / 2f) 0f else step(position.roundToInt()).coerceIn(1, count - 1).toFloat()

    override fun markAt(stroke: Int): Float? = (if (stroke == 0) 0 else step(stroke)).takeIf { it in marks }?.toFloat()

    override fun strokesIn(range: ClosedFloatingPointRange<Float>) =
        (range.start.roundToInt()..range.endInclusive.roundToInt()).map(::stroke)

    override fun crossesStroke(from: Float, to: Float) = from.roundToInt() != to.roundToInt()

    private fun stroke(step: Int) = if (step <= 0) 0 else step - 1 + apart
    private fun step(stroke: Int) = stroke - apart + 1

    private companion object {
        const val APART = 4
    }
}

/**
 * Scale of a fine wheel (`docs/DESIGN-SYSTEM.md` §6.3): evenly spaced strokes, [marks] on whole strokes with
 * [strokes] of them from one mark to the next, logarithmic in between. Positions count strokes from the first mark.
 */
class WheelScale(private val marks: List<Float>, private val strokes: List<Int>) : Wheel {
    override val spacing = CameraUiMetrics.WheelStrokeSpacing
    override val glides = false

    init {
        require(marks.size >= 2 && strokes.size == marks.size - 1)
        require(marks.first() > 0f && marks.zipWithNext().all { (a, b) -> a < b } && strokes.all { it > 0 })
    }

    private val starts = strokes.runningFold(0, Int::plus)

    override fun position(value: Float): Float {
        val i = marks.indexOfLast { it <= value }.coerceIn(0, strokes.lastIndex)
        return starts[i] + strokes[i] * (ln(value / marks[i]) / ln(marks[i + 1] / marks[i]))
    }

    override fun value(position: Float): Float {
        val i = starts.indexOfLast { it <= position }.coerceIn(0, strokes.lastIndex)
        return marks[i] * (marks[i + 1] / marks[i]).pow((position - starts[i]) / strokes[i])
    }

    override fun markAt(stroke: Int): Float? = starts.indexOf(stroke).takeIf { it >= 0 }?.let(marks::get)

    /** A camera that reports 0.51 instead of 0.5 keeps its end mark. */
    override fun strokesIn(range: ClosedFloatingPointRange<Float>): IntRange =
        ceil(position(range.start) - EDGE_TOLERANCE).toInt()..floor(position(range.endInclusive) + EDGE_TOLERANCE).toInt()

    /** A stroke passes the pointer. */
    override fun crossesStroke(from: Float, to: Float): Boolean = floor(position(from)) != floor(position(to))

    private companion object {
        const val EDGE_TOLERANCE = 0.2f
    }
}
