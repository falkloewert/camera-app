package de.falkloewert.cameraapp.v2

import android.media.MediaActionSound
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

// Feature 10 sliders stacked vertically on the left edge of the viewfinder (Pixel Camera style, #112): the right edge
// stays free for the expandable rail. Each slider is a 48 dp wide touch target with a circular white thumb carrying its
// icon. They stay longer than the ring and go without a trace: the badge in the top left tells that a value is off neutral.
private const val FOCUS_SLIDERS_HOLD_MS = 5_000L
private val FOCUS_SLIDER_LENGTH = 136.dp
private val FOCUS_SLIDER_GAP = 12.dp
private val FOCUS_SLIDER_TOP_CLEARANCE = 64.dp
private val FOCUS_SLIDER_THUMB_SIZE = 32.dp
private val FOCUS_SLIDER_ICON = 18.dp
private val FOCUS_SLIDER_RESET_ICON = 20.dp
private val FOCUS_SLIDER_TRACK = 3.dp
private val FOCUS_SLIDER_NEUTRAL_MARK = 10.dp
private const val FOCUS_SLIDER_INACTIVE_ALPHA = 0.40f
private val FOCUS_SLIDER_INACTIVE_COLOR = Color.White.copy(alpha = FOCUS_SLIDER_INACTIVE_ALPHA)
private val WARMTH_WARM_COLOR = Color(0xFFF2994A)
private val WARMTH_NEUTRAL_COLOR = Color(0xFFE0E0E0)
private val WARMTH_COOL_COLOR = Color(0xFF4A90E2)
private val WARMTH_GRADIENT_COLORS = listOf(WARMTH_WARM_COLOR, WARMTH_NEUTRAL_COLOR, WARMTH_COOL_COLOR)

/** Dark edge under ring and slider parts, so they stay visible on sky or snow (white alone: 1:1). */
private const val FOCUS_HALO_ALPHA = 0.45f
private val FOCUS_SLIDER_HALO = Color.Black.copy(alpha = FOCUS_HALO_ALPHA)
private val FOCUS_SLIDER_HALO_WIDTH = 1.5.dp
private val FOCUS_SLIDER_ICON_PAD = 6.dp

private fun mustPlayShutterSound() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MediaActionSound.mustPlayShutterSound()

internal interface ShutterSoundPlayer {
    fun load(soundName: Int)
    fun play(soundName: Int)
    fun release()
}

private class MediaActionSoundPlayer : ShutterSoundPlayer {
    private val sound = MediaActionSound()
    override fun load(soundName: Int) = sound.load(soundName)
    override fun play(soundName: Int) = sound.play(soundName)
    override fun release() = sound.release()
}

private val PRELOAD_SOUNDS = intArrayOf(
    MediaActionSound.SHUTTER_CLICK,
    MediaActionSound.START_VIDEO_RECORDING,
    MediaActionSound.STOP_VIDEO_RECORDING,
)

/**
 * System shutter and recording sounds (they obey the system's camera sound policy).
 * Loading, playback and release are serialized off the main thread so startup composition never
 * blocks on OGG decoding and [release] can never race with an in-flight [MediaActionSound.load].
 */
