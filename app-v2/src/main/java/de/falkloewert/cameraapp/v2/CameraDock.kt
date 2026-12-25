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
            // Binding may take longer than the fade. Keep the last symbol until its replacement is ready.
            var lastPro by remember(state.screenMode) { mutableStateOf(false) }
            var lastMoon by remember(state.screenMode) { mutableStateOf<NightPillState?>(null) }
            var lastSpeed by remember(state.screenMode) { mutableStateOf<SpeedPillState?>(null) }
            if (!state.photoDockBinding) {
                lastPro = state.canOpenPro && state.nightPill == null && state.speedPill == null
                lastMoon = state.nightPill
                lastSpeed = state.speedPill
            }
            // Taps count while the camera binds too: the sheet opens at once, its values follow.
            Box {
                FadeAway(true.takeIf { lastPro }) {
                    Box(Modifier.proSheetDrag(sheet, state.proSheetAllowed)) {
                        DockButton(Control.PRO, R.drawable.ic_settings, R.string.pro_open, glyphAngle) {
                            onOpenPanel(Control.PRO_BRIGHTNESS)
                        }
                    }
                }
                FadeAway(lastMoon) { pill ->
                    Tagged(Control.NIGHT_PILL) {
                        NightPill(pill, onTap = { onOpenPanel(Control.PRO_NIGHT) })
                    }
                }
                FadeAway(lastSpeed) { pill ->
                    Tagged(Control.SPEED_PILL) {
                        SpeedPill(pill, onTap = { onOpenPanel(Control.PRO_SPEED) })
                    }
                }
            }
        }
    }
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
