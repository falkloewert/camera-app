package de.falkloewert.cameraapp.feature.gallery

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.RepeatButton
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors

/**
 * Video timeline block above the gallery viewer's action row:
 * - Time row (LTR, flexible height for large fonts): current position on the left (hundredths while scrubbing or after
 *   frame stepping), vertical scrub gear pill ("Slow" / "Fine") in the center, duration on the right.
 * - Control row: `‹` (previous frame) · Material 3 [VideoScrubber] · `›` (next frame).
 */
@Composable
internal fun VideoControls(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    alignWithRange: Boolean = false,
    preciseTime: Boolean,
    gear: ScrubGear,
    canStepBack: Boolean,
    canStepForward: Boolean,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
    onGearChange: (ScrubGear) -> Unit,
    onTalkBackSeek: (Long) -> Unit,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onStepHoldStart: () -> Unit,
    onStepHoldEnd: () -> Unit,
) {
    // Video time always runs left-to-right, and ‹ / › mean back / forward regardless of locale RTL.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 20.dp).padding(horizontal = 16.dp)) {
                Text(
                    if (preciseTime) preciseDurationText(positionMs) else durationText(positionMs),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = CameraChromeColors.primaryGlyph,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                FadeAway(gear.takeIf { it != ScrubGear.NORMAL }, Modifier.align(Alignment.Center)) { shown ->
                    val label = stringResource(if (shown == ScrubGear.FINE) R.string.gallery_scrub_fine else R.string.gallery_scrub_slow)
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = CameraChromeColors.primaryGlyph,
                        modifier = Modifier
                            .background(CameraChromeColors.overlayContainer, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    durationText(durationMs),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = CameraChromeColors.primaryGlyph,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            val rowPad = if (alignWithRange) 16.dp else 4.dp
            val sliderPad = if (alignWithRange) 12.dp else 4.dp
            Row(Modifier.fillMaxWidth().padding(horizontal = rowPad), verticalAlignment = Alignment.CenterVertically) {
                RepeatButton(
                    icon = R.drawable.ic_gallery_frame_back,
                    description = stringResource(R.string.gallery_frame_back),
                    enabled = enabled && canStepBack,
                    tint = CameraChromeColors.primaryGlyph,
                    startDelayMs = STEP_HOLD_START_MS,
                    initialRepeatMs = STEP_HOLD_INITIAL_MS,
                    minRepeatMs = STEP_HOLD_MIN_MS,
                    onRepeatStart = onStepHoldStart,
                    onRepeatEnd = onStepHoldEnd,
                    onStep = onStepBack,
                )
                VideoScrubber(
                    uri = uri,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    enabled = enabled,
                    onScrubStart = onScrubStart,
                    onScrubTo = onScrubTo,
                    onScrubEnd = onScrubEnd,
                    onDragChange = onDragChange,
                    onGearChange = onGearChange,
                    onTalkBackSeek = onTalkBackSeek,
                    modifier = Modifier.weight(1f).padding(horizontal = sliderPad),
                )
                RepeatButton(
                    icon = R.drawable.ic_gallery_frame_next,
                    description = stringResource(R.string.gallery_frame_next),
                    enabled = enabled && canStepForward,
                    tint = CameraChromeColors.primaryGlyph,
                    startDelayMs = STEP_HOLD_START_MS,
                    initialRepeatMs = STEP_HOLD_INITIAL_MS,
                    minRepeatMs = STEP_HOLD_MIN_MS,
                    onRepeatStart = onStepHoldStart,
                    onRepeatEnd = onStepHoldEnd,
                    onStep = onStepForward,
                )
            }
        }
    }
}

/**
 * Material 3 [Slider] visuals paired with [ScrubSession] gestures: slow dragging on the bar smoothly increases
 * precision, lifting the finger vertically locks into Slow / Fine gears with `CLOCK_TICK` haptics.
 */
@Composable
private fun VideoScrubber(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
    onGearChange: (ScrubGear) -> Unit,
    onTalkBackSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val label = stringResource(R.string.gallery_position)
    val safeDuration = durationMs.coerceAtLeast(1L)
    val clampedPosition = positionMs.coerceIn(0L, safeDuration)
    val spokenPosition = durationText(clampedPosition)

    val currentPosition by rememberUpdatedState(clampedPosition)
    val currentDuration by rememberUpdatedState(durationMs)
    val scrubStart by rememberUpdatedState(onScrubStart)
    val scrubTo by rememberUpdatedState(onScrubTo)
    val scrubEnd by rememberUpdatedState(onScrubEnd)
    val dragChange by rememberUpdatedState(onDragChange)
    val gearChange by rememberUpdatedState(onGearChange)
    val talkBackSeek by rememberUpdatedState(onTalkBackSeek)

    var widthPx by remember { mutableIntStateOf(0) }
    Box(modifier.height(48.dp).onSizeChanged { widthPx = it.width }) {
        Slider(
            value = clampedPosition.toFloat(),
            onValueChange = {},
            valueRange = 0f..safeDuration.toFloat(),
            enabled = enabled,
            interactionSource = interactionSource,
            modifier = Modifier.fillMaxWidth().align(Alignment.Center).clearAndSetSemantics {},
        )
        Box(
            Modifier
                .matchParentSize()
                .semantics {
                    contentDescription = label
                    // Whole seconds only so TalkBack is not flooded while playing.
                    stateDescription = spokenPosition
                    progressBarRangeInfo = ProgressBarRangeInfo(clampedPosition.toFloat(), 0f..safeDuration.toFloat())
                    if (enabled && durationMs > 0L) {
                        setProgress { target ->
                            talkBackSeek(target.toLong().coerceIn(0L, durationMs))
                            true
                        }
                    }
                }
                .pointerInput(uri, widthPx, enabled) {
                    if (!enabled || widthPx <= 0) return@pointerInput
                    val insetPx = with(density) { TRACK_INSET.toPx() }
                    val trackWidthPx = (widthPx - 2f * insetPx).coerceAtLeast(1f)
                    val trackWidthDp = trackWidthPx / density.density
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val sessionDuration = currentDuration
                        if (sessionDuration <= 0L) return@awaitEachGesture
                        down.consume()

                        val session = ScrubSession(
                            durationMs = sessionDuration,
                            trackWidthDp = trackWidthDp,
                            startPositionMs = currentPosition,
                            downXDp = (down.position.x - insetPx) / density.density,
                            anchorYDp = down.position.y / density.density,
                        )
                        var scrubStarted = false
                        var dragging = false
                        var dragInteraction: DragInteraction.Start? = null
                        var prevX = down.position.x
                        var prevTimeMs = down.uptimeMillis
                        val slop = viewConfiguration.touchSlop

                        try {
                            if (session.jumpedOnDown) {
                                scrubStart()
                                scrubStarted = true
                                scrubTo(session.positionMs)
                            }
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                                if (!dragging && (change.position - down.position).getDistance() > slop) {
                                    dragging = true
                                    if (!scrubStarted) {
                                        scrubStart()
                                        scrubStarted = true
                                    }
                                    dragChange(true)
                                    dragInteraction = DragInteraction.Start().also { interactionSource.tryEmit(it) }
                                }
                                if (dragging) {
                                    val dxDp = (change.position.x - prevX) / density.density
                                    val dtMs = (change.uptimeMillis - prevTimeMs).coerceAtLeast(0L)
                                    val result = session.move(
                                        fingerXDp = (change.position.x - insetPx) / density.density,
                                        fingerYDp = change.position.y / density.density,
                                        dxDp = dxDp,
                                        dtMs = dtMs,
                                    )
                                    if (result.gearChanged) {
                                        gearChange(result.gear)
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    scrubTo(result.positionMs)
                                    prevX = change.position.x
                                    prevTimeMs = change.uptimeMillis
                                }
                            }
                        } finally {
                            dragInteraction?.let { interactionSource.tryEmit(DragInteraction.Stop(it)) }
                            if (dragging) dragChange(false)
                            gearChange(ScrubGear.NORMAL)
                            if (scrubStarted) scrubEnd()
                        }
                    }
                },
        )
    }
}

private val TRACK_INSET = 10.dp
private const val STEP_HOLD_START_MS = 350L
private const val STEP_HOLD_INITIAL_MS = 180L
private const val STEP_HOLD_MIN_MS = 80L
