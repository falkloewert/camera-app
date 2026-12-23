package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Darkens the frozen frame of a lens switch, so the white cue also reads over a white scene (Falk 2026-12-23). */
internal val LENS_CUE_DIM = Color.Black.copy(alpha = 0.24f)

/**
 * The lens a switch is heading for, while its picture is not there yet; null otherwise. Every change of [lens] counts,
 * whoever asked for it (button, double tap, agent), the first value does not. [waiting] is snapshot state: the camera
 * still binds or its session does not stream yet. A swap without a rebind (dual while recording) shows at once and needs no cue.
 */
@Composable
internal fun rememberLensCue(lens: LensFacing, waiting: () -> Boolean): LensFacing? {
    var known by remember { mutableStateOf(lens) }
    var cue by remember { mutableStateOf<LensFacing?>(null) }
    val currentWaiting by rememberUpdatedState(waiting)
    // While composing, not in the effect: the cue belongs into the same frame as the tap, also on a busy main thread.
    if (known != lens) {
        known = lens
        cue = lens.takeIf { waiting() }
    }
    LaunchedEffect(lens) {
        if (cue == null) return@LaunchedEffect
        // A stream that never reports must not leave the cue standing; the frozen frame gives up then too.
        withTimeoutOrNull(FROZEN_FRAME_MAX_MS) { snapshotFlow { currentWaiting() }.first { !it } }
        cue = null
    }
    return cue
}

/** One turn of the switch's arrows: slow enough to be seen as a turn (Falk 2026-12-23), it starts with the tap. */
private const val SWITCH_TURN_MS = 450

/** A full turn of the switch's arrows per change of [lens], always onwards, so every tap shows. */
@Composable
internal fun rememberSwitchTurn(lens: LensFacing): State<Float> {
    var known by remember { mutableStateOf(lens) }
    var turns by remember { mutableIntStateOf(0) }
    if (known != lens) {
        known = lens
        turns += 1
    }
    return animateFloatAsState(turns * 360f, tween(SWITCH_TURN_MS, easing = FastOutSlowInEasing), label = "switchTurn")
}

/** The arrows of a lens switch button, larger than other glyphs so their [turn] shows. */
@Composable
internal fun SwitchArrows(size: Dp, glyphAngle: State<Float>, turn: State<Float>?) = Icon(
    painterResource(R.drawable.ic_flip_camera),
    contentDescription = stringResource(R.string.switch_camera),
    modifier = Modifier.size(size).graphicsLayer { rotationZ = glyphAngle.value + (turn?.value ?: 0f) },
)

/**
 * Where a lens switch lands, small at the top of the viewfinder: a person (front) or a landscape (back). White with a tight shadow, no box and no word (Falk 2026-12-23). It comes and goes without a fade: gone
 * before the new picture shows. Only drawn: no Surface and no FadeAway, both would swallow the next double tap.
 */
@Composable
internal fun LensCue(lens: LensFacing?, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    if (lens == null) return
    val front = lens == LensFacing.FRONT
    val label = stringResource(if (front) R.string.lens_front else R.string.lens_back)
    val glyph = painterResource(if (front) R.drawable.ic_lens_front else R.drawable.ic_lens_back)
    Box(
        modifier
            .size(28.dp)
            .graphicsLayer { rotationZ = glyphAngle.value }
            .testTag("LENS_CUE")
            .clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = label
            },
    ) {
        Icon(glyph, null, Modifier.fillMaxSize().blur(4.dp, BlurredEdgeTreatment.Unbounded), tint = Color.Black.copy(alpha = 0.5f))
        Icon(glyph, null, Modifier.fillMaxSize().blur(1.dp, BlurredEdgeTreatment.Unbounded), tint = Color.Black.copy(alpha = 0.7f))
        Icon(glyph, null, Modifier.fillMaxSize(), tint = Color.White)
    }
}
