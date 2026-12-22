package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln

/**
 * The fixed stops of the zoom pill (#269): `0.5, 1, 2, 5`, only those inside the zoom range the camera offers right
 * now. A camera that zooms out below 1x but not to 0.5x (front: 0.896x) gets its widest zoom as first stop, see
 * [widestStop]. Their number never changes while zooming, so the pill keeps its width.
 */
object ZoomStops {
    private val STANDARD = listOf(0.5f, 1f, 2f, 5f)

    private val PINCH_SNAP = 0.9f..1.1f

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
     * Buttons for the current zoom: the stop nearest to it in ratio is active and reads the exact value (`2,8×`), a tap
     * goes to the stop itself. Fewer than two stops means there is nothing to choose, so the list is empty.
     */
    fun chips(range: ZoomRange, current: Float): List<ZoomChip> {
        val stops = stops(range)
        if (stops.size < 2) return emptyList()
        val nearest = stops.minBy { abs(ln(current / it)) }
        return stops.map { if (it == nearest) ZoomChip(it, active = true, shown = current) else ZoomChip(it, active = false) }
    }

    /**
     * Where a pinch that went from [start] to [end] comes to rest, as in the old app: on 1x when it ends close to it
     * and moved towards or across it, so the main camera is easy to hit. Null: it stays. Only where [range] goes below 1x.
     */
    fun pinchSnap(start: Float, end: Float, range: ZoomRange): Float? {
        if (range.min >= 1f || start == 1f || end == 1f || end !in PINCH_SNAP) return null
        val movedAway = (start < 1f) == (end < 1f) && abs(end - 1f) >= abs(start - 1f)
        return if (movedAway) null else 1f
    }
}
