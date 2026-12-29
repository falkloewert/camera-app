package de.falkloewert.cameraapp.feature.gallery

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.RepeatButton
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

/** Frozen snapshot passed to [FadeAway] so the filmstrip holds its final frame while fading out. */
private data class FloatingStripState(
    val positionMs: Long,
    val durationMs: Long,
    val fineVisibleMs: Double,
)

/**
 * Video timeline block above the gallery viewer's action row:
 * - Time row (LTR, flexible height for large fonts): position left, total duration right (both show hundredths while
 *   scrubbing or after frame steps so the end never looks reached early).
 * - Control row: `‹` (previous frame) · genuine Material 3 [Slider] with fine-scrub gestures · `›` (next frame).
 * - Zero-height floating [FloatingFilmstrip] above the time row that fades in only when dwelling / scrubbing slowly,
 *   keeping the global slider visible underneath and never shifting the bottom bar or snackbar.
 */
@Composable
internal fun VideoControls(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    alignWithRange: Boolean,
    preciseTime: Boolean,
    canStepBack: Boolean,
    canStepForward: Boolean,
    stripCache: FilmstripCache,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
    onStripOpenChange: (Boolean) -> Unit,
    onTalkBackSeek: (Long) -> Unit,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onStepHoldStart: () -> Unit,
    onStepHoldEnd: () -> Unit,
) {
    val density = LocalDensity.current
    var stripHeld by remember(uri) { mutableStateOf(false) }
    var stepHeld by remember(uri) { mutableStateOf(false) }
    var stripOpen by remember(uri) { mutableStateOf(false) }
    var preloadPosMs by remember(uri) { mutableLongStateOf(-1L) }
    var containerWidthPx by remember { mutableIntStateOf(0) }

    val stripWidthDp = run {
        val availDp = (containerWidthPx / density.density) - 32f
        availDp.coerceIn(120f, MAX_STRIP_WIDTH_DP)
    }
    val fineVisibleMs = if (durationMs < FineScrubSession.MIN_STRIP_DURATION_MS) durationMs.toDouble()
    else min(durationMs / FineScrubSession.MIN_ZOOM_FACTOR, FineScrubSession.MAX_FINE_WINDOW_MS)
    val stripHeightPx = with(density) { STRIP_HEIGHT.toPx() }.roundToInt().coerceAtLeast(1)
    val tilesPerStrip = (stripWidthDp / STRIP_HEIGHT.value).coerceAtLeast(1f)
    val tileDurationMs = if (fineVisibleMs > 0.0) (fineVisibleMs / tilesPerStrip).roundToLong().coerceAtLeast(100L) else 0L

    // Pre-decode keyframes once dwell reaches 120 ms (before the strip opens at 380 ms), then upgrade visible tiles
    // from the center outward once the strip is open and still.
    val activeCenterMs = when {
        stripOpen -> positionMs
        preloadPosMs >= 0L -> preloadPosMs
        else -> -1L
    }
    val centerTile = if (activeCenterMs >= 0L && tileDurationMs > 0L) (activeCenterMs / tileDurationMs).toInt() else -1
    LaunchedEffect(uri, stripOpen, centerTile, tileDurationMs, durationMs) {
        if (activeCenterMs < 0L || tileDurationMs <= 0L || durationMs <= 0L) return@LaunchedEffect
        stripCache.bind(uri, tileDurationMs)
        val half = ceil(tilesPerStrip / 2.0).toInt() + 1
        val maxTile = ((durationMs - 1L).coerceAtLeast(0L) / tileDurationMs).toInt()
        val from = (centerTile - half).coerceAtLeast(0)
        val to = (centerTile + half).coerceAtMost(maxTile)
        val ordered = (from..to).sortedBy { abs(it - centerTile) }
        for (k in ordered) {
            val t = ((k + 0.5) * tileDurationMs).roundToLong().coerceIn(0L, durationMs)
            stripCache.load(uri, tileDurationMs, k, t, stripHeightPx, precise = false)
        }
        if (stripOpen) {
            // Brief settle so rapid gliding inside the strip does not queue exact decodes mid-motion.
            delay(EXACT_SETTLE_MS)
            for (k in ordered) {
                val t = ((k + 0.5) * tileDurationMs).roundToLong().coerceIn(0L, durationMs)
                stripCache.load(uri, tileDurationMs, k, t, stripHeightPx, precise = true)
            }
        }
    }

    // Video time always runs left-to-right, and ‹ / › mean back / forward regardless of locale RTL.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().onSizeChanged { containerWidthPx = it.width }) {
            // Zero-height overlay directly above the time row: never changes bottom-bar height or shifts the snackbar.
            val gapPx = with(density) { STRIP_GAP.roundToPx() }
            val floatingState = if (stripOpen && durationMs >= FineScrubSession.MIN_STRIP_DURATION_MS) {
                FloatingStripState(positionMs, durationMs, fineVisibleMs)
            } else {
                null
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(constraints.maxWidth, 0) {
                            placeable.placeRelative((constraints.maxWidth - placeable.width) / 2, -placeable.height - gapPx)
                        }
                    },
            ) {
                FadeAway(floatingState) { shown ->
                    FloatingFilmstrip(
                        uri = uri,
                        positionMs = shown.positionMs,
                        durationMs = shown.durationMs,
                        fineVisibleMs = shown.fineVisibleMs,
                        tileDurationMs = tileDurationMs,
                        stripCache = stripCache,
                        modifier = Modifier
                            .widthIn(max = MAX_STRIP_WIDTH_DP.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                }
            }

            Box(Modifier.fillMaxWidth().heightIn(min = 20.dp).padding(horizontal = 16.dp)) {
                Text(
                    if (preciseTime) preciseDurationText(positionMs) else durationText(positionMs),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = CameraChromeColors.primaryGlyph,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    if (preciseTime) preciseDurationText(durationMs) else durationText(durationMs),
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
                    enabled = enabled && canStepBack && !stripHeld,
                    tint = CameraChromeColors.primaryGlyph,
                    startDelayMs = STEP_HOLD_START_MS,
                    initialRepeatMs = STEP_HOLD_INITIAL_MS,
                    minRepeatMs = STEP_HOLD_MIN_MS,
                    onRepeatStart = {
                        stepHeld = true
                        onStepHoldStart()
                    },
                    onRepeatEnd = {
                        stepHeld = false
                        onStepHoldEnd()
                    },
                    onStep = onStepBack,
                )
                FineSlider(
                    uri = uri,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    stripWidthDp = stripWidthDp,
                    enabled = enabled && !stepHeld,
                    onStripHeldChange = { stripHeld = it },
                    onStripOpenChange = { open ->
                        stripOpen = open
                        onStripOpenChange(open)
                    },
                    onPreloadAt = { preloadPosMs = it },
                    onScrubStart = onScrubStart,
                    onScrubTo = onScrubTo,
                    onScrubEnd = onScrubEnd,
                    onDragChange = onDragChange,
                    onTalkBackSeek = onTalkBackSeek,
                    modifier = Modifier.weight(1f).padding(horizontal = sliderPad),
                )
                RepeatButton(
                    icon = R.drawable.ic_gallery_frame_next,
                    description = stringResource(R.string.gallery_frame_next),
                    enabled = enabled && canStepForward && !stripHeld,
                    tint = CameraChromeColors.primaryGlyph,
                    startDelayMs = STEP_HOLD_START_MS,
                    initialRepeatMs = STEP_HOLD_INITIAL_MS,
                    minRepeatMs = STEP_HOLD_MIN_MS,
                    onRepeatStart = {
                        stepHeld = true
                        onStepHoldStart()
                    },
                    onRepeatEnd = {
                        stepHeld = false
                        onStepHoldEnd()
                    },
                    onStep = onStepForward,
                )
            }
        }
    }
}

