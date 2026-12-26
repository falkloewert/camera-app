package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing

@Composable
internal fun Dock(
    state: CameraScreenState,
    glyphAngle: State<Float>,
    onOpenSettings: () -> Unit,
    sheet: ProSheetMotion,
    viewModel: CameraViewModel,
    onOpenPanel: (Control) -> Unit,
    onOpenSeries: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md).padding(top = CameraSpacing.Md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            Presence(state.fixed(state.canOpenSettings, exists = state.settings != null)) {
                DockButton(Control.SETTINGS, R.drawable.ic_gear, R.string.settings, glyphAngle, onOpenSettings)
            }
        }
        Presence(state.fixed(state.worldSwitchVisible)) {
            WorldSwitch(world = state.world, onSelect = viewModel::selectWorld, glyphAngle = glyphAngle)
        }
        Box(Modifier.weight(1f).heightIn(min = CameraSpacing.MinTouchTarget), contentAlignment = Alignment.CenterEnd) {
            val regler = DockFace(Control.PRO, R.drawable.ic_settings, null, stringResource(R.string.pro_open))
            val series = state.series?.let { seriesFace(it) }
            val night = state.nightPill?.let { nightFace(it) }
            val speed = state.speedPill?.let { speedFace(it) }
            // Binding photo, the camera cannot say yet whether auto night runs: the moon stays until it can, everything
            // else is the Regler already.
            var last by remember { mutableStateOf<DockFace?>(null) }
            if (series != null) {
                last = series
            } else if (!state.photoDockBinding) {
                last = night ?: speed ?: regler.takeIf { state.canOpenPro }
            } else if (last?.control != Control.NIGHT_PILL) {
                last = regler
            }
            // Taps count while the camera binds too: the sheet opens at once, its values follow.
            FadeAway(last) { face ->
                DockPill(
                    face,
                    glyphAngle,
                    Modifier.proSheetDrag(sheet, state.proSheetAllowed && face.control == Control.PRO),
                ) {
                    if (face.control == Control.PANO_PILL) onOpenSeries() else onOpenPanel(
                        when (face.control) {
                            Control.NIGHT_PILL -> Control.PRO_NIGHT
                            Control.SPEED_PILL -> Control.PRO_SPEED
                            else -> Control.PRO_BRIGHTNESS
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun seriesFace(kind: ScreenMode): DockFace {
    val label = ControlMap.entry(kind).label
    return DockFace(Control.PANO_PILL, kind.kindIcon(), label, stringResource(R.string.pano_pill, stringResource(R.string.mode_pano), label))
}

@Composable
private fun DockButton(control: Control, icon: Int, label: Int, glyphAngle: State<Float>, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(contentColor = scheme.primary),
        modifier = Modifier.size(CameraSpacing.MinTouchTarget)
            .background(scheme.surfaceContainerHighest, CircleShape)
            .testTag(control.name),
    ) {
        Icon(painterResource(icon), stringResource(label), Modifier.graphicsLayer { rotationZ = glyphAngle.value })
    }
}
