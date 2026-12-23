package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class TempoKind { SLOW, NORMAL, FAST }

internal fun tempoKind(rate: Double): TempoKind = when {
    rate < 1.0 - FilmchenEdit.RATE_TOLERANCE -> TempoKind.SLOW
    rate > 1.0 + FilmchenEdit.RATE_TOLERANCE -> TempoKind.FAST
    else -> TempoKind.NORMAL
}

/**
 * Position of [rate] on the scale in tick units: a value from [FilmchenEdit.RATES] sits on its tick, any other
 * value (e.g. the old 1/3x) between its two neighbours by value. Only places the needle; the shown value stays exact.
 */
internal fun tempoPosition(rate: Double): Double {
    val values = FilmchenEdit.RATES
    val exact = values.indexOfFirst { abs(it - rate) < FilmchenEdit.RATE_TOLERANCE }
    if (exact >= 0) return exact.toDouble()
    if (rate <= values.first()) return 0.0
    if (rate >= values.last()) return values.lastIndex.toDouble()
    val high = values.indexOfFirst { it > rate }
    val low = high - 1
    return low + (rate - values[low]) / (values[high] - values[low])
}

internal fun tempoNearest(position: Double): Int =
    position.roundToInt().coerceIn(0, FilmchenEdit.RATES.lastIndex)

private val TICK_SPACING = 44.dp

/** Of the row that takes the tools' place: tempo and stabilize. */
internal val TOOL_BAR_HEIGHT = 84.dp

private const val FLING_PROJECTION_S = 0.15f
private const val FLING_MIN_TICKS_PER_S = 1.5f

/**
 * The tempo scale (#158, "Skala"): the ruler with a fixed needle, the value above it. Swiping snaps on release, each
 * crossed value vibrates, each value is tappable (a tap anywhere on the ruler picks the tick under the finger); the
 * left button goes back to the tools, the right one resets to 1x. [onRate] is called only when the scale has settled,
 * never while dragging. A value not on the scale (old 1/3x) is shown exactly until the user touches the scale.
 */