/**
 * Genuine Material 3 [Slider] visuals paired with [FineScrubSession] gestures inside one `awaitEachGesture` loop
 * (no separate animation frame loop needed; `withTimeoutOrNull(16 ms)` handles dwell and past-edge auto-scroll).
 */
@Composable
private fun FineSlider(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    stripWidthDp: Float,
    enabled: Boolean,
    onStripHeldChange: (Boolean) -> Unit,
    onStripOpenChange: (Boolean) -> Unit,
    onPreloadAt: (Long) -> Unit,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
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
    val currentStripWidthDp by rememberUpdatedState(stripWidthDp)
    val heldChange by rememberUpdatedState(onStripHeldChange)
    val openChange by rememberUpdatedState(onStripOpenChange)
    val preloadAt by rememberUpdatedState(onPreloadAt)
    val scrubStart by rememberUpdatedState(onScrubStart)
    val scrubTo by rememberUpdatedState(onScrubTo)
    val scrubEnd by rememberUpdatedState(onScrubEnd)
    val dragChange by rememberUpdatedState(onDragChange)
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
                    // Material 3 1.4.0 slider handle is 4 dp wide => center sits 2 dp inside track ends.
                    val insetPx = with(density) { SLIDER_TRACK_INSET.toPx() }
                    val trackWidthPx = (widthPx - 2f * insetPx).coerceAtLeast(1f)
                    val trackWidthDp = trackWidthPx / density.density
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val sessionDuration = currentDuration
                        if (sessionDuration <= 0L) return@awaitEachGesture
                        down.consume()

                        val session = FineScrubSession(
                            durationMs = sessionDuration,
                            sliderWidthDp = trackWidthDp,
                            stripWidthDp = currentStripWidthDp,
                            startPositionMs = currentPosition,
                            downXDp = (down.position.x - insetPx) / density.density,
                            startTimeMs = down.uptimeMillis,
                        )
                        var scrubStarted = false
                        var dragging = false
                        var dragInteraction: DragInteraction.Start? = null
                        val slop = viewConfiguration.touchSlop
                        heldChange(true)

                        try {
                            if (session.jumpedOnDown) {
                                scrubStarted = true
                                scrubStart()
                                scrubTo(session.positionMs)
                            }
                            while (true) {
                                val event = withTimeoutOrNull(TICK_MS) { awaitPointerEvent() }
                                if (event == null) {
                                    val step = session.tick(android.os.SystemClock.uptimeMillis(), currentPosition)
                                    if (step.preloadDue) preloadAt(step.positionMs)
                                    if (step.stripToggled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        if (!scrubStarted) {
                                            scrubStarted = true
                                            scrubStart()
                                        }
                                        if (!dragging) {
                                            dragging = true
                                            dragChange(true)
                                            dragInteraction = DragInteraction.Start().also { interactionSource.tryEmit(it) }
                                        }
                                        openChange(step.stripOpen)
                                    }
                                    if (step.positionChanged) scrubTo(step.positionMs)
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                                if (!dragging && (change.position - down.position).getDistance() > slop) {
                                    dragging = true
                                    session.beginDrag(currentPosition)
                                    if (!scrubStarted) {
                                        scrubStarted = true
                                        scrubStart()
                                    }
                                    dragChange(true)
                                    dragInteraction = DragInteraction.Start().also { interactionSource.tryEmit(it) }
                                }
                                if (dragging) {
                                    val step = session.moveTo(
                                        nextFingerXDp = (change.position.x - insetPx) / density.density,
                                        uptimeMs = change.uptimeMillis,
                                        livePositionMs = currentPosition,
                                    )
                                    if (step.preloadDue) preloadAt(step.positionMs)
                                    if (step.stripToggled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        openChange(step.stripOpen)
                                    }
                                    if (step.positionChanged) scrubTo(step.positionMs)
                                }
                            }
                        } finally {
                            preloadAt(-1L)
                            openChange(false)
                            heldChange(false)
                            dragInteraction?.let { interactionSource.tryEmit(DragInteraction.Stop(it)) }
                            if (dragging) dragChange(false)
                            if (scrubStarted) scrubEnd()
                        }
                    }
                },
        )
    }
}

