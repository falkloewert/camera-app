package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

// Foto/Video switch per docs/DESIGN-SYSTEM.md §6.5: 96 x 40 dp pill (two 48 dp touch targets), 48 dp knob.
private val WORLD_SWITCH_WIDTH = 96.dp
private val WORLD_SWITCH_HEIGHT = 40.dp
private val WORLD_SWITCH_KNOB = 48.dp
private val WORLD_SWITCH_GLYPH = 20.dp

/**
 * Foto/Video switch below the shutter row: the knob sits on the active half. Tapping either half selects
 * its world. Placed in a [Presence] like the mode bar.
 */
@Composable
internal fun WorldSwitch(
    world: CaptureWorld,
    onSelect: (CaptureWorld) -> Unit,
    glyphAngle: State<Float>,
) {
    val scheme = MaterialTheme.colorScheme
    val knobX by animateDpAsState(
        targetValue = if (world == CaptureWorld.PHOTO) 0.dp else WORLD_SWITCH_WIDTH - WORLD_SWITCH_KNOB,
        label = "worldKnob",
    )
    Box(
        Modifier
            .size(WORLD_SWITCH_WIDTH, WORLD_SWITCH_KNOB)
            .selectableGroup(),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(WORLD_SWITCH_WIDTH, WORLD_SWITCH_HEIGHT)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest),
        )
        Box(
            Modifier
                .offset { IntOffset(knobX.roundToPx(), 0) }
                .size(WORLD_SWITCH_KNOB)
                .clip(CircleShape)
                .background(scheme.inverseSurface),
        )
        Row(Modifier.matchParentSize()) {
            for ((option, icon, label) in listOf(
                Triple(CaptureWorld.PHOTO, R.drawable.ic_mode_photo, R.string.world_photo),
                Triple(CaptureWorld.VIDEO, R.drawable.ic_mode_video, R.string.world_video),
            )) {
                val selected = option == world
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .testTag("world_${option.name}")
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { if (!selected) onSelect(option) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = stringResource(label),
                        tint = if (selected) scheme.inverseOnSurface else scheme.onSurface,
                        modifier = Modifier.size(WORLD_SWITCH_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }
    }
}
