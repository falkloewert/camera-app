package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The cue stays at least this long, also where no rebind follows (dual swap while recording). */
private const val LENS_CUE_MIN_MS = 500L

/**
 * The lens a switch is heading for, while its picture is not there yet; null otherwise. Every change of [lens] counts,
 * whoever asked for it (button, double tap, agent), the first value does not. [waiting] is snapshot state: the camera
 * still binds or the frozen frame still covers the viewfinder.
 */
@Composable
internal fun rememberLensCue(lens: LensFacing, waiting: () -> Boolean): LensFacing? {
    var known by remember { mutableStateOf(lens) }
    var cue by remember { mutableStateOf<LensFacing?>(null) }
    val currentWaiting by rememberUpdatedState(waiting)
    // While composing, not in the effect: the cue belongs into the same frame as the tap, also on a busy main thread.
    if (known != lens) {
        known = lens
        cue = lens
    }
    LaunchedEffect(lens) {
        if (cue == null) return@LaunchedEffect
        delay(LENS_CUE_MIN_MS)
        // A stream that never reports must not leave the cue standing; the frozen frame gives up then too.
        withTimeoutOrNull(FROZEN_FRAME_MAX_MS) { snapshotFlow { currentWaiting() }.first { !it } }
        cue = null
    }
    return cue
}

/** Half a turn of the switch's arrows per change of [lens], always onwards, so every tap shows. */
@Composable
internal fun rememberSwitchTurn(lens: LensFacing): State<Float> {
    var known by remember { mutableStateOf(lens) }
    var turns by remember { mutableIntStateOf(0) }
    if (known != lens) {
        known = lens
        turns += 1
    }
    return animateFloatAsState(turns * 180f, tween(FADE_MS, easing = SLIDE_EASING), label = "switchTurn")
}

/**
 * Where a lens switch lands, in the middle of the viewfinder: person „Vorne“ or landscape „Hinten“, [small] while
 * recording. Only drawn: no Surface and no FadeAway, both would swallow the next double tap on the viewfinder.
 */
@Composable
internal fun LensCue(lens: LensFacing?, small: Boolean, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(lens) }
    if (lens != null) last = lens
    val alpha = animateFloatAsState(if (lens != null) 1f else 0f, if (lens != null) snap() else tween(TAP_MS), label = "lensCue")
    val shown = last ?: return
    if (lens == null && alpha.value == 0f) return
    val front = shown == LensFacing.FRONT
    val label = stringResource(if (front) R.string.lens_front else R.string.lens_back)
    Column(
        modifier
            .graphicsLayer {
                this.alpha = alpha.value
                rotationZ = glyphAngle.value
            }
            .background(overlayContainer(), RoundedCornerShape(if (small) 20.dp else 28.dp))
            .padding(horizontal = if (small) CameraSpacing.Md else CameraSpacing.Xl, vertical = if (small) CameraSpacing.Sm else CameraSpacing.Md)
            .testTag("LENS_CUE")
            .clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = label
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(if (front) R.drawable.ic_lens_front else R.drawable.ic_lens_back),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(if (small) 28.dp else 64.dp),
        )
        Text(
            label,
            style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