/**
 * Floating fine-scrub filmstrip rendered in one [Canvas] with a fixed white center playhead:
 * - Full-width dark backdrop (`overlayContainer`) clearly separates real video ends from the main video behind it.
 * - Tiles are anchored to fixed video-time indices `k` and translate with sub-pixel precision so frames glide smoothly.
 * - 40 dp soft alpha fades appear on each edge strictly proportionally to how much video continues past that edge
 *   (strength = 0 when the true start/end is inside the strip, revealing a crisp 8 dp rounded filmstrip end).
 */
@Composable
private fun FloatingFilmstrip(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    fineVisibleMs: Double,
    tileDurationMs: Long,
    stripCache: FilmstripCache,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val version = stripCache.version
    val cornerPx = with(density) { STRIP_CORNER.toPx() }
    val borderPx = with(density) { 1.dp.toPx() }
    val cursorWidthPx = with(density) { CURSOR_WIDTH.toPx() }
    val cursorOutlinePx = with(density) { 1.dp.toPx() }
    val fadeWidthPx = with(density) { EDGE_FADE_DP.dp.toPx() }

    Box(modifier.height(STRIP_OUTER_HEIGHT)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
        ) {
            @Suppress("UNUSED_VARIABLE")
            val cacheTick = version

            val stripW = size.width.coerceAtLeast(1f)
            val stripH = STRIP_HEIGHT.toPx()
            val stripTop = (size.height - stripH) / 2f
            val fullRect = Rect(0f, stripTop, stripW, stripTop + stripH)

            // Full-width dark tray behind the filmstrip so empty space past 0 / end never blends into the main video.
            drawRoundRect(
                color = CameraChromeColors.overlayContainer,
                topLeft = fullRect.topLeft,
                size = fullRect.size,
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            )

            if (fineVisibleMs > 0.0 && durationMs > 0L && tileDurationMs > 0L) {
                val windowStartMs = positionMs - fineVisibleMs / 2.0
                val windowEndMs = positionMs + fineVisibleMs / 2.0
                val pxPerMs = stripW / fineVisibleMs
                val msPerDp = fineVisibleMs / (stripW / density.density)

                // Physical video bounds inside the strip: rounded cap only where 0 or durationMs lies inside view.
                val filmLeft = ((0.0 - windowStartMs) * pxPerMs).toFloat().coerceIn(0f, stripW)
                val filmRight = ((durationMs - windowStartMs) * pxPerMs).toFloat().coerceIn(0f, stripW)
                if (filmRight > filmLeft) {
                    val leftEndVisible = windowStartMs <= 0.0
                    val rightEndVisible = windowEndMs >= durationMs.toDouble()
                    val leftR = if (leftEndVisible) CornerRadius(cornerPx, cornerPx) else CornerRadius.Zero
                    val rightR = if (rightEndVisible) CornerRadius(cornerPx, cornerPx) else CornerRadius.Zero
                    val filmRect = Rect(filmLeft, stripTop, filmRight, stripTop + stripH)
                    val filmPath = Path().apply {
                        addRoundRect(
                            RoundRect(
                                rect = filmRect,
                                topLeft = leftR,
                                bottomLeft = leftR,
                                topRight = rightR,
                                bottomRight = rightR,
                            ),
                        )
                    }

                    clipPath(filmPath) {
                        val firstTile = floor(maxOf(0.0, windowStartMs) / tileDurationMs).toInt().coerceAtLeast(0)
                        val lastTile = floor(minOf(durationMs.toDouble(), windowEndMs) / tileDurationMs).toInt().coerceAtLeast(firstTile)
                        val tileWidthPx = (tileDurationMs * pxPerMs).toFloat().coerceAtLeast(1f)
                        val tileIntW = ceil(tileWidthPx).toInt().coerceAtLeast(1)
                        val stripTopInt = stripTop.roundToInt()
                        val stripHInt = stripH.roundToInt().coerceAtLeast(1)
                        // Translate the whole tile row by one sub-pixel float offset so edges never jitter.
                        val originX = ((firstTile * tileDurationMs - windowStartMs) * pxPerMs).toFloat()
                        translate(left = originX) {
                            for (k in firstTile..lastTile) {
                                val bmp = stripCache.nearest(uri, tileDurationMs, k) ?: continue
                                val bw = bmp.width
                                val bh = bmp.height
                                if (bw <= 0 || bh <= 0) continue
                                val srcAspect = bw.toFloat() / bh.toFloat()
                                val dstAspect = tileWidthPx / stripH
                                val srcLeft: Int
                                val srcTop: Int
                                val srcW: Int
                                val srcH: Int
                                if (srcAspect > dstAspect) {
                                    srcW = (bh * dstAspect).roundToInt().coerceIn(1, bw)
                                    srcH = bh
                                    srcLeft = (bw - srcW) / 2
                                    srcTop = 0
                                } else {
                                    srcW = bw
                                    srcH = (bw / dstAspect).roundToInt().coerceIn(1, bh)
                                    srcLeft = 0
                                    srcTop = (bh - srcH) / 2
                                }
                                val localX = ((k - firstTile) * tileWidthPx).roundToInt()
                                drawImage(
                                    image = bmp,
                                    srcOffset = IntOffset(srcLeft, srcTop),
                                    srcSize = IntSize(srcW, srcH),
                                    dstOffset = IntOffset(localX, stripTopInt),
                                    dstSize = IntSize(tileIntW, stripHInt),
                                )
                            }
                        }
                    }

                    // Crisp border along the visible video filmstrip.
                    drawPath(filmPath, color = STRIP_BORDER, style = Stroke(width = borderPx))
                }

                // Soft edge fades strictly proportional to video overflow past each edge (0 when true end is visible).
                val leftFade = edgeFadeStrength(windowStartMs, msPerDp)
                if (leftFade > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 1f - leftFade),
                            1f to Color.Black,
                            startX = 0f,
                            endX = min(fadeWidthPx, stripW / 2f),
                        ),
                        topLeft = Offset(0f, stripTop - borderPx),
                        size = Size(min(fadeWidthPx, stripW / 2f), stripH + borderPx * 2f),
                        blendMode = BlendMode.DstIn,
                    )
                }
                val rightFade = edgeFadeStrength(durationMs - windowEndMs, msPerDp)
                if (rightFade > 0f) {
                    val fadeW = min(fadeWidthPx, stripW / 2f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to Color.Black,
                            1f to Color.Black.copy(alpha = 1f - rightFade),
                            startX = stripW - fadeW,
                            endX = stripW,
                        ),
                        topLeft = Offset(stripW - fadeW, stripTop - borderPx),
                        size = Size(fadeW, stripH + borderPx * 2f),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }

            // Fixed white center playhead line with dark outline (drawn after fades so it stays 100% opaque).
            val cx = stripW / 2f
            val cursorH = size.height
            val cursorR = CornerRadius(cursorWidthPx / 2f, cursorWidthPx / 2f)
            drawRoundRect(
                color = CURSOR_OUTLINE,
                topLeft = Offset(cx - cursorWidthPx / 2f - cursorOutlinePx, -cursorOutlinePx),
                size = Size(cursorWidthPx + cursorOutlinePx * 2f, cursorH + cursorOutlinePx * 2f),
                cornerRadius = CornerRadius(cursorR.x + cursorOutlinePx, cursorR.y + cursorOutlinePx),
            )
            drawRoundRect(
                color = CameraChromeColors.primaryGlyph,
                topLeft = Offset(cx - cursorWidthPx / 2f, 0f),
                size = Size(cursorWidthPx, cursorH),
                cornerRadius = cursorR,
            )
        }
    }
}

private val SLIDER_TRACK_INSET = 2.dp // Material 3 1.4.0 slider handle is 4 dp wide
private val STRIP_HEIGHT = 40.dp
private val STRIP_OUTER_HEIGHT = 48.dp
private val STRIP_GAP = 6.dp
private val STRIP_CORNER = 8.dp // matches CameraAppShapes.small
private val CURSOR_WIDTH = 3.dp
private val STRIP_BORDER = Color.White.copy(alpha = 0.22f)
private val CURSOR_OUTLINE = Color.Black.copy(alpha = 0.55f)
private const val MAX_STRIP_WIDTH_DP = 420f
private const val TICK_MS = 16L
private const val EXACT_SETTLE_MS = 90L
private const val STEP_HOLD_START_MS = 350L
private const val STEP_HOLD_INITIAL_MS = 180L
private const val STEP_HOLD_MIN_MS = 80L
