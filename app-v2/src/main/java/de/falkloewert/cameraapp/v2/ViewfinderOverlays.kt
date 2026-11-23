package de.falkloewert.cameraapp.v2

import android.media.MediaActionSound
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// M3 emphasized motion curves.
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

private const val FLASH_PEAK_ALPHA = 0.85f
private const val FLASH_MS = 150

// Focus ring per docs/DESIGN-SYSTEM.md section 6.2 (64 dp, 1.5 dp, pulse 1.15 to 1.0 in 250 ms); the engine
// cancels focus metering after 3 s, so the ring leaves about then.
private val FOCUS_RING_DIAMETER = 64.dp
private val FOCUS_RING_STROKE = 1.5.dp
private const val FOCUS_RING_PULSE_FROM = 1.15f
private const val FOCUS_RING_PULSE_MS = 250
private const val FOCUS_RING_HOLD_MS = 2_600L
private const val FOCUS_RING_FADE_MS = 400

/** System shutter and recording sounds (they obey the system's camera sound policy). */
internal class ShutterSounds {
    private val sound = MediaActionSound().apply {
        load(MediaActionSound.SHUTTER_CLICK)
        load(MediaActionSound.START_VIDEO_RECORDING)
        load(MediaActionSound.STOP_VIDEO_RECORDING)
    }

    fun play(trigger: ShutterTrigger) = sound.play(
        when (trigger) {
            ShutterTrigger.PHOTO -> MediaActionSound.SHUTTER_CLICK
            ShutterTrigger.RECORDING_START -> MediaActionSound.START_VIDEO_RECORDING
            ShutterTrigger.RECORDING_STOP -> MediaActionSound.STOP_VIDEO_RECORDING
        },
    )

    // release() exists from API 36; before that the sound pool is freed with the process.
    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) sound.release()
    }
}

/**
 * Plays the pending [cue] (sound and haptic tick, for a photo also the flash) and reports it as handled.
 * Returns the alpha of the black flash overlay. A cue that arrives while the app is not in front, e.g. a clip
 * closed by the lifecycle, stays silent.
 */
@Composable
internal fun rememberShutterFeedback(cue: ShutterCue?, onHandled: (Long) -> Unit): State<Float> {
    val sounds = remember { ShutterSounds() }
    DisposableEffect(sounds) { onDispose(sounds::release) }
    val haptics = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val flash = remember { Animatable(0f) }
    // Own trigger for the flash: handling the cue clears it, which would cancel the animation otherwise.
    var flashes by remember { mutableIntStateOf(0) }

    LaunchedEffect(cue?.id) {
        val pending = cue ?: return@LaunchedEffect
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            sounds.play(pending.trigger)
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            if (pending.trigger == ShutterTrigger.PHOTO) flashes++
        }
        onHandled(pending.id)
    }
    LaunchedEffect(flashes) {
        if (flashes == 0) return@LaunchedEffect
        flash.snapTo(FLASH_PEAK_ALPHA)
        flash.animateTo(0f, tween(FLASH_MS, easing = EmphasizedDecelerate))
    }
    return flash.asState()
}

/**
 * Focus ring centered on [center] (pixels in the viewfinder): pulses in, holds, fades out and then calls
 * [onGone]. Compose it once per tap, e.g. inside `key(tap)`.
 */
@Composable
internal fun FocusRing(center: Offset, onGone: () -> Unit, modifier: Modifier = Modifier) {
    val pulse = remember { Animatable(FOCUS_RING_PULSE_FROM) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        launch { pulse.animateTo(1f, tween(FOCUS_RING_PULSE_MS, easing = EmphasizedDecelerate)) }
        delay(FOCUS_RING_HOLD_MS)
        alpha.animateTo(0f, tween(FOCUS_RING_FADE_MS, easing = EmphasizedAccelerate))
        onGone()
    }
    Box(
        modifier
            .offset {
                val half = FOCUS_RING_DIAMETER.toPx() / 2
                IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
            }
            .size(FOCUS_RING_DIAMETER)
            .graphicsLayer {
                scaleX = pulse.value
                scaleY = pulse.value
                this.alpha = alpha.value
            }
            .border(FOCUS_RING_STROKE, CameraAppTheme.chromeColors.levelerFocusSignal, CircleShape),
    )
}
