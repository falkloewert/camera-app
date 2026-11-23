package de.falkloewert.cameraapp.core.ui.rotation

import kotlin.math.abs

/**
 * Pure Kotlin orientation & shortest-path rotation policy for the portrait-locked Pixel glyph
 * rotation model (`docs/DESIGN-SYSTEM.md` §5).
 *
 * Cardinal display angles are snapped to `{0°, 90°, 180°, 270°}` with configurable hysteresis
 * around the 45° midpoints (`DEFAULT_HYSTERESIS_DEGREES = 15°` → 60° switching threshold from
 * the current cardinal angle, matching `docs/DESIGN-SYSTEM.md` §5).
 */
object RotationPolicy {
    /** Half-band around 45° boundaries: 45° + 15° = 60° hysteresis threshold from current cardinal. */
    const val DEFAULT_HYSTERESIS_DEGREES: Float = 15f
    const val GLYPH_ROTATION_DURATION_MS: Int = 300
    const val ORIENTATION_UNKNOWN: Int = -1

    val CARDINAL_ANGLES: List<Float> = listOf(0f, 90f, 180f, 270f)

    /**
     * Normalizes any angle in degrees into `[0f, 360f)`. Non-finite inputs return `0f`.
     */
    fun normalizeDegrees(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        val remainder = degrees % 360f
        val normalized = if (remainder < 0f) remainder + 360f else remainder
        return if (normalized == -0f || normalized >= 360f) 0f else normalized
    }

    /**
     * Computes the shortest signed angular delta in `(-180f, 180f]` needed to rotate from
     * [fromDegrees] to [toDegrees].
     *
     * Examples:
     * - `270f -> 0f` returns `+90f`
     * - `0f -> 270f` returns `-90f`
     */
    fun shortestAngleDelta(fromDegrees: Float, toDegrees: Float): Float {
        val from = normalizeDegrees(fromDegrees)
        val to = normalizeDegrees(toDegrees)
        var delta = (to - from) % 360f
        if (delta > 180f) delta -= 360f
        if (delta <= -180f) delta += 360f
        return if (delta == -0f) 0f else delta
    }

    /**
     * Advances a continuous (unwrapped) animated angle toward [targetDegrees] along the shortest
     * angular path so UI icons never perform a 270° reverse spin across the 0°/360° seam.
     */
    fun nextContinuousRotation(
        currentContinuousDegrees: Float,
        targetDegrees: Float,
    ): Float {
        if (!currentContinuousDegrees.isFinite()) return normalizeDegrees(targetDegrees)
        return currentContinuousDegrees + shortestAngleDelta(currentContinuousDegrees, targetDegrees)
    }

    /**
     * Snaps a raw [sensorDegrees] angle to one of `{0f, 90f, 180f, 270f}`.
     *
     * When [currentSnappedDegrees] is provided, the current cardinal angle is retained until
     * [sensorDegrees] moves at least `45f + hysteresisDegrees` away from it.
     */
    fun snapToCardinal(
        sensorDegrees: Float,
        currentSnappedDegrees: Float? = null,
        hysteresisDegrees: Float = DEFAULT_HYSTERESIS_DEGREES,
    ): Float {
        if (!sensorDegrees.isFinite()) {
            return currentSnappedDegrees?.let { snapNearestCardinal(it) } ?: 0f
        }
        val normalized = normalizeDegrees(sensorDegrees)
        val clampedHysteresis = if (hysteresisDegrees.isFinite()) {
            hysteresisDegrees.coerceIn(0f, 44f)
        } else {
            DEFAULT_HYSTERESIS_DEGREES
        }

        if (currentSnappedDegrees != null && currentSnappedDegrees.isFinite()) {
            val currentCardinal = snapNearestCardinal(currentSnappedDegrees)
            val distanceFromCurrent = abs(shortestAngleDelta(currentCardinal, normalized))
            if (distanceFromCurrent < 45f + clampedHysteresis) {
                return currentCardinal
            }
        }
        return snapNearestCardinal(normalized)
    }

    /**
     * Convenience overload for Android's `OrientationEventListener` integer callbacks, where
     * negative values (`ORIENTATION_UNKNOWN = -1`) mean the device is flat and must keep its
     * current snapped angle.
     */
    fun snapSensorOrientation(
        orientationDegrees: Int,
        currentSnappedDegrees: Float,
        hysteresisDegrees: Float = DEFAULT_HYSTERESIS_DEGREES,
    ): Float {
        val currentCardinal = snapNearestCardinal(currentSnappedDegrees)
        if (orientationDegrees < 0) return currentCardinal
        return snapToCardinal(
            sensorDegrees = orientationDegrees.toFloat(),
            currentSnappedDegrees = currentCardinal,
            hysteresisDegrees = hysteresisDegrees,
        )
    }

    /**
     * Converts a snapped clockwise device orientation (`0°`, `90°`, `180°`, `270°`) into the
     * counter-rotating UI glyph angle (`0°`, `270°`, `180°`, `90°`) so glyphs stay upright.
     */
    fun glyphRotationForDeviceOrientation(snappedDeviceDegrees: Float): Float =
        normalizeDegrees(-snapNearestCardinal(snappedDeviceDegrees))

    private fun snapNearestCardinal(degrees: Float): Float {
        val normalized = normalizeDegrees(degrees)
        return when {
            normalized < 45f || normalized >= 315f -> 0f
            normalized < 135f -> 90f
            normalized < 225f -> 180f
            else -> 270f
        }
    }
}
