package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.NightTimes
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults

/**
 * Ring on the shutter's outer edge during a night shot: one part per step (exposing, processing, saving), see
 * [NightRingClock]. Once [saved] it fills up quickly, then [onFull].
 */
@Composable
internal fun NightCaptureRing(progress: Float?, times: NightTimes?, saved: Boolean, onFull: () -> Unit) {
    val latestProgress by rememberUpdatedState(progress)
    val latestTimes by rememberUpdatedState(times)
    val latestSaved by rememberUpdatedState(saved)
    val latestOnFull by rememberUpdatedState(onFull)
    val shown by produceState(0f) {
        val clock = NightRingClock(startMs = withFrameMillis { it })
        while (value < 1f) value = withFrameMillis { clock.step(latestTimes, latestProgress, latestSaved, it) }
        latestOnFull()
    }
    CircularProgressIndicator(
        progress = { shown },
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

/** Fills round the shutter while the self-timer runs (#159): full when the photo is taken after [seconds]. */
@Composable
internal fun CountdownRing(seconds: Int) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(seconds * 1000, easing = LinearEasing)) }
    CircularProgressIndicator(
        progress = { progress.value },
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

/** Spins round the shutter while a clip is finished. */
@Composable
internal fun StoppingRing() {
    CircularProgressIndicator(
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

private val NIGHT_RING_STROKE = 4.dp
