package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlin.math.abs
import kotlin.math.ceil

/** One zoom button: [active] marks the current zoom (the exact stop, or the live pinch value). */
data class ZoomChip(val ratio: Float, val active: Boolean)

/**
 * Zoom shortcut buttons. The stops are device-independent, only those inside the zoom range the
 * camera reports are offered (a 1x to 4x front camera gets `1, 2`, a 0.5x to 30x back camera
 * `0.5, 1, 2, 5, 10`). A camera that zooms out below 1x but not to 0.5x (front: 0.896x) gets its widest
 * zoom as an extra first stop, see [widestStop].
 */
object ZoomStops {
    private val STANDARD = listOf(0.5f, 1f, 2f, 5f, 10f)

    /** A zoom within this distance of a stop counts as being on it. */
    private const val MATCH_TOLERANCE = 0.05f

    /** Float slack so a range edge of 0.4999 still offers 0.5. */
    private const val RANGE_TOLERANCE = 0.01f

    /** The widest extra stop must be at least this far below 1x to be told apart from the 1x stop. */
    private const val WIDEST_STOP_MAX = 0.9f

    fun stops(range: ZoomRange): List<Float> {
        val standard = STANDARD.filter { it >= range.min - RANGE_TOLERANCE && it <= range.max + RANGE_TOLERANCE }
        val widest = widestStop(range)
        return if (widest != null && standard.none { it < 1f }) listOf(widest) + standard else standard
    }

    /**
     * The range minimum rounded up to 0.1 (never below the range, 0.896 gives 0.9), or null when the
     * camera does not zoom out by at least 0.1 below 1x.
     */
    private fun widestStop(range: ZoomRange): Float? {
        val rounded = ceil(range.min * 10 - RANGE_TOLERANCE) / 10
        return rounded.takeIf { it <= WIDEST_STOP_MAX + RANGE_TOLERANCE }
    }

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
