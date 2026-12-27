package de.falkloewert.cameraapp.v2

import kotlin.math.abs

internal const val OVERVIEW_RATIO = 12f

internal data class TrialZoom(val ratio: Float = 30f, val overview: Boolean = true, val stopped: Boolean = false) {
    fun at(value: Float): TrialZoom {
        val next = value.coerceIn(5f, 30f)
        return copy(ratio = next, overview = !stopped && next >= if (overview) 14f else 15f)
    }

    fun stopOverview() = copy(overview = false, stopped = true)

    val frameFraction get() = (OVERVIEW_RATIO / ratio).coerceAtMost(1f)
}

// A result for the wide preview, or from before a zoom/focus change, cannot arm the shutter.
internal fun readyForPhoto(
    requested: Float,
    reported: Float?,
    focused: Boolean,
    exposed: Boolean,
    ageMs: Long,
) = reported != null && abs(requested - reported) < 0.02f && focused && exposed && ageMs in 0..300

internal fun sensorPoint(x: Float, y: Float, orientation: Int): Pair<Float, Float> =
    if (orientation == 90) y to 1f - x else 1f - y to x
