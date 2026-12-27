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
// Allow sensor crop rounding (e.g. 14.985× for 15×). Request generation is checked separately.
internal fun readyForPhoto(
    requested: Float,
    reported: Float?,
    focused: Boolean,
    exposed: Boolean,
    ageMs: Long,
) = reported != null && abs(requested - reported) <= requested * .01f && focused && exposed && ageMs in 0..300

internal fun sensorPoint(x: Float, y: Float, orientation: Int): Pair<Float, Float> =
    if (orientation == 90) y to 1f - x else 1f - y to x

// Some cameras report AE_SEARCHING even with steady sensor settings. Require an uninterrupted
// quarter second of steady main-view exposure time AND sensitivity, reset on each new request.
internal class ExposureWindow {
    private var since = 0L
    private var last = 0L
    private var baseTime = 0L
    private var baseIso = 0
    private var count = 0

    fun settled(time: Long, ns: Long?, iso: Int?): Boolean {
        if (ns == null || iso == null || ns <= 0 || iso <= 0) {
            count = 0
            return false
        }
        if (count == 0 || time - last !in 0..180 || abs(ns - baseTime) > baseTime * .05 || abs(iso - baseIso) > baseIso * .05) {
            since = time
            baseTime = ns
            baseIso = iso
            count = 0
        }
        last = time
        count++
        return count >= 5 && time - since >= 250
    }
}
