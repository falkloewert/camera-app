package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import de.falkloewert.cameraapp.core.ui.R
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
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
    val selected = chips.indexOfFirst { it.active }
    // Under the wheel the circle follows at once, so on release it stands at the actual value without replaying the
    // drag.
    val position = pillSelection(selected, chips.size, follow = adjusting)
    Row(
        modifier = Modifier
            .width(CameraUiMetrics.zoomPillWidth(chips.size))
            .height(CameraUiMetrics.ZoomPillHeight)
            .selectableGroup()
            .then(
                if (selected < 0) {
                    Modifier
                } else {
                    Modifier.pillSelectionCircle(
                        position = position,
                        count = chips.size,
                        radius = CameraUiMetrics.ZoomActiveCircleDiameter / 2,
                        color = CameraChromeColors.cameraAccent,
                    )
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip -> ZoomCell(chip, glyphAngle, onClick = { onZoom(chip.ratio) }) }
    }
}

@Composable
private fun ZoomCell(chip: ZoomChip, glyphAngle: State<Float>?, onClick: () -> Unit) {
    val colors = CameraChromeColors
    // The circle's arrival: the number grows and its × fades in with it instead of jumping.
    val growth = animateFloatAsState(if (chip.active) 1f else 0f, tween(CELL_MS), label = "zoomGrowth")
    val description = stringResource(R.string.zoom_to, ZoomFormatter.format(chip.shown, isActive = true))
    Box(
        modifier = Modifier
            .size(CameraUiMetrics.ZoomCellSize)
            .selectable(selected = chip.active, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(chip.active, animationSpec = tween(CELL_MS), label = "zoomLabel") { active ->
            Box(Modifier.size(CameraUiMetrics.ZoomCellSize), contentAlignment = Alignment.Center) {
                Text(
                    text = ZoomFormatter.format(chip.shown, isActive = active),
                    modifier = Modifier.graphicsLayer {
                        rotationZ = glyphAngle?.value ?: 0f
                        // Keep even wide values inside the disc at larger system font scales.
                        val full = if (size.width > 0f) {
                            (CameraUiMetrics.ZoomActiveCircleDiameter.toPx() / size.width).coerceIn(1f, 1.12f)
                        } else {
                            1f
                        }
                        val scale = 1f + (full - 1f) * growth.value
                        scaleX = scale
                        scaleY = scale
                    },
                    style = CameraTextStyles.zoomStop,
                    // Inactive stops white like Google Camera: grey dropped to about 3:1 over a bright viewfinder.
                    color = colors.primaryGlyph,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** A stop's number changing to the active look and back, a little ahead of the gliding circle. */
private const val CELL_MS = 120