@Composable
internal fun TempoScale(
    rate: Double,
    onRate: (Double) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnRate by rememberUpdatedState(onRate)
    val stepPx = with(density) { TICK_SPACING.toPx() }
    val startPosition = remember { tempoPosition(rate).toFloat() }
    var index by remember { mutableFloatStateOf(startPosition) }
    // Until the user touches the scale the exact clip rate is shown (old 1/3x shows 0.33x, not a neighbour).
    var shownRate by remember { mutableStateOf(rate) }
    var lastTick by remember { mutableIntStateOf(tempoNearest(startPosition.toDouble())) }
    var settle by remember { mutableStateOf<Job?>(null) }
    var pendingTarget by remember { mutableStateOf<Int?>(null) }
    var active by remember { mutableStateOf(false) }

    // A reload from outside (another editor saved over it) shows its new rate, unless the user is on the scale now.
    LaunchedEffect(rate) {
        if (!active && settle == null && abs(rate - shownRate) > FilmchenEdit.RATE_TOLERANCE) {
            val position = tempoPosition(rate).toFloat()
            index = position
            shownRate = rate
            lastTick = tempoNearest(position.toDouble())
        }
    }

    fun showTick(tick: Int) {
        if (tick != lastTick) {
            lastTick = tick
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        if (shownRate != FilmchenEdit.RATES[tick]) shownRate = FilmchenEdit.RATES[tick]
    }

    fun settleTo(target: Int) {
        settle?.cancel()
        val goal = target.coerceIn(0, FilmchenEdit.RATES.lastIndex)
        pendingTarget = goal
        active = true
        settle = scope.launch {
            val start = index
            if (abs(start - goal) > 1e-4f) {
                animate(
                    initialValue = start,
                    targetValue = goal.toFloat(),
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) { value, _ ->
                    index = value
                    showTick(tempoNearest(value.toDouble()))
                }
            }
            index = goal.toFloat()
            showTick(goal)
            pendingTarget = null
            active = false
            currentOnRate(FilmchenEdit.RATES[goal])
        }
    }

    val backLabel = stringResource(R.string.filmchen_editor_tempo_back)
    val resetLabel = stringResource(R.string.filmchen_editor_tempo_reset)
    val kindLabel = when (tempoKind(shownRate)) {
        TempoKind.SLOW -> stringResource(R.string.filmchen_editor_tempo_slow)
        TempoKind.NORMAL -> stringResource(R.string.filmchen_editor_tempo_normal)
        TempoKind.FAST -> stringResource(R.string.filmchen_editor_tempo_fast)
    }
    val currentTick = FilmchenEdit.RATES.indexOfFirst { abs(it - shownRate) < FilmchenEdit.RATE_TOLERANCE }

    Row(
        modifier
            .fillMaxWidth()
            .height(TOOL_BAR_HEIGHT)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                // A settle still running was already released by the user: its value stands before the scale closes.
                settle?.cancel()
                pendingTarget?.let { currentOnRate(FilmchenEdit.RATES[it]) }
                pendingTarget = null
                active = false
                onBack()
            },
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = backLabel)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
                Text(
                    FilmchenEdit.rateText(shownRate),
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    kindLabel,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
                    .pointerInput(stepPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            settle?.cancel()
                            active = true
                            val samples = ArrayDeque<Pair<Long, Float>>()
                            samples.addLast(down.uptimeMillis to down.position.x)
                            var dragging = false
                            var lastX = down.position.x
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    // The pointer vanished (gesture cancelled): settle where it is.
                                    settleTo(tempoNearest(index.toDouble()))
                                    break
                                }
                                samples.addLast(change.uptimeMillis to change.position.x)
                                while (samples.size > 6) samples.removeFirst()
                                if (!change.pressed) {
                                    if (dragging) {
                                        val first = samples.first()
                                        val last = samples.last()
                                        val dt = (last.first - first.first).coerceAtLeast(1L)
                                        val velocityTicks = -(last.second - first.second) * 1000f / dt / stepPx
                                        val travel = if (abs(velocityTicks) > FLING_MIN_TICKS_PER_S) velocityTicks * FLING_PROJECTION_S else 0f
                                        settleTo(tempoNearest((index + travel).toDouble()))
                                    } else {
                                        // A tap anywhere on the ruler picks the tick under the finger (both ends clamp).
                                        val centerX = size.width / 2f
                                        settleTo(tempoNearest((index + (change.position.x - centerX) / stepPx).toDouble()))
                                    }
                                    break
                                }
                                val dx = change.position.x - lastX
                                lastX = change.position.x
                                if (!dragging && abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) {
                                    dragging = true
                                    showTick(tempoNearest(index.toDouble()))
                                }
                                if (dragging) {
                                    change.consume()
                                    val next = (index - dx / stepPx).coerceIn(0f, FilmchenEdit.RATES.lastIndex.toFloat())
                                    index = next
                                    showTick(tempoNearest(next.toDouble()))
                                }
                            }
                        }
                    },
            ) {
                val widthPx = with(density) { maxWidth.toPx() }
                val centerX = widthPx / 2f
                val tickWidthPx = with(density) { TICK_SPACING.toPx() }
                Box(Modifier.fillMaxSize()) {
                    for ((i, value) in FilmchenEdit.RATES.withIndex()) {
                        val isCurrent = i == currentTick
                        Box(
                            Modifier
                                .offset { IntOffset((centerX + (i - index) * tickWidthPx - tickWidthPx / 2f).roundToInt(), 0) }
                                .width(TICK_SPACING)
                                .fillMaxHeight()
                                .selectable(selected = isCurrent, role = Role.RadioButton, onClick = { settleTo(i) })
                                .semantics { contentDescription = FilmchenEdit.rateText(value) },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Column(
                                Modifier.padding(bottom = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier
                                        .width(2.dp)
                                        .height(if (value == 1.0) 22.dp else 16.dp)
                                        .background(
                                            if (value == 1.0) Color.White else MaterialTheme.colorScheme.outline,
                                            RoundedCornerShape(1.dp),
                                        ),
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    FilmchenEdit.rateText(value).removeSuffix("x"),
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    color = if (isCurrent) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 20.dp)
                            .width(3.dp)
                            .height(30.dp)
                            .background(Color.White, RoundedCornerShape(1.5.dp)),
                    )
                }
            }
        }
        IconButton(
            onClick = { settleTo(FilmchenEdit.RATES.indexOf(1.0)) },
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Icon(painterResource(R.drawable.ic_replay), contentDescription = resetLabel)
        }
    }
}
