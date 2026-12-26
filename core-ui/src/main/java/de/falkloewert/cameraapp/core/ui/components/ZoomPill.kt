package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.ui.R
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

/**
 * One zoom button: a tap goes to the stop [ratio]. [active] marks the stop nearest to the current zoom, which then
 * reads the exact zoom [shown] (`2,8×`).
 */
data class ZoomChip(val ratio: Float, val active: Boolean, val shown: Float = ratio)

/** Other stops (another lens or mode) are another content of the pill, another zoom is not. */
fun zoomStopsKey(chips: List<ZoomChip>): Any = chips.map { it.ratio }

/** The zoom wheel's marks, the whole scale 0.5x to 30x in about 246 dp (§6.3, #269). */
val ZoomScale = WheelScale(marks = listOf(0.5f, 1f, 2f, 5f, 10f, 30f), strokes = listOf(5, 5, 6, 5, 8))

/**
 * Zoom stops as one translucent pill (`docs/DESIGN-SYSTEM.md` §6.3): a 48 dp cell per stop, the active one a white
 * 44 dp circle. Which stops there are and which is active is up to the caller; only the look lives here.
 */
@Composable
fun ZoomPill(chips: List<ZoomChip>, onZoom: (Float) -> Unit, modifier: Modifier = Modifier) {
    if (chips.isEmpty()) return
    MorphPill(chips, CameraChromeColors.overlayContainer, modifier, keyOf = ::zoomStopsKey, place = PillPlace.ABOVE_SHUTTER) {
        ZoomCells(it, onZoom, glyphAngle = null)
    }
}

/**
 * The [ZoomPill] that turns into the zoom wheel when dragged sideways or while the viewfinder is pinched ([pinching]).
 * [range] is what the camera can do right now; the scale ends there. Brings no surface: it lives in a [MorphPill] keyed
 * by [zoomStopsKey].
 */
@Composable
fun ZoomControl(
    chips: List<ZoomChip>,
    range: ClosedFloatingPointRange<Float>,
    onZoom: (Float) -> Unit,
    pinching: Boolean,
    haptics: Boolean,
    modifier: Modifier = Modifier,
    glyphAngle: State<Float>? = null,
) {
    val zoom = chips.firstOrNull { it.active }?.shown ?: return
    WheelPill(
        scale = ZoomScale,
        value = zoom,
        range = range,
        onValue = onZoom,
        pinching = pinching,
        haptics = haptics,
        pillWidth = CameraUiMetrics.zoomPillWidth(chips.size),
        label = { value, current -> ZoomFormatter.format(value, isActive = current) },
        modifier = modifier,
        glyphAngle = glyphAngle,
    ) { adjusting, hidden ->
        // Fading out under the opening wheel the stops stand still, only the badge counts (Falk 2026-12-26).
        var still by remember { mutableStateOf(chips) }
        if (!adjusting || hidden) still = chips
        ZoomCells(still, onZoom, glyphAngle, adjusting = adjusting)
    }
}

@Composable
private fun ZoomCells(
    chips: List<ZoomChip>,
    onZoom: (Float) -> Unit,
    glyphAngle: State<Float>?,
    adjusting: Boolean = false,
) {
    val cells = chips.map {
        WheelCell(
            label = ZoomFormatter.format(it.shown, isActive = false),
            activeLabel = ZoomFormatter.format(it.shown, isActive = true),
            description = stringResource(R.string.zoom_to, ZoomFormatter.format(it.shown, isActive = true)),
        )
    }
    WheelCells(cells, chips.indexOfFirst { it.active }, { onZoom(chips[it].ratio) }, glyphAngle, adjusting)
}
