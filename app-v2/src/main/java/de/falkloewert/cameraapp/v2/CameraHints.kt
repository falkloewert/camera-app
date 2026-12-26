package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing

/** Seconds left of the self-timer in the middle of the viewfinder; a live region, so TalkBack counts too. */
@Composable
internal fun Countdown(seconds: Int, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.countdown_description, seconds, seconds)
    Surface(
        shape = CircleShape,
        color = overlayContainer(),
        modifier = modifier
            .graphicsLayer { rotationZ = glyphAngle.value }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = description
            },
    ) {
        Text(
            text = "$seconds",
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = CameraSpacing.Xl, vertical = CameraSpacing.Md),
        )
    }
}

/**
 * Brightness or warm/cold is off neutral (#112): the chip shows which one and its direction, so nobody shoots
 * underexposed without knowing, and a tap sets both back to neutral. No amounts, it has to stay small with more settings
 * to come (Falk 2026-12-25); TalkBack still reads them.
 */
@Composable
internal fun AdjustmentBadgeChip(badge: AdjustmentBadge, onReset: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val exposure = badge.exposureEv?.let { exposureText(it) }
    val warmth = badge.warmth?.let { warmthText(it) }
    val description = listOfNotNull(
        exposure?.let { stringResource(R.string.adjustment_brightness, it) },
        warmth?.let { stringResource(R.string.adjustment_warmth, it) },
    ).joinToString(", ") + ". " + stringResource(R.string.adjustment_reset)
    AssistChip(
        onClick = onReset,
        label = {
            Row(
                // A second value widens the chip gliding.
                Modifier.animateContentSize(tween(FADE_MS, easing = SLIDE_EASING)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            ) {
                badge.exposureEv?.let { AdjustmentValue(R.drawable.ic_brightness, adjustmentSign(it)) }
                badge.warmth?.let { AdjustmentValue(R.drawable.ic_warmth, adjustmentSign(it)) }
            }
        },
        trailingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_reset),
                contentDescription = null,
                tint = scheme.onSurface,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(containerColor = overlayContainer(), labelColor = scheme.onSurface),
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/** Direction of a value off neutral, with a real minus like [exposureText]. */
internal fun adjustmentSign(value: Float): String = if (value < 0f) "\u2212" else "+"

@Composable
private fun AdjustmentValue(@DrawableRes icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = CameraSpacing.Xs))
    }
}

/** M3 dialog-style card in the middle of the dead viewfinder; only a failed start offers a retry. */
@Composable
internal fun NoticeCard(notice: ViewfinderNotice, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (title, body) = notice.textRes()
    Surface(
        modifier = modifier.padding(CameraSpacing.Lg).widthIn(max = 360.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(CameraSpacing.Lg), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            if (notice == ViewfinderNotice.BIND_FAILED) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.notice_retry)) }
                }
            }
        }
    }
}

/** Title and body string resources of a notice. */
private fun ViewfinderNotice.textRes(): Pair<Int, Int> = when (this) {
    ViewfinderNotice.CAMERA_IN_USE -> R.string.notice_in_use_title to R.string.notice_in_use_body
    ViewfinderNotice.CAMERA_DISABLED -> R.string.notice_disabled_title to R.string.notice_disabled_body
    ViewfinderNotice.DO_NOT_DISTURB -> R.string.notice_dnd_title to R.string.notice_dnd_body
    ViewfinderNotice.CAMERA_FATAL -> R.string.notice_fatal_title to R.string.notice_fatal_body
    ViewfinderNotice.CAMERA_ERROR -> R.string.notice_error_title to R.string.notice_error_body
    ViewfinderNotice.BIND_FAILED -> R.string.notice_bind_failed_title to R.string.notice_bind_failed_body
}
