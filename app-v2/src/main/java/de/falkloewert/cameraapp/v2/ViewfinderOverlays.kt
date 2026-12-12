package de.falkloewert.cameraapp.v2

import android.media.MediaActionSound
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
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
import kotlin.math.abs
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

// Feature 10 sliders at the edge of the viewfinder (Google Camera style, #112, placement see sliderSide): compact, signal yellow like the
// ring. Each slider is a 48 dp wide touch target. They stay longer than the ring and go without a trace: the badge
// in the top bar tells that a value is off neutral.
private const val FOCUS_SLIDERS_HOLD_MS = 5_000L
private val FOCUS_SLIDER_LENGTH = 128.dp
private val FOCUS_SLIDER_ICON = 20.dp
private val FOCUS_SLIDER_THUMB_RADIUS = 7.dp
private val FOCUS_SLIDER_TRACK = 2.dp
private val FOCUS_SLIDER_NEUTRAL_MARK = 10.dp
private const val FOCUS_SLIDER_INACTIVE_ALPHA = 0.35f

/** Dark edge under ring and slider parts, so they stay visible on sky or snow (white and yellow alone: 1:1). */
private const val FOCUS_HALO_ALPHA = 0.45f
private val FOCUS_SLIDER_HALO = Color.Black.copy(alpha = FOCUS_HALO_ALPHA)
private val FOCUS_SLIDER_HALO_WIDTH = 1.5.dp
private val FOCUS_SLIDER_ICON_PAD = 4.dp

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
 * Focus ring centered on [center] (pixels in the viewfinder) and, in the lower half of an edge of the viewfinder ([side]), the brightness
 * and warm/cold sliders (Feature 10), each only where the camera offers it ([exposure] or [warmth] null hides it).
 * The ring pulses in and fades out; the sliders hold longer, any move starts their hold again, then [onGone]. The
 * values last (#112), they start where they were left and stay when the sliders are gone. Compose it once per tap,
 * e.g. inside `key(tap)`.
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
    side: SliderSide = SliderSide.START,
) {
    val pulse = remember { Animatable(FOCUS_RING_PULSE_FROM) }
    val alpha = remember { Animatable(1f) }
    val sliderAlpha = remember { Animatable(1f) }
    var moves by remember { mutableIntStateOf(0) }
    val exposureDrag = remember { MutableInteractionSource() }
    val warmthDrag = remember { MutableInteractionSource() }
    // Both read unconditionally: a short-circuit would drop the second collector from composition.
    val exposureDragged by exposureDrag.collectIsDraggedAsState()
    val warmthDragged by warmthDrag.collectIsDraggedAsState()
    val dragging = exposureDragged || warmthDragged
    // Thumb positions: continuous, the camera takes rounded values (whole exposure steps, warmth steps).
    var exposurePosition by remember { mutableFloatStateOf(exposure?.index?.toFloat() ?: 0f) }
    var warmthPosition by remember { mutableFloatStateOf(warmth ?: 0f) }
    // A reset from outside (app left the foreground, rebind after a failed capture) moves the thumbs back
    // to neutral. Not while dragging: the camera value lags a frame behind the finger there.
    LaunchedEffect(exposure?.index, warmth, dragging) {
        if (dragging) return@LaunchedEffect
        if (exposure?.index == 0 && exposurePosition.roundToInt() != 0) exposurePosition = 0f
        if (warmth == 0f && abs(warmthPosition) * WARMTH_STEPS >= 0.5f) warmthPosition = 0f
    }
    LaunchedEffect(Unit) { pulse.animateTo(1f, tween(FOCUS_RING_PULSE_MS, easing = EmphasizedDecelerate)) }
    LaunchedEffect(Unit) {
        delay(FOCUS_RING_HOLD_MS)
        alpha.animateTo(0f, tween(FOCUS_RING_FADE_MS, easing = EmphasizedAccelerate))
    }
    LaunchedEffect(moves, dragging) {
        sliderAlpha.snapTo(1f)
        if (dragging) return@LaunchedEffect
        delay(FOCUS_SLIDERS_HOLD_MS)
        sliderAlpha.animateTo(0f, tween(FOCUS_RING_FADE_MS, easing = EmphasizedAccelerate))
        onGone()
    }
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .graphicsLayer { this.alpha = alpha.value }
                .offset {
                    val half = FOCUS_RING_DIAMETER.toPx() / 2
                    IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
                }
                .size(FOCUS_RING_DIAMETER)
                .graphicsLayer {
                    scaleX = pulse.value
                    scaleY = pulse.value
                }
                .border(FOCUS_RING_STROKE + FOCUS_SLIDER_HALO_WIDTH * 2, FOCUS_SLIDER_HALO, CircleShape)
                .padding(FOCUS_SLIDER_HALO_WIDTH)
                .border(FOCUS_RING_STROKE, CameraAppTheme.chromeColors.levelerFocusSignal, CircleShape),
        )
        if (exposure == null && warmth == null) return@Box
        Row(
            Modifier
                .align(if (side == SliderSide.START) Alignment.BottomStart else Alignment.BottomEnd)
                .padding(
                    start = if (side == SliderSide.START) CameraSpacing.Sm else 0.dp,
                    end = if (side == SliderSide.END) CameraSpacing.Sm else 0.dp,
                    bottom = CameraSpacing.Sm,
                )
                .graphicsLayer { this.alpha = sliderAlpha.value },
        ) {
            if (exposure != null) {
                FocusSlider(
                    position = exposurePosition,
                    range = exposure.min.toFloat()..exposure.max.toFloat(),
                    onMove = {
                        exposurePosition = it
                        moves++
                        onExposure(it.roundToInt())
                    },
                    icon = R.drawable.ic_brightness,
                    label = R.string.focus_brightness,
                    tag = Control.BRIGHTNESS,
                    interactionSource = exposureDrag,
                )
            }
            if (warmth != null) {
                FocusSlider(
                    position = warmthPosition,
                    range = -1f..1f,
                    onMove = {
                        warmthPosition = it
                        moves++
                        onWarmth(it)
                    },
                    icon = R.drawable.ic_warmth,
                    label = R.string.focus_warmth,
                    tag = Control.WARMTH,
                    interactionSource = warmthDrag,
                )
            }
        }
    }
}