internal class ShutterSounds(
    io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val createPlayer: () -> ShutterSoundPlayer = ::MediaActionSoundPlayer,
) {
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val released = AtomicBoolean(false)
    private var player: ShutterSoundPlayer? = null

    // Called only once the composition commits. An abandoned remember owns no audio resources.
    fun preload() {
        scope.launch {
            if (released.get() || player != null) return@launch
            val created = createPlayer()
            player = created
            for (id in PRELOAD_SOUNDS) {
                if (released.get()) break
                created.load(id)
            }
        }
    }

    fun play(trigger: ShutterTrigger) {
        if (released.get()) return
        val id = when (trigger) {
            ShutterTrigger.PHOTO, ShutterTrigger.VIDEO_PHOTO -> MediaActionSound.SHUTTER_CLICK
            ShutterTrigger.RECORDING_START -> MediaActionSound.START_VIDEO_RECORDING
            ShutterTrigger.RECORDING_STOP -> MediaActionSound.STOP_VIDEO_RECORDING
        }
        scope.launch {
            if (released.get()) return@launch
            val active = player ?: createPlayer().also { player = it }
            active.play(id)
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        scope.launch {
            player?.release()
            player = null
            scope.cancel()
        }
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
    DisposableEffect(sounds) {
        sounds.preload()
        onDispose(sounds::release)
    }
    val haptics = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val flash = remember { Animatable(0f) }
    // Own trigger for the flash: handling the cue clears it, which would cancel the animation otherwise.
    var flashes by remember { mutableIntStateOf(0) }

    LaunchedEffect(cue?.id) {
        val pending = cue ?: return@LaunchedEffect
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            // A photo while recording (#195) stays silent, the microphone would take click and buzz into the clip;
            // only where the law asks for the shutter sound (MediaActionSound.mustPlayShutterSound) it plays.
            if (pending.trigger != ShutterTrigger.VIDEO_PHOTO) {
                sounds.play(pending.trigger)
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            } else if (mustPlayShutterSound()) {
                sounds.play(pending.trigger)
            }
            if (pending.trigger == ShutterTrigger.PHOTO || pending.trigger == ShutterTrigger.VIDEO_PHOTO) flashes++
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
 * Focus ring centered on [center] (pixels in the viewfinder) and vertical sliders stacked on the left edge of the
 * viewfinder (Pixel Camera style, #112): brightness on top, warm/cold below (orange-to-blue track), with a reset arrow
 * above whenever either value is off neutral. Keeping both on the left leaves the right edge completely free for the
 * expandable rail; [band] moves a lone brightness slider in Dual mode away from a left-corner bubble. [badge] holds the
 * camera's values, TalkBack reads them on the sliders.
 * The ring pulses in and fades out; the sliders hold longer, any move starts their hold again, then [onGone].
 * Compose it once per tap, e.g. inside `key(tap)`.
 */
@Composable
internal fun FocusControls(
    center: Offset,
    exposure: ExposureSlider?,
    warmth: Float?,
    onExposure: (Int) -> Unit,
    onWarmth: (Float) -> Unit,
    onReset: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
    band: SliderBand = SliderBand.CENTER,
    badge: AdjustmentBadge? = null,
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
    val exposurePosition = remember { mutableFloatStateOf(exposure?.index?.toFloat() ?: 0f) }
    val warmthPosition = remember { mutableFloatStateOf(warmth ?: 0f) }
    // A reset from outside (badge tap, app left the foreground, rebind) moves the thumbs back to neutral.
    // Not while dragging: the camera value lags a frame behind the finger there.
    LaunchedEffect(exposure?.index, warmth, dragging) {
        if (dragging) return@LaunchedEffect
        if (exposure?.index == 0 && exposurePosition.floatValue.roundToInt() != 0) exposurePosition.floatValue = 0f
        if (warmth == 0f && abs(warmthPosition.floatValue) * WARMTH_STEPS >= 0.5f) warmthPosition.floatValue = 0f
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
    val hasExposure = exposure != null
    val hasWarmth = warmth != null
    val offNeutral by remember(hasExposure, hasWarmth) {
        derivedStateOf {
            (hasExposure && exposurePosition.floatValue.roundToInt() != 0) ||
                (hasWarmth && abs(warmthPosition.floatValue) * WARMTH_STEPS >= 0.5f)
        }
    }
    val alignment = when (band) {
        SliderBand.TOP -> Alignment.TopStart
        SliderBand.CENTER -> Alignment.CenterStart
        SliderBand.BOTTOM -> Alignment.BottomStart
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
                .border(FOCUS_RING_STROKE, CameraChromeColors.levelerFocusSignal, CircleShape),
        )
        if (exposure == null && warmth == null) return@Box
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(alignment)
                .padding(
                    start = CameraSpacing.Sm,
                    top = if (band == SliderBand.TOP) FOCUS_SLIDER_TOP_CLEARANCE else 0.dp,
                    bottom = if (band == SliderBand.BOTTOM) CameraSpacing.Sm else 0.dp,
                )
                .graphicsLayer { this.alpha = sliderAlpha.value },
        ) {
            SliderResetSlot(visible = offNeutral) {
                exposurePosition.floatValue = 0f
                warmthPosition.floatValue = 0f
                moves++
                onReset()
            }
            if (exposure != null) {
                FocusSlider(
                    position = exposurePosition,
                    range = exposure.min.toFloat()..exposure.max.toFloat(),
                    onMove = {
                        exposurePosition.floatValue = it
                        if (!dragging) moves++
                        onExposure(it.roundToInt())
                    },
                    icon = R.drawable.ic_brightness,
                    label = R.string.focus_brightness,
                    valueText = exposureText(badge?.exposureEv),
                    tag = Control.BRIGHTNESS,
                    interactionSource = exposureDrag,
                    warmthGradient = false,
                )
            }
            if (exposure != null && warmth != null) {
                Spacer(Modifier.height(FOCUS_SLIDER_GAP))
            }
            if (warmth != null) {
                FocusSlider(
                    position = warmthPosition,
                    range = -1f..1f,
                    onMove = {
                        warmthPosition.floatValue = it
                        if (!dragging) moves++
                        onWarmth(it)
                    },
                    icon = R.drawable.ic_warmth,
                    label = R.string.focus_warmth,
                    valueText = warmthText(badge?.warmth),
                    tag = Control.WARMTH,
                    interactionSource = warmthDrag,
                    warmthGradient = true,
                )
            }
            // Keeps a lone centered slider balanced vertically against the reset slot above it.
            if (band == SliderBand.CENTER && (exposure == null || warmth == null)) {
                Spacer(Modifier.height(CameraSpacing.MinTouchTarget))
            }
        }
    }
}

/** Fixed 48 dp slot above the slider holding the reset arrow while off neutral, so the track never shifts. */
@Composable
private fun SliderResetSlot(visible: Boolean, onReset: () -> Unit) {
    Box(Modifier.size(CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
        FadeAway(true.takeIf { visible }) {
            IconButton(onClick = onReset, modifier = Modifier.size(CameraSpacing.MinTouchTarget)) {
                Icon(
                    painter = painterResource(R.drawable.ic_reset),
                    contentDescription = stringResource(R.string.adjustment_reset),
                    tint = CameraChromeColors.primaryGlyph,
                    modifier = Modifier
                        .background(FOCUS_SLIDER_HALO, CircleShape)
                        .padding(FOCUS_SLIDER_ICON_PAD)
                        .size(FOCUS_SLIDER_RESET_ICON),
                )
            }
        }
    }
}

/**
 * Vertical slider in Pixel Camera style: thin track with a neutral mark in the middle (orange-to-blue gradient for
 * warm/cold, white active segment for brightness) and a circular white thumb carrying its icon. The thumb follows the
 * finger (top = more: brighter, warmer) and ticks when it crosses or reaches neutral.
 */
@Composable
private fun FocusSlider(
    position: State<Float>,
    range: ClosedFloatingPointRange<Float>,
    onMove: (Float) -> Unit,
    @DrawableRes icon: Int,
    @StringRes label: Int,
    valueText: String,
    tag: Control,
    interactionSource: MutableInteractionSource,
    warmthGradient: Boolean,
) {
    val haptics = LocalHapticFeedback.current
    val description = stringResource(label)
    val density = LocalDensity.current
    val thumbRadiusPx = with(density) { (FOCUS_SLIDER_THUMB_SIZE / 2).toPx() }
    val defaultHeightPx = with(density) { FOCUS_SLIDER_LENGTH.toPx() }
    var sliderHeightPx by remember(defaultHeightPx) { mutableFloatStateOf(defaultHeightPx) }
    val trackPx = (sliderHeightPx - 2 * thumbRadiusPx).coerceAtLeast(1f)
    val span = range.endInclusive - range.start

    fun moveTo(next: Float) {
        val from = position.value
        val clamped = next.coerceIn(range)
        if (clamped == from) return
        if (from != 0f && (clamped == 0f || sign(clamped) != sign(from))) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        onMove(clamped)
    }

    // The finger's own position, apart from the shown value: near neutral the value sticks to 0 (#112).
    val finger = remember { floatArrayOf(position.value) }
    val drag = rememberDraggableState { delta ->
        finger[0] = (finger[0] - delta / trackPx * span).coerceIn(range)
        moveTo(magneticZero(finger[0], range))
    }

    fun yOf(value: Float, height: Float) =
        thumbRadiusPx + (1f - (value - range.start) / span) * (height - 2 * thumbRadiusPx)

    Box(
        Modifier
            .size(CameraSpacing.MinTouchTarget, FOCUS_SLIDER_LENGTH)
            .testTag(tag.name)
            .onSizeChanged { sliderHeightPx = it.height.toFloat().coerceAtLeast(2 * thumbRadiusPx + 1f) }
            .draggable(
                drag,
                Orientation.Vertical,
                interactionSource = interactionSource,
                onDragStarted = { finger[0] = magneticZeroInverse(position.value, range) },
            )
            .semantics {
                contentDescription = description
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(position.value, range)
                setProgress {
                    moveTo(it)
                    true
                }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val x = size.width / 2f
                    val neutral = yOf(0f, size.height)
                    val stroke = FOCUS_SLIDER_TRACK.toPx()
                    val halo = 2f * FOCUS_SLIDER_HALO_WIDTH.toPx()
                    val mark = FOCUS_SLIDER_NEUTRAL_MARK.toPx() / 2f
                    val top = Offset(x, thumbRadiusPx)
                    val bottom = Offset(x, size.height - thumbRadiusPx)
                    val markStart = Offset(x - mark, neutral)
                    val markEnd = Offset(x + mark, neutral)
                    val bounds = Rect(Offset.Zero, size)
                    val haloPaint = Paint().apply { alpha = FOCUS_HALO_ALPHA }
                    val gradient = if (warmthGradient) {
                        Brush.verticalGradient(
                            colors = WARMTH_GRADIENT_COLORS,
                            startY = top.y,
                            endY = bottom.y,
                        )
                    } else {
                        null
                    }
                    onDrawBehind {
                        // Halo first, as one layer: overlapping parts must not darken each other.
                        drawContext.canvas.saveLayer(bounds, haloPaint)
                        drawLine(Color.Black, top, bottom, stroke + halo, StrokeCap.Round)
                        drawLine(Color.Black, markStart, markEnd, stroke + halo, StrokeCap.Round)
                        drawContext.canvas.restore()
                        if (gradient != null) {
                            drawLine(gradient, top, bottom, stroke, StrokeCap.Round)
                            drawLine(CameraChromeColors.primaryGlyph, markStart, markEnd, stroke, StrokeCap.Round)
                        } else {
                            val thumb = yOf(position.value, size.height)
                            drawLine(FOCUS_SLIDER_INACTIVE_COLOR, top, bottom, stroke, StrokeCap.Round)
                            drawLine(CameraChromeColors.primaryGlyph, markStart, markEnd, stroke, StrokeCap.Round)
                            drawLine(CameraChromeColors.primaryGlyph, Offset(x, neutral), Offset(x, thumb), stroke, StrokeCap.Round)
                        }
                    }
                },
        )
        Box(
            Modifier
                .offset { IntOffset(0, (yOf(position.value, sliderHeightPx) - thumbRadiusPx).roundToInt()) }
                .size(FOCUS_SLIDER_THUMB_SIZE)
                .border(FOCUS_SLIDER_HALO_WIDTH, FOCUS_SLIDER_HALO, CircleShape)
                .padding(FOCUS_SLIDER_HALO_WIDTH)
                .background(CameraChromeColors.primaryGlyph, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.size(FOCUS_SLIDER_ICON),
            )
        }
    }
}
