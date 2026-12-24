package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles

private val DOCK_PILL_GLYPH = 24.dp

/**
 * Moon (with an A for auto night) and the seconds a night shot takes now (#142). Same shape and colors as the
 * Regler button in the dock, only the glyph changes and the pill widens with the seconds (#218). A tap always opens
 * the night sheet on its night tile; with [NightPillTap.NONE] it only shows.
 */
@Composable
internal fun NightPill(pill: NightPillState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val night = stringResource(R.string.night_mode)
    val description = pill.seconds?.let { stringResource(R.string.night_pill_seconds, night, it) } ?: night
    DockPill(
        icon = when {
            pill.astro -> R.drawable.ic_astro
            pill.auto -> R.drawable.ic_night_auto
            else -> R.drawable.ic_night
        },
        text = pill.seconds?.let { stringResource(R.string.night_pill_seconds_short, it) },
        description = description,
        onTap = onTap.takeIf { pill.tap != NightPillTap.NONE },
        modifier = modifier,
    )
}

/** Shape and colors of the Regler button at the right of the dock, wider with a [text]; without [onTap] it only shows. */
@Composable
internal fun DockPill(@DrawableRes icon: Int, text: String?, description: String, onTap: (() -> Unit)?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .heightIn(min = CameraSpacing.MinTouchTarget)
            .clip(CircleShape)
            .then(if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap) else Modifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(CameraSpacing.MinTouchTarget)
                .widthIn(min = CameraSpacing.MinTouchTarget)
                .background(scheme.surfaceContainerHighest, CircleShape)
                .padding(horizontal = if (text != null) CameraSpacing.Sm else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Xs, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(DOCK_PILL_GLYPH))
            text?.let {
                Text(it, style = CameraTextStyles.zoomStop, color = scheme.primary, maxLines = 1, softWrap = false)
            }
        }
    }
}
