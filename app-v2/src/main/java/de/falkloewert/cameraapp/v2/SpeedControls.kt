package de.falkloewert.cameraapp.v2

import android.view.HapticFeedbackConstants
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.camera.TimeLapseLengthMode
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

private val SPEED_GLYPH = 24.dp
private val WHEEL_WIDTH = 300.dp
private val LENGTH_CELL_WIDTH = 84.dp
private val LENGTH_ACTIVE_HEIGHT = 44.dp

private val LENGTH_MODES = listOf(TimeLapseLengthMode.UNLIMITED, TimeLapseLengthMode.FILM, TimeLapseLengthMode.RECORDING)

/**
 * Strength pill in the dock's right context slot (#217): mode glyph and current value, same shape and colors as the
 * Regler button and the night pill. A tap opens the sheet on the speed tile; while recording it only displays.
 */
@Composable
internal fun SpeedPill(pill: SpeedPillState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val value = speedValueLabel(pill.mode, pill.factor)
    val description = stringResource(
        if (pill.mode == ScreenMode.SLOW_MOTION) R.string.speed_pill_slow_motion else R.string.speed_pill_time_lapse,
        value,
    )
    Box(
        modifier = modifier
            .heightIn(min = CameraSpacing.MinTouchTarget)
            .clip(CircleShape)
            .then(if (pill.open) Modifier.clickable(role = Role.Button, onClick = onTap) else Modifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(CameraSpacing.MinTouchTarget)
                .widthIn(min = CameraSpacing.MinTouchTarget)
                .background(scheme.surfaceContainerHighest, CircleShape)
                .padding(horizontal = CameraSpacing.Sm),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(
                CameraSpacing.Xs, Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(if (pill.mode == ScreenMode.SLOW_MOTION) R.drawable.ic_slow_motion else R.drawable.ic_time_lapse),
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(SPEED_GLYPH),
            )
            Text(
                text = value,
                style = CameraTextStyles.zoomStop,
                color = scheme.primary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Speed choice pill above the shutter (#217): slow motion's `1/8× · 1/4×` or time lapse's
 * `Auto · 5× · 10× · 30× · 120×` (plus the active custom fine value). Dragging or pinching morphs the pill into the
 * fine wheel; releasing returns to the pill. In slow motion the rate only changes on release (it rebinds the camera).
 */
@Composable
internal fun SpeedSettingControl(
    mode: ScreenMode,
    choices: List<SpeedChoice>,
    activeFactor: Int,
    enabled: Boolean,
    onSelect: (SpeedChoice) -> Unit,
    onTimeLapseFactor: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val latestChoices by rememberUpdatedState(choices)
    val latestFactor by rememberUpdatedState(activeFactor)
    val select by rememberUpdatedState(onSelect)
    val setFactor by rememberUpdatedState(onTimeLapseFactor)
    val allowed = remember(choices) { choices.mapNotNull { it.factor } }
    var wheel by remember { mutableStateOf(false) }
    var liveFactor by remember { mutableIntStateOf(activeFactor) }
    var gestureStart by remember { mutableIntStateOf(activeFactor) }
    LaunchedEffect(activeFactor, wheel) { if (!wheel) liveFactor = activeFactor }
    val shown = if (wheel) liveFactor else activeFactor
    val gesture = Modifier.wheelDragGesture(
        enabled = enabled && choices.isNotEmpty(),
        onStart = {
            gestureStart = latestFactor
            liveFactor = latestFactor
            wheel = true
        },
        onChange = { dragDp, zoom ->
            val raw = TimeLapseScale.afterGesture(gestureStart, dragDp, zoom)
            val next = if (mode == ScreenMode.SLOW_MOTION) SlowMotionScale.snap(raw, allowed) ?: liveFactor else raw
            if (next != liveFactor) {
                val old = liveFactor
                liveFactor = next
                if (mode == ScreenMode.TIME_LAPSE) {
                    val crossed = if (next > old) {
                        TimeLapseScale.MARKS.any { it > old && it <= next }
                    } else {
                        TimeLapseScale.MARKS.any { it >= next && it < old }
                    }
                    if (crossed) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    setFactor(next)
                } else {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
        },
        onEnd = {
            if (mode == ScreenMode.SLOW_MOTION) {
                val choice = latestChoices.firstOrNull { it.factor == liveFactor }
                if (choice != null && choice.factor != latestFactor) select(choice)
            }
            wheel = false
        },
    )
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (wheel) {
            ValueBadge(speedValueLabel(mode, shown))
            Spacer(Modifier.height(CameraSpacing.Sm))
        }
        // Fixed wheel width so the pointer coordinates do not jump when the pill morphs into the wider wheel.
        Box(gesture.width(WHEEL_WIDTH).height(CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
            Crossfade(targetState = wheel, animationSpec = tween(120), label = "speedMorph") { isWheel ->
                if (isWheel) {
                    val marks = if (mode == ScreenMode.SLOW_MOTION) {
                        allowed.distinct().sortedDescending().map { f ->
                            TimeLapseScale.markOffsetDp(f, shown) to speedValueLabel(mode, f)
                        }
                    } else {
                        TimeLapseScale.MARKS.map { m ->
                            TimeLapseScale.markOffsetDp(m, shown) to speedValueLabel(mode, m)
                        }
                    }
                    FineWheel(
                        marks = marks,
                        description = stringResource(R.string.speed_wheel_description, speedValueLabel(mode, shown)),
                    )
                } else {
                    SpeedChoicePill(mode, choices, enabled, select)
                }
            }
        }
    }
}

@Composable
private fun SpeedChoicePill(
    mode: ScreenMode,
    choices: List<SpeedChoice>,
    enabled: Boolean,
    onSelect: (SpeedChoice) -> Unit,
) {
    if (choices.isEmpty()) return
    val colors = CameraChromeColors
    Row(
        modifier = Modifier
            .width(CameraUiMetrics.ZoomCellSize * choices.size)
            .height(CameraUiMetrics.ZoomPillHeight)
            .clip(CircleShape)
            .background(colors.overlayContainer)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        choices.forEach { choice ->
            val label = if (choice.auto) stringResource(R.string.speed_auto) else speedValueLabel(mode, choice.factor ?: 1)
            val description = when {
                choice.auto -> stringResource(R.string.speed_choice_auto)
                mode == ScreenMode.SLOW_MOTION -> stringResource(R.string.speed_choice_slow_motion, choice.factor ?: 1)
                else -> stringResource(R.string.speed_choice_factor, choice.factor ?: 1)
            }
            val tag = "${Control.SPEED_SETTING.name}_${if (choice.auto) "AUTO" else choice.factor}"
            Box(
                modifier = Modifier
                    .size(CameraUiMetrics.ZoomCellSize)
                    .testTag(tag)
                    .selectable(
                        selected = choice.active,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(choice) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                if (choice.active) {
                    Box(Modifier.size(CameraUiMetrics.ZoomActiveCircleDiameter).background(colors.cameraAccent, CircleShape))
                }
                Text(
                    text = label,
                    style = CameraTextStyles.zoomStop,
                    color = if (choice.active) colors.cameraOnAccent else colors.primaryGlyph,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Length option of the time-lapse sheet (#219): `Unendlich · Film · Aufnahme` with the live conversion above it.
 * With Film or Recording selected, dragging or pinching morphs the pill into the duration fine wheel; dragging on
 * Unendlich does nothing.
 */
@Composable
internal fun LengthSettingControl(
    length: TimeLapseLengthState,
    enabled: Boolean,
    onMode: (TimeLapseLengthMode) -> Unit,
    onDuration: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val latestLength by rememberUpdatedState(length)
    val setMode by rememberUpdatedState(onMode)
    val setDuration by rememberUpdatedState(onDuration)
    val mode = length.mode
    val activeDuration = when (mode) {
        TimeLapseLengthMode.FILM -> length.filmMs
        TimeLapseLengthMode.RECORDING -> length.recordingMs
        TimeLapseLengthMode.UNLIMITED -> 0L
    }
    var wheel by remember { mutableStateOf(false) }
    var liveDuration by remember { mutableLongStateOf(activeDuration) }
    var gestureStart by remember { mutableLongStateOf(activeDuration) }
    LaunchedEffect(activeDuration, mode, wheel) { if (!wheel) liveDuration = activeDuration }
    val shownDuration = if (wheel) liveDuration else activeDuration
    val factor = length.factor.coerceAtLeast(1)
    val info = when (mode) {
        TimeLapseLengthMode.FILM -> stringResource(
            R.string.length_info_film,
            formatDurationMs(shownDuration),
            formatDurationMs(shownDuration * factor),
        )
        TimeLapseLengthMode.RECORDING -> stringResource(
            R.string.length_info_recording,
            formatDurationMs(shownDuration),
            formatDurationMs(shownDuration / factor),
        )
        TimeLapseLengthMode.UNLIMITED -> null
    }
    val gesture = Modifier.wheelDragGesture(
        enabled = enabled && !length.locked && mode != TimeLapseLengthMode.UNLIMITED,
        onStart = {
            val current = latestLength
            val base = when (current.mode) {
                TimeLapseLengthMode.FILM -> current.filmMs
                TimeLapseLengthMode.RECORDING -> current.recordingMs
                TimeLapseLengthMode.UNLIMITED -> 0L
            }
            gestureStart = base
            liveDuration = base
            wheel = true
        },
        onChange = { dragDp, zoom ->
            val current = latestLength
            if (current.mode != TimeLapseLengthMode.UNLIMITED && !current.locked) {
                val next = LengthScale.afterGesture(gestureStart, dragDp, zoom, current.mode)
                if (next != liveDuration) {
                    val old = liveDuration
                    liveDuration = next
                    val marks = LengthScale.marksMs(current.mode)
                    val crossed = if (next > old) marks.any { it > old && it <= next } else marks.any { it >= next && it < old }
                    if (crossed) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    setDuration(next)
                }
            }
        },
        onEnd = {
            if (latestLength.mode != TimeLapseLengthMode.UNLIMITED) setDuration(liveDuration)
            wheel = false
        },
    )
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (info != null) {
            Text(
                text = info,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(overlayContainer())
                    .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs)
                    .testTag("${Control.LENGTH_SETTING.name}_INFO"),
                style = CameraTextStyles.zoomStop,
                color = CameraChromeColors.primaryGlyph,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.height(CameraSpacing.Sm))
        }
        Box(gesture.width(WHEEL_WIDTH).height(CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
            Crossfade(targetState = wheel, animationSpec = tween(120), label = "lengthMorph") { isWheel ->
                if (isWheel && mode != TimeLapseLengthMode.UNLIMITED) {
                    val marks = LengthScale.marksMs(mode).map { m ->
                        LengthScale.markOffsetDp(m, shownDuration, mode) to formatDurationMs(m)
                    }
                    FineWheel(
                        marks = marks,
                        description = stringResource(R.string.length_wheel_description, formatDurationMs(shownDuration)),
                    )
                } else {
                    LengthChoicePill(mode, enabled && !length.locked, setMode)
                }
            }
        }
    }
}

@Composable
private fun LengthChoicePill(mode: TimeLapseLengthMode, enabled: Boolean, onMode: (TimeLapseLengthMode) -> Unit) {
    val colors = CameraChromeColors
    Row(
        modifier = Modifier
            .width(LENGTH_CELL_WIDTH * LENGTH_MODES.size)
            .height(CameraSpacing.MinTouchTarget)
            .clip(CircleShape)
            .background(colors.overlayContainer)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LENGTH_MODES.forEach { option ->
            val active = option == mode
            val label = stringResource(lengthModeRes(option))
            Box(
                modifier = Modifier
                    .size(LENGTH_CELL_WIDTH, CameraSpacing.MinTouchTarget)
                    .testTag("${Control.LENGTH_SETTING.name}_${option.name}")
                    .selectable(
                        selected = active,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onMode(option) },
                    )
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                if (active) {
                    Box(
                        Modifier
                            .width(LENGTH_CELL_WIDTH - 4.dp)
                            .height(LENGTH_ACTIVE_HEIGHT)
                            .background(colors.cameraAccent, CircleShape),
                    )
                }
                Text(
                    text = label,
                    style = CameraTextStyles.zoomStop,
                    color = if (active) colors.cameraOnAccent else colors.primaryGlyph,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun ValueBadge(text: String) {
    Box(
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .background(overlayContainer()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs),
            style = MaterialTheme.typography.labelLarge,
            color = CameraChromeColors.primaryGlyph,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** The 300×48 dp fine wheel: marks with their log offsets in dp, fixed centre pointer (design §6.3 look, #217/#219). */
@Composable
private fun FineWheel(marks: List<Pair<Float, String>>, description: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val ink = CameraChromeColors.primaryGlyph
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        color = ink.copy(alpha = 0.6f),
    )
    Box(
        modifier = modifier
            .width(WHEEL_WIDTH)
            .height(CameraSpacing.MinTouchTarget)
            .clip(CircleShape)
            .background(overlayContainer())
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val midY = size.height / 2f
            val tickHalf = 7.dp.toPx()
            val labelTop = 5.dp.toPx()
            for ((offsetDp, label) in marks) {
                val x = center.x + offsetDp.dp.toPx()
                if (x < -40.dp.toPx() || x > size.width + 40.dp.toPx()) continue
                drawLine(ink, Offset(x, midY - tickHalf), Offset(x, midY + tickHalf), strokeWidth = 1.5.dp.toPx())
                val layout = measurer.measure(text = label, style = labelStyle, maxLines = 1, softWrap = false)
                drawText(layout, topLeft = Offset(x - layout.size.width / 2f, labelTop))
            }
            val pointerHalf = 9.dp.toPx()
            drawLine(
                ink.copy(alpha = 0.25f), Offset(center.x, midY - pointerHalf), Offset(center.x, midY + pointerHalf),
                strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round,
            )
            drawLine(
                ink, Offset(center.x, midY - pointerHalf), Offset(center.x, midY + pointerHalf),
                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun speedValueLabel(mode: ScreenMode, factor: Int): String =
    if (mode == ScreenMode.SLOW_MOTION) stringResource(R.string.speed_slow_motion_short, factor)
    else stringResource(R.string.speed_factor_short, factor)

@StringRes
private fun lengthModeRes(mode: TimeLapseLengthMode): Int = when (mode) {
    TimeLapseLengthMode.UNLIMITED -> R.string.length_unlimited
    TimeLapseLengthMode.FILM -> R.string.length_film
    TimeLapseLengthMode.RECORDING -> R.string.length_recording
}

/**
 * Detects a horizontal drag or pinch (cumulative drag dp from the down point and pinch ratio), consuming only after
 * the touch slop or a second finger so plain taps still reach the pill's cells.
 */
@Composable
private fun Modifier.wheelDragGesture(
    enabled: Boolean,
    onStart: () -> Unit,
    onChange: (dragDp: Float, zoom: Float) -> Unit,
    onEnd: () -> Unit,
): Modifier {
    val start by rememberUpdatedState(onStart)
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    return pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var active = false
            var centroid0 = down.position
            var pinchSpan0 = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    if (active) end()
                    break
                }
                val centroid = Offset(
                    pressed.sumOf { it.position.x.toDouble() }.toFloat() / pressed.size,
                    pressed.sumOf { it.position.y.toDouble() }.toFloat() / pressed.size,
                )
                val span = if (pressed.size >= 2) (pressed[0].position - pressed[1].position).getDistance() else 0f
                if (!active) {
                    val moved = pressed.any { (it.position - down.position).getDistance() >= viewConfiguration.touchSlop }
                    if (moved || pressed.size >= 2) {
                        active = true
                        centroid0 = centroid
                        pinchSpan0 = span
                        start()
                    }
                }
                if (active) {
                    val zoom = if (pressed.size >= 2 && pinchSpan0 > 0f) (span / pinchSpan0).coerceIn(0.1f, 10f) else 1f
                    change((centroid.x - centroid0.x) / density, zoom)
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }
}
