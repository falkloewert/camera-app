package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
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

/** The zoom wheel's marks, the whole scale 0.5x to 30x in about 246 dp (§6.3, #269). */
val ZoomScale = WheelScale(marks = listOf(0.5f, 1f, 2f, 5f, 10f, 30f), strokes = listOf(5, 5, 6, 5, 8))

/**
 * Zoom stops as one translucent pill (`docs/DESIGN-SYSTEM.md` §6.3): a 48 dp cell per stop, the active one a white
 * 44 dp circle. Which stops there are and which is active is up to the caller; only the look lives here.
 */
@Composable
fun ZoomPill(chips: List<ZoomChip>, onZoom: (Float) -> Unit, modifier: Modifier = Modifier) {
    if (chips.isEmpty()) return
    ZoomCells(
        chips, onZoom, glyphAngle = null,
        modifier = modifier.clip(CircleShape).background(CameraChromeColors.overlayContainer),
    )
}

/**
 * The [ZoomPill] that turns into the zoom wheel when dragged sideways or while the viewfinder is pinched ([pinching]).
 * [range] is what the camera can do right now; the scale ends there.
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
    ) { adjusting -> ZoomCells(chips, onZoom, glyphAngle, adjusting = adjusting) }
}

@Composable
private fun ZoomCells(
    chips: List<ZoomChip>,
    onZoom: (Float) -> Unit,
    glyphAngle: State<Float>?,
    modifier: Modifier = Modifier,
    adjusting: Boolean = false,
) {
    val selected = chips.indexOfFirst { it.active }
    // A different lens can replace the stops. On wheel release start at the actual value, without
    // replaying the last drag. A second tap in flight redirects the same spring.
    val position = key(chips.map { it.ratio }, adjusting) {
        animateFloatAsState(
            selected.toFloat(),
            spring(dampingRatio = 0.81f, stiffness = 780f),
            label = "zoomSelection",
        )
    }
    Row(
        modifier = modifier
            .width(CameraUiMetrics.zoomPillWidth(chips.size))
            .height(CameraUiMetrics.ZoomPillHeight)
            .selectableGroup()
            // Isolate the white labels from the translucent background. Difference with white
            // inverts only the covered part of each glyph, even halfway between stops.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (selected < 0) return@drawWithContent
                val radius = CameraUiMetrics.ZoomActiveCircleDiameter.toPx() / 2
                val x = zoomCircleCenter(position.value, chips.size, size.width, radius, layoutDirection == LayoutDirection.Rtl)
                drawCircle(CameraChromeColors.cameraAccent, radius, Offset(x, center.y), blendMode = BlendMode.Difference)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip -> ZoomCell(chip, glyphAngle, onClick = { onZoom(chip.ratio) }) }
    }
}

@Composable
private fun ZoomCell(chip: ZoomChip, glyphAngle: State<Float>?, onClick: () -> Unit) {
    val colors = CameraChromeColors
    val label = ZoomFormatter.format(chip.shown, isActive = chip.active)
    val description = stringResource(R.string.zoom_to, ZoomFormatter.format(chip.shown, isActive = true))
    Box(
        modifier = Modifier
            .size(CameraUiMetrics.ZoomCellSize)
            .selectable(selected = chip.active, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            modifier = Modifier.graphicsLayer {
                rotationZ = glyphAngle?.value ?: 0f
                // Keep even wide values inside the disc at larger system font scales.
                val scale = if (chip.active && size.width > 0f) {
                    (CameraUiMetrics.ZoomActiveCircleDiameter.toPx() / size.width).coerceIn(1f, 1.12f)
                } else {
                    1f
                }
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

/** Keep the spring's slight overshoot inside the pill, including after a fast reversal. */
internal fun zoomCircleCenter(position: Float, count: Int, width: Float, radius: Float, rtl: Boolean): Float {
    val x = (position + 0.5f) * width / count
    val inset = minOf(radius, width / 2)
    return (if (rtl) width - x else x).coerceIn(inset, width - inset)
}
