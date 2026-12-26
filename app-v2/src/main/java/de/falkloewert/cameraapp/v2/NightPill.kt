package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import de.falkloewert.cameraapp.core.ui.components.MorphPill
import de.falkloewert.cameraapp.core.ui.components.PillPlace
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles

private val DOCK_PILL_GLYPH = 24.dp

/** What the pill at the right of the dock shows; [control] names it for tests and says which tile a tap opens. */
@Immutable
internal data class DockFace(val control: Control, @param:DrawableRes val icon: Int, val text: String?, val description: String, val open: Boolean = true)

/**
 * Moon (with an A for auto night) and the seconds a night shot takes now (#142). Same shape and colors as the
 * Regler button in the dock, only the glyph changes and the pill widens with the seconds (#218). A tap always opens
 * the night sheet on its night tile; with [NightPillTap.NONE] it only shows.
 */
@Composable
internal fun nightFace(pill: NightPillState): DockFace {
    val night = stringResource(R.string.night_mode)
    return DockFace(
        Control.NIGHT_PILL,
        icon = when {
            pill.astro -> R.drawable.ic_astro
            pill.auto -> R.drawable.ic_night_auto
            else -> R.drawable.ic_night
        },
        text = pill.seconds?.let { stringResource(R.string.night_pill_seconds_short, it) },
        description = pill.seconds?.let { stringResource(R.string.night_pill_seconds, night, it) } ?: night,
        open = pill.tap != NightPillTap.NONE,
    )
}

/**
 * The one pill at the right of the dock (#374): Regler button, night, strength and pano turn into each other. A circle
 * with just a symbol, wider with a text; closed ([DockFace.open]) it only shows.
 */
@Composable
internal fun DockPill(face: DockFace, angle: State<Float>, modifier: Modifier = Modifier, onTap: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    MorphPill(
        face,
        scheme.surfaceContainerHighest,
        modifier
            .testTag(face.control.name)
            .clip(CircleShape)
            .then(if (face.open) Modifier.clickable(role = Role.Button, onClick = onTap) else Modifier)
            .semantics { contentDescription = face.description },
        keyOf = { it.icon to it.text },
        place = PillPlace.DOCK_END,
    ) { shown ->
        Row(
            modifier = Modifier
                .height(CameraSpacing.MinTouchTarget)
                .widthIn(min = CameraSpacing.MinTouchTarget)
                .padding(horizontal = if (shown.text != null) CameraSpacing.Sm else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Xs, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(shown.icon), contentDescription = null, tint = scheme.primary,
                // Beside a text the symbol stays upright like the text.
                modifier = Modifier.size(DOCK_PILL_GLYPH).graphicsLayer { if (shown.text == null) rotationZ = angle.value },
            )
            shown.text?.let {
                Text(it, style = CameraTextStyles.zoomStop, color = scheme.primary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
