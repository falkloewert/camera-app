package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.TimeLapse
import de.falkloewert.cameraapp.core.camera.TimeLapseLength
import de.falkloewert.cameraapp.core.camera.TimeLapseLengthMode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Logarithmic behavior shared by the speed and length fine wheels (#217/#219); pure math, JVM-tested. */
internal object SpeedScales {
    const val DP_PER_DOUBLING = 80f

    private val LN2 = ln(2.0)

    fun log2(value: Double): Double = ln(value) / LN2

    /** Drag left increases the value: a positive `dragDp` (finger moved right) lowers it. */
    fun valueAfterDrag(logValue: Double, dragDp: Float, dpPerDoubling: Float = DP_PER_DOUBLING): Double =
        2.0.pow(logValue - dragDp / dpPerDoubling)

    /** Pinch out (zoom > 1) multiplies the value by the pinch scale. */
    fun valueAfterPinch(logValue: Double, zoom: Float): Double =
        if (!zoom.isFinite() || zoom <= 0f) 2.0.pow(logValue) else 2.0.pow(logValue + log2(zoom.toDouble()))

    /** Offset of a mark on the wheel in dp: positive to the right of the fixed centre pointer. */
    fun markOffsetDp(logMark: Double, logCurrent: Double, dpPerDoubling: Float = DP_PER_DOUBLING): Float =
        ((logMark - logCurrent) * dpPerDoubling).toFloat()
}

/** Time-lapse speed wheel: integers 1x..1800x on a log scale, 80 dp per doubling, marks as in #217. */
internal object TimeLapseScale {
    const val MIN = TimeLapse.MIN_FACTOR
    const val MAX = TimeLapse.MAX_FACTOR

    val MARKS = listOf(1, 2, 5, 10, 30, 60, 120, 300, 600, 1200, 1800)

    fun position(factor: Int): Double = SpeedScales.log2(factor.coerceIn(MIN, MAX).toDouble())

    fun factorAtPosition(position: Double): Int =
        (2.0.pow(position).roundToInt()).coerceIn(MIN, MAX)

    fun afterDrag(startFactor: Int, dragDp: Float, dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING): Int =
        factorAtPosition(position(startFactor) - dragDp / dpPerDoubling)

    fun afterPinch(startFactor: Int, zoom: Float): Int =
        if (!zoom.isFinite() || zoom <= 0f) startFactor
        else factorAtPosition(position(startFactor) + SpeedScales.log2(zoom.toDouble()))

    /** One gesture combines horizontal drag (cumulative dp from the down point) and pinch zoom ratio. */
    fun afterGesture(
        startFactor: Int,
        dragDp: Float,
        zoom: Float,
        dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING,
    ): Int {
        val pinch = if (zoom.isFinite() && zoom > 0f) SpeedScales.log2(zoom.toDouble()) else 0.0
        return factorAtPosition(position(startFactor) - dragDp / dpPerDoubling + pinch)
    }

    fun markOffsetDp(mark: Int, current: Int, dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING): Float =
        SpeedScales.markOffsetDp(position(mark), position(current), dpPerDoubling)
}

/** Slow-motion wheel: only the discrete rates the high-speed session offers, picked by nearest log distance. */
internal object SlowMotionScale {
    fun snap(candidate: Int, allowedFactors: List<Int>): Int? =
        allowedFactors.filter { it > 0 }.minByOrNull { abs(ln(it.toDouble()) - ln(candidate.coerceAtLeast(1).toDouble())) }
}

/** Length wheel: Film 1 s..2 min, Recording 1 min..24 h, continuous on a log scale rounded to whole seconds. */
internal object LengthScale {
    fun rangeMs(mode: TimeLapseLengthMode): LongRange = when (mode) {
        TimeLapseLengthMode.FILM -> TimeLapseLength.MIN_FILM_MS..TimeLapseLength.MAX_FILM_MS
        TimeLapseLengthMode.RECORDING -> TimeLapseLength.MIN_RECORDING_MS..TimeLapseLength.MAX_RECORDING_MS
        TimeLapseLengthMode.UNLIMITED -> 0L..0L
    }

    fun marksMs(mode: TimeLapseLengthMode): List<Long> = when (mode) {
        TimeLapseLengthMode.FILM -> TimeLapseLength.FILM_MARKS_MS
        TimeLapseLengthMode.RECORDING -> TimeLapseLength.RECORDING_MARKS_MS
        TimeLapseLengthMode.UNLIMITED -> emptyList()
    }

    fun position(durationMs: Long, mode: TimeLapseLengthMode): Double =
        SpeedScales.log2(clamp(durationMs, mode).coerceAtLeast(1L).toDouble())

    fun durationAtPosition(position: Double, mode: TimeLapseLengthMode): Long {
        val range = rangeMs(mode)
        if (range.first == range.last) return range.first
        return clamp(2.0.pow(position).roundToLong(), mode)
    }

    fun afterDrag(startMs: Long, dragDp: Float, mode: TimeLapseLengthMode, dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING): Long =
        afterLog(position(startMs, mode) - dragDp / dpPerDoubling, mode)

    fun afterPinch(startMs: Long, zoom: Float, mode: TimeLapseLengthMode): Long =
        if (!zoom.isFinite() || zoom <= 0f) clamp(startMs, mode)
        else afterLog(position(startMs, mode) + SpeedScales.log2(zoom.toDouble()), mode)

    fun afterGesture(
        startMs: Long,
        dragDp: Float,
        zoom: Float,
        mode: TimeLapseLengthMode,
        dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING,
    ): Long {
        val pinch = if (zoom.isFinite() && zoom > 0f) SpeedScales.log2(zoom.toDouble()) else 0.0
        return afterLog(position(startMs, mode) - dragDp / dpPerDoubling + pinch, mode)
    }

    private fun afterLog(position: Double, mode: TimeLapseLengthMode): Long {
        val range = rangeMs(mode)
        if (range.first == range.last) return range.first
        return durationAtPosition(position, mode)
    }

    fun markOffsetDp(markMs: Long, currentMs: Long, mode: TimeLapseLengthMode, dpPerDoubling: Float = SpeedScales.DP_PER_DOUBLING): Float =
        SpeedScales.markOffsetDp(position(markMs, mode), position(currentMs, mode), dpPerDoubling)

    /** Clamp to the mode's range and round to whole seconds. */
    fun clamp(durationMs: Long, mode: TimeLapseLengthMode): Long {
        val range = rangeMs(mode)
        if (range.first == range.last) return range.first
        val rounded = ((durationMs.coerceAtLeast(0) + 500) / 1000) * 1000
        return rounded.coerceIn(range.first, range.last)
    }
}
