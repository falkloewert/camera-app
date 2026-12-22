package de.falkloewert.cameraapp.core.ui.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** One zoom button: [active] marks the current zoom (the exact stop, or the live pinch value). */
data class ZoomChip(val ratio: Float, val active: Boolean)

/**
 * Zoom stops as one translucent pill (`docs/DESIGN-SYSTEM.md` §6.3): a 48 dp cell per stop, the active one a white
 * 44 dp circle. Which stops there are and which is active is up to the caller; only the look lives here.
 */
@Composable
fun ZoomPill(chips: List<ZoomChip>, onZoom: (Float) -> Unit, modifier: Modifier = Modifier) {
    if (chips.isEmpty()) return
    Row(
        modifier = modifier
            .width(CameraUiMetrics.zoomPillWidth(chips.size))
            .height(CameraUiMetrics.ZoomPillHeight)
            .clip(CircleShape)
            .background(CameraChromeColors.overlayContainer)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip -> ZoomCell(chip, onClick = { onZoom(chip.ratio) }) }
    }
}

@Composable
private fun ZoomCell(chip: ZoomChip, onClick: () -> Unit) {
    val colors = CameraChromeColors
    val label = ZoomFormatter.format(chip.ratio, isActive = chip.active)
    val description = stringResource(R.string.zoom_to, ZoomFormatter.format(chip.ratio, isActive = true))
    Box(
        modifier = Modifier
            .size(CameraUiMetrics.ZoomCellSize)
            .selectable(selected = chip.active, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (chip.active) {
            Box(Modifier.size(CameraUiMetrics.ZoomActiveCircleDiameter).background(colors.cameraAccent, CircleShape))
        }
        Text(
            text = label,
            style = CameraTextStyles.zoomStop,
            // Inactive stops white like Google Camera: grey dropped to about 3:1 over a bright viewfinder.
            color = if (chip.active) colors.cameraOnAccent else colors.primaryGlyph,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
        )
    }
}