/**
 * Compact vertical slider in Google Camera style: thin track with a neutral mark in the middle, the part
 * between neutral and the thumb at [position] in signal yellow, the glyph below. The thumb follows the
 * finger (top = more: brighter, warmer) and ticks when it crosses or reaches neutral.
 */
@Composable
private fun FocusSlider(
    position: Float,
    range: ClosedFloatingPointRange<Float>,
    onMove: (Float) -> Unit,
    @DrawableRes icon: Int,
    @StringRes label: Int,
    tag: Control,
    interactionSource: MutableInteractionSource,
) {
    val signal = CameraAppTheme.chromeColors.levelerFocusSignal
    val haptics = LocalHapticFeedback.current
    val description = stringResource(label)
    val radiusPx = with(LocalDensity.current) { FOCUS_SLIDER_THUMB_RADIUS.toPx() }
    var trackPx by remember { mutableFloatStateOf(1f) }
    val span = range.endInclusive - range.start
    // Several drag deltas can arrive within one frame, before [position] comes back recomposed.
    val latest = remember { floatArrayOf(position) }
    latest[0] = position

    fun moveTo(next: Float) {
        val from = latest[0]
        val clamped = next.coerceIn(range)
        if (clamped == from) return
        if (from != 0f && (clamped == 0f || sign(clamped) != sign(from))) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        latest[0] = clamped
        onMove(clamped)
    }

    // The finger's own position, apart from the shown value: near neutral the value sticks to 0 (#112).
    val finger = remember { floatArrayOf(position) }
    val drag = rememberDraggableState { delta ->
        finger[0] = (finger[0] - delta / trackPx * span).coerceIn(range)
        moveTo(magneticZero(finger[0], range))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier
                .size(CameraSpacing.MinTouchTarget, FOCUS_SLIDER_LENGTH)
                .testTag(tag.name)
                .onSizeChanged { trackPx = (it.height - 2 * radiusPx).coerceAtLeast(1f) }
                .draggable(
                    drag,
                    Orientation.Vertical,
                    interactionSource = interactionSource,
                    onDragStarted = { finger[0] = magneticZeroInverse(latest[0], range) },
                )
                .semantics {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(position, range)
                    setProgress {
                        moveTo(it)
                        true
                    }
                },
        ) {
            val radius = radiusPx
            val x = size.width / 2
            fun yOf(value: Float) = radius + (1 - (value - range.start) / span) * (size.height - 2 * radius)
            val neutral = yOf(0f)
            val thumb = yOf(position)
            val stroke = FOCUS_SLIDER_TRACK.toPx()
            val halo = 2 * FOCUS_SLIDER_HALO_WIDTH.toPx()
            val mark = FOCUS_SLIDER_NEUTRAL_MARK.toPx() / 2
            val top = Offset(x, radius)
            val bottom = Offset(x, size.height - radius)
            val markStart = Offset(x - mark, neutral)
            val markEnd = Offset(x + mark, neutral)
            // Halo first, as one layer: overlapping parts must not darken each other.
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = FOCUS_HALO_ALPHA })
            drawLine(Color.Black, top, bottom, stroke + halo, StrokeCap.Round)
            drawLine(Color.Black, markStart, markEnd, stroke + halo, StrokeCap.Round)
            drawLine(Color.Black, Offset(x, neutral), Offset(x, thumb), stroke * 2 + halo, StrokeCap.Round)
            drawCircle(Color.Black, radius + halo / 2, Offset(x, thumb))
            drawContext.canvas.restore()
            drawLine(Color.White.copy(alpha = FOCUS_SLIDER_INACTIVE_ALPHA), top, bottom, stroke, StrokeCap.Round)
            drawLine(Color.White, markStart, markEnd, stroke, StrokeCap.Round)
            drawLine(signal, Offset(x, neutral), Offset(x, thumb), stroke * 2, StrokeCap.Round)
            drawCircle(signal, radius, Offset(x, thumb))
        }
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .padding(top = CameraSpacing.Xs)
                .background(FOCUS_SLIDER_HALO, CircleShape)
                .padding(FOCUS_SLIDER_ICON_PAD)
                .size(FOCUS_SLIDER_ICON),
        )
    }
}
