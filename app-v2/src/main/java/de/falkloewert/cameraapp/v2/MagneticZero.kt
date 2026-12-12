package de.falkloewert.cameraapp.v2

import kotlin.math.abs
import kotlin.math.sign

/** Share of the way from neutral to the end of a focus slider (per side) where the thumb sticks to 0 (#112). */
internal const val MAGNETIC_ZONE_FRACTION = 0.12f

/**
 * The value a focus slider shows for the finger at [raw] (same unit as [range]): within the zone around 0 it is 0, so a
 * release near neutral lands on neutral. Outside, the value grows from 0 again, so the thumb does not jump when it
 * leaves the zone and the ends of the range stay reachable. The zone is [fraction] of each side's length.
 */
internal fun magneticZero(raw: Float, range: ClosedFloatingPointRange<Float>, fraction: Float = MAGNETIC_ZONE_FRACTION): Float {
    val side = sideOf(raw, range)
    if (side <= 0f) return raw
    val zone = side * fraction
    val distance = abs(raw)
    return if (distance <= zone) 0f else sign(raw) * (distance - zone) * side / (side - zone)
}

/** The finger position that [magneticZero] turns into [value]: where a drag continues from a thumb that already stands there. */
internal fun magneticZeroInverse(value: Float, range: ClosedFloatingPointRange<Float>, fraction: Float = MAGNETIC_ZONE_FRACTION): Float {
    val side = sideOf(value, range)
    if (side <= 0f || value == 0f) return value
    val zone = side * fraction
    return sign(value) * (abs(value) * (side - zone) / side + zone)
}

private fun sideOf(value: Float, range: ClosedFloatingPointRange<Float>) = if (value >= 0f) range.endInclusive else -range.start
