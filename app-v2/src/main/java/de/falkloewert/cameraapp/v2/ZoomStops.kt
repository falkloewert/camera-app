package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlin.math.abs

/** One zoom button: [active] marks the current zoom (the exact stop, or the live pinch value). */
data class ZoomChip(val ratio: Float, val active: Boolean)

/**
 * Zoom shortcut buttons. The stops are device-independent, only those inside the zoom range the
 * camera reports are offered (a 1x to 4x front camera gets `1, 2`, a 0.5x to 30x back camera
 * `0.5, 1, 2, 5, 10`).
 */
object ZoomStops {
    private val STANDARD = listOf(0.5f, 1f, 2f, 5f, 10f)

    /** A zoom within this distance of a stop counts as being on it. */
    private const val MATCH_TOLERANCE = 0.05f

    /** Float slack so a range edge of 0.4999 still offers 0.5. */
    private const val RANGE_TOLERANCE = 0.01f

    fun stops(range: ZoomRange): List<Float> =
        STANDARD.filter { it >= range.min - RANGE_TOLERANCE && it <= range.max + RANGE_TOLERANCE }

    /**
     * Buttons for the current [current] zoom. Between two stops (pinch) the live value is inserted as the
     * active button. Fewer than two stops means there is nothing to choose, so the list is empty.
     */
    fun chips(range: ZoomRange, current: Float): List<ZoomChip> {
        val stops = stops(range)
        if (stops.size < 2) return emptyList()
        val matched = stops.firstOrNull { abs(it - current) <= MATCH_TOLERANCE }
        return if (matched != null) {
            stops.map { ZoomChip(it, active = it == matched) }
        } else {
            (stops + current).sorted().map { ZoomChip(it, active = it == current) }
        }
    }
}
