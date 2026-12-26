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

    /** The mark on [stroke], null for the plain strokes in between. */
    fun markAt(stroke: Int): Float?

    /** The strokes inside [range]. */
    fun strokesIn(range: ClosedFloatingPointRange<Float>): IntRange

    /** Whether to tick on the way from one value to the other. */
    fun crossesStroke(from: Float, to: Float): Boolean
}

/**
 * [count] fixed steps, every stroke a mark and nothing in between (#217): the value is the step's index. Like a magnet
 * a step holds the scale until the finger is well on its way to the next, then it springs over.
 */
class StepScale(private val count: Int) : Wheel {
    init {
        require(count >= 2)
    }

    override val spacing = 44.dp
    override val glides = true
    override fun position(value: Float) = value

    override fun value(position: Float): Float {
        val step = position.roundToInt()
        return step + HALF * ((position - step) / HALF).pow(MAGNET)
    }

    override fun markAt(stroke: Int): Float? = stroke.takeIf { it in 0 until count }?.toFloat()
    override fun strokesIn(range: ClosedFloatingPointRange<Float>) = 0 until count
    override fun crossesStroke(from: Float, to: Float) = from.roundToInt() != to.roundToInt()

    private companion object {
        const val HALF = 0.5f

        /** Odd, so it pulls to both sides alike; higher holds stronger. */
        const val MAGNET = 3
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
