package de.falkloewert.cameraapp.v2

import android.media.MediaActionSound
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.sign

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

// Feature 10 sliders next to the ring (Google Camera style): compact, signal yellow like the ring.
// Each slider is a 48 dp wide touch target.
private val FOCUS_SLIDER_LENGTH = 128.dp
private val FOCUS_SLIDER_GAP = 8.dp
private val FOCUS_SLIDER_ICON = 20.dp
private val FOCUS_SLIDER_THUMB_RADIUS = 7.dp
private val FOCUS_SLIDER_TRACK = 2.dp
private val FOCUS_SLIDER_NEUTRAL_MARK = 10.dp
private const val FOCUS_SLIDER_INACTIVE_ALPHA = 0.35f
private const val FOCUS_CONTROLS_DIM_ALPHA = 0.5f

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

    fun release() = sound.release()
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
 * Focus ring centered on [center] (pixels in the viewfinder) with the brightness and warm/cold sliders next
 * to it (Feature 10), each only where the camera offers it ([exposure] or [warmth] null hides it). Pulses
 * in, holds, fades out and then calls [onGone]; any slider move starts the hold again. While a value is not
 * neutral it stays, dimmed, so the change in effect remains visible until the next tap. Compose it once per
 * tap, e.g. inside `key(tap)`.
 */
@Composable
internal fun FocusControls(
    center: Offset,
    exposure: ExposureSlider?,
    warmth: Float?,
    onExposure: (Int) -> Unit,
    onWarmth: (Float) -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pulse = remember { Animatable(FOCUS_RING_PULSE_FROM) }
    val alpha = remember { Animatable(1f) }
    val adjusted = (exposure?.index ?: 0) != 0 || (warmth ?: 0f) != 0f
    var moves by remember { mutableIntStateOf(0) }
    val exposureDrag = remember { MutableInteractionSource() }
    val warmthDrag = remember { MutableInteractionSource() }
    val dragging = exposureDrag.collectIsDraggedAsState().value || warmthDrag.collectIsDraggedAsState().value
    LaunchedEffect(Unit) { pulse.animateTo(1f, tween(FOCUS_RING_PULSE_MS, easing = EmphasizedDecelerate)) }
    LaunchedEffect(moves, adjusted, dragging) {
        alpha.snapTo(1f)
        if (dragging) return@LaunchedEffect
        delay(FOCUS_RING_HOLD_MS)
        alpha.animateTo(if (adjusted) FOCUS_CONTROLS_DIM_ALPHA else 0f, tween(FOCUS_RING_FADE_MS, easing = EmphasizedAccelerate))
        if (!adjusted) onGone()
    }
    Box(modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }) {
        Box(
            Modifier
                .offset {
                    val half = FOCUS_RING_DIAMETER.toPx() / 2
                    IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
                }
                .size(FOCUS_RING_DIAMETER)
                .graphicsLayer {
                    scaleX = pulse.value
                    scaleY = pulse.value
                }
                .border(FOCUS_RING_STROKE, CameraAppTheme.chromeColors.levelerFocusSignal, CircleShape),
        )
        if (exposure == null && warmth == null) return@Box
        Row(Modifier.besideRing(center)) {
            if (exposure != null) {
                // Continuous for a smooth drag, the camera takes whole steps.
                FocusSlider(
                    initial = exposure.index.toFloat(),
                    range = exposure.min.toFloat()..exposure.max.toFloat(),
                    onValueChange = {
                        moves++
                        onExposure(it.roundToInt())
                    },
                    icon = R.drawable.ic_brightness,
                    label = R.string.focus_brightness,
                    interactionSource = exposureDrag,
                )
            }
            if (warmth != null) {
                FocusSlider(
                    initial = warmth,
                    range = -1f..1f,
                    onValueChange = {
                        moves++
                        onWarmth(it)
                    },
                    icon = R.drawable.ic_warmth,
                    label = R.string.focus_warmth,
                    interactionSource = warmthDrag,
                )
            }
        }
    }
}

/**
 * Compact vertical slider in Google Camera style: thin track with a neutral mark in the middle, the part
 * between neutral and the thumb in signal yellow, the glyph below. The thumb follows the finger (top = more:
 * brighter, warmer) and ticks when it crosses neutral. It keeps its own position: the values only change
 * from outside with a new tap, which composes a new slider.
 */
@Composable
private fun FocusSlider(
    initial: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    @DrawableRes icon: Int,
    @StringRes label: Int,
    interactionSource: MutableInteractionSource,
) {
    val signal = CameraAppTheme.chromeColors.levelerFocusSignal
    val haptics = LocalHapticFeedback.current
    val description = stringResource(label)
    var position by remember { mutableFloatStateOf(initial.coerceIn(range)) }
    val radiusPx = with(LocalDensity.current) { FOCUS_SLIDER_THUMB_RADIUS.toPx() }
    var trackPx by remember { mutableFloatStateOf(1f) }
    val span = range.endInclusive - range.start

    fun moveTo(next: Float) {
        val clamped = next.coerceIn(range)
        if (clamped == position) return
        if (sign(clamped) != sign(position)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        position = clamped
        onValueChange(clamped)
    }

    val drag = rememberDraggableState { delta -> moveTo(position - delta / trackPx * span) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier
                .size(CameraSpacing.MinTouchTarget, FOCUS_SLIDER_LENGTH)
                .onSizeChanged { trackPx = (it.height - 2 * radiusPx).coerceAtLeast(1f) }
                .draggable(drag, Orientation.Vertical, interactionSource = interactionSource)
                .semantics {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(position, range)
                    setProgress { moveTo(it); true }
                },
        ) {
            val radius = radiusPx
            val x = size.width / 2
            fun yOf(value: Float) = radius + (1 - (value - range.start) / span) * (size.height - 2 * radius)
            val neutral = yOf(0f)
            val thumb = yOf(position)
            val stroke = FOCUS_SLIDER_TRACK.toPx()
            drawLine(
                Color.White.copy(alpha = FOCUS_SLIDER_INACTIVE_ALPHA),
                Offset(x, radius),
                Offset(x, size.height - radius),
                stroke,
                StrokeCap.Round,
            )
            val mark = FOCUS_SLIDER_NEUTRAL_MARK.toPx() / 2
            drawLine(Color.White, Offset(x - mark, neutral), Offset(x + mark, neutral), stroke, StrokeCap.Round)
            drawLine(signal, Offset(x, neutral), Offset(x, thumb), stroke * 2, StrokeCap.Round)
            drawCircle(signal, radius, Offset(x, thumb))
        }
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.padding(top = CameraSpacing.Xs).size(FOCUS_SLIDER_ICON),
        )
    }
}

/**
 * Places the content right of the ring at [center], or left of it where the right side is too narrow,
 * vertically centered on the ring and kept inside the viewfinder.
 */
private fun Modifier.besideRing(center: Offset) = layout { measurable, constraints ->
    val panel = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val gap = (FOCUS_RING_DIAMETER / 2 + FOCUS_SLIDER_GAP).roundToPx()
    val right = center.x.roundToInt() + gap
    val x = if (right + panel.width <= constraints.maxWidth) right else center.x.roundToInt() - gap - panel.width
    val y = (center.y.roundToInt() - panel.height / 2).coerceIn(0, (constraints.maxHeight - panel.height).coerceAtLeast(0))
    layout(constraints.maxWidth, constraints.maxHeight) { panel.place(x.coerceAtLeast(0), y) }
}
