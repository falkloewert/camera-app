package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

/**
 * Pure UI descriptor for one selectable entry in [ModeBar].
 */
@Immutable
data class CameraModeItem(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val contentDescription: String = label,
)

/**
 * Constants and canonical mode presets for [ModeBar] (`docs/DESIGN-SYSTEM.md` §6.5).
 */
object ModeBarDefaults {
    /** Material 3 minimum touch target; the M3 segmented button itself is 40 dp. */
    val Height = CameraUiMetrics.ModeBarHeight

    /** Opacity of the unselected segments over a live viewfinder. */
    const val INACTIVE_CONTAINER_ALPHA: Float = 0.72f

    const val MODE_PHOTO = "photo"
    const val MODE_NIGHT = "night"
    const val MODE_PANORAMA = "panorama"
    const val MODE_PORTRAIT = "portrait"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PANORAMA, label = "Panorama"),
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_PORTRAIT, label = "Porträt"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

/**
 * Camera mode selector as a Material 3 single-choice segmented button row
 * (`docs/DESIGN-SYSTEM.md` §6.5, m3.material.io/components/segmented-buttons):
 * - Selected segment on `secondaryContainer`, unselected on a translucent `surfaceContainer` so labels
 *   stay readable over any viewfinder content; every segment is at least 48 dp high.
 * - Meant for two to four modes; more would need chips or a menu. The selected segment keeps the M3
 *   check icon: the container color alone measured only 1.1 to 1.6:1 against the other segments.
 * - Setting [visible] to `false` hides the bar while preserving its vertical space (no layout jump
 *   during active recording).
 */
@Composable
fun ModeBar(
    modes: List<CameraModeItem>,
    selectedModeId: String,
    onModeSelected: (CameraModeItem) -> Unit,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = SegmentedButtonDefaults.colors(
        activeContainerColor = scheme.secondaryContainer,
        activeContentColor = scheme.onSecondaryContainer,
        activeBorderColor = scheme.secondaryContainer,
        inactiveContainerColor = scheme.surfaceContainer.copy(alpha = ModeBarDefaults.INACTIVE_CONTAINER_ALPHA),
        inactiveContentColor = scheme.onSurface,
        inactiveBorderColor = scheme.outline,
        disabledActiveContainerColor = scheme.secondaryContainer.copy(alpha = DISABLED_CONTAINER_ALPHA),
        disabledActiveContentColor = scheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA),
        disabledActiveBorderColor = scheme.secondaryContainer.copy(alpha = DISABLED_CONTAINER_ALPHA),
        disabledInactiveContainerColor = scheme.surfaceContainer.copy(alpha = DISABLED_CONTAINER_ALPHA),
        disabledInactiveContentColor = scheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA),
        disabledInactiveBorderColor = scheme.outline.copy(alpha = DISABLED_CONTAINER_ALPHA),
    )

    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            // Invisible but space-keeping: not placed, so it neither draws nor takes touches (the dual bubble
            // below it stays draggable while recording); hidden from TalkBack as well.
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { if (visible) placeable.place(0, 0) }
            }
            .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
    ) {
        modes.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = mode.id == selectedModeId,
                onClick = { onModeSelected(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                modifier = Modifier
                    .heightIn(min = ModeBarDefaults.Height)
                    .testTag("mode_${mode.id}")
                    .semantics { contentDescription = mode.contentDescription },
                enabled = visible && enabled && mode.enabled,
                colors = colors,
                label = {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

/** M3 disabled state: content at 38 %, containers at 12 %. */
private const val DISABLED_CONTENT_ALPHA = 0.38f
private const val DISABLED_CONTAINER_ALPHA = 0.12f

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun ModeBarDarkPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultVideoModes,
            selectedModeId = ModeBarDefaults.MODE_VIDEO,
            onModeSelected = {},
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF)
@Composable
private fun ModeBarBrightViewfinderPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultPhotoModes,
            selectedModeId = ModeBarDefaults.MODE_PHOTO,
            onModeSelected = {},
        )
    }
}
