package de.falkloewert.cameraapp.feature.gallery

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.RepeatButton
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Video timeline block above the gallery viewer's action row:
 * - Time row (LTR, flexible height for large fonts): current position on the left (hundredths while scrubbing or after
 *   frame stepping), total duration on the right.
 * - Control row: `‹` (previous frame) · expanding [FilmstripScrubber] · `›` (next frame).
 *
 * The filmstrip and `‹` / `›` mutually lock each other while held so a second finger cannot tear down scrubbing.
 */
@Composable
internal fun VideoControls(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    ready: Boolean,
    enabled: Boolean,
    alignWithRange: Boolean,
    preciseTime: Boolean,
    canStepBack: Boolean,
    canStepForward: Boolean,
    stripCache: FilmstripCache,
    fallbackStill: Bitmap?,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onTalkBackSeek: (Long) -> Unit,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onStepHoldStart: () -> Unit,
    onStepHoldEnd: () -> Unit,
) {
    var stripHeld by remember(uri) { mutableStateOf(false) }
    var stepHeld by remember(uri) { mutableStateOf(false) }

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
                Text(
                    durationText(durationMs),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = CameraChromeColors.primaryGlyph,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            val rowPad = if (alignWithRange) 16.dp else 4.dp
            val stripPad = if (alignWithRange) 12.dp else 4.dp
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
                FilmstripScrubber(
                    uri = uri,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    ready = ready,
                    enabled = enabled && !stepHeld,
                    alignWithRange = alignWithRange,
                    stripCache = stripCache,
                    fallbackStill = fallbackStill,
                    onStripHeldChange = { stripHeld = it },
                    onScrubStart = onScrubStart,
                    onScrubTo = onScrubTo,
                    onScrubEnd = onScrubEnd,
                    onDragChange = onDragChange,
                    onZoomedChange = onZoomedChange,
                    onTalkBackSeek = onTalkBackSeek,
                    modifier = Modifier.weight(1f).padding(horizontal = stripPad),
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

/** Shared gesture flags between pointer input and the frame loop (both run on the main thread). */
private class StripGestureFlags {
    var scrubStarted: Boolean = false
    var dragging: Boolean = false
}

/**
 * Apple-Photos-style expanding video filmstrip drawn in a single [Canvas]:
 * - Shows video thumbnails along the strip; the white playhead line stays 1:1 with the finger at all times.
 * - Dwelling or dragging slowly smoothly zooms the filmstrip around the cursor (250 ms, `CLOCK_TICK` haptic).
 * - Pushing past the strip ends pans the zoomed window; releasing smoothly zooms back out to the full video.
 */
@Composable
private fun FilmstripScrubber(
    uri: String,
    positionMs: Long,
    durationMs: Long,
    ready: Boolean,
    enabled: Boolean,
    alignWithRange: Boolean,
    stripCache: FilmstripCache,
    fallbackStill: Bitmap?,
    onStripHeldChange: (Boolean) -> Unit,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onDragChange: (Boolean) -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onTalkBackSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val label = stringResource(R.string.gallery_position)
    val safeDuration = durationMs.coerceAtLeast(1L)
    val clampedPosition = positionMs.coerceIn(0L, safeDuration)
    val spokenPosition = durationText(clampedPosition)
    val fallbackImage: ImageBitmap? = remember(fallbackStill) { fallbackStill?.asImageBitmap() }

    val zoom = remember(uri) { FilmstripZoom() }
    val flags = remember(uri) { StripGestureFlags() }
    var drawTick by remember(uri) { mutableIntStateOf(0) }
    var tickRunning by remember(uri) { mutableStateOf(false) }
    var zoomSettled by remember(uri) { mutableStateOf(false) }
    var zoomWindowKey by remember(uri) { mutableIntStateOf(0) }
    var widthPx by remember { mutableIntStateOf(0) }

    // Keep idle position/duration synced from ExoPlayer without fighting an active gesture.
    if (!zoom.active) {
        zoom.syncFromPlayer(clampedPosition, durationMs)
    }

    val currentPosition by rememberUpdatedState(clampedPosition)
    val currentDuration by rememberUpdatedState(durationMs)
    val stripHeldChange by rememberUpdatedState(onStripHeldChange)
    val scrubStart by rememberUpdatedState(onScrubStart)
    val scrubTo by rememberUpdatedState(onScrubTo)
    val scrubEnd by rememberUpdatedState(onScrubEnd)
    val dragChange by rememberUpdatedState(onDragChange)
    val zoomedChange by rememberUpdatedState(onZoomedChange)
    val talkBackSeek by rememberUpdatedState(onTalkBackSeek)

    val insetDp = if (alignWithRange) RANGE_ALIGNED_INSET else NORMAL_INSET
    val insetPx = with(density) { insetDp.toPx() }
    val stripHeightPx = with(density) { STRIP_HEIGHT.toPx() }.roundToInt().coerceAtLeast(1)
    val stripWidthPx = (widthPx - 2f * insetPx).coerceAtLeast(1f)
    val tileCount = ceil(stripWidthPx / stripHeightPx).toInt().coerceAtLeast(1)

    // Single frame loop for dwell-to-zoom, zoom-in/out animation, and past-edge auto-scroll.
    LaunchedEffect(uri, tickRunning) {
        if (!tickRunning) return@LaunchedEffect
        var lastMs = withFrameMillis { it }
        var lastZoomedReported = zoom.isZoomedIn
        while (zoom.needsTick) {
            val nowMs = withFrameMillis { it }
            val dt = (nowMs - lastMs).coerceIn(0L, MAX_FRAME_DT_MS)
            lastMs = nowMs
            val event = zoom.tick(dt, currentPosition)
            drawTick++
            if (event.zoomEntered) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (!flags.scrubStarted) {
                    flags.scrubStarted = true
                    scrubStart()
                }
                if (!flags.dragging) {
                    flags.dragging = true
                    dragChange(true)
                }
            }
            if (event.positionChanged) scrubTo(event.positionMs)
            val nowZoomed = zoom.isZoomedIn
            if (nowZoomed != lastZoomedReported) {
                lastZoomedReported = nowZoomed
                zoomedChange(nowZoomed)
            }
            val nowSettled = zoom.settledZoom
            if (nowSettled != zoomSettled) {
                zoomSettled = nowSettled
                if (nowSettled) zoomWindowKey++
            }
        }
        if (lastZoomedReported) zoomedChange(false)
        zoomSettled = false
        tickRunning = false
    }

    // Overview thumbnails: always loaded once the player renders its first frame (or after a short timeout).
    val overviewBucket = frameBucketMs(durationMs.toDouble(), tileCount)
    LaunchedEffect(uri, ready, tileCount, overviewBucket, durationMs > 0L) {
        if (durationMs <= 0L || widthPx <= 0) return@LaunchedEffect
        if (!ready) delay(PLAYER_FIRST_MS)
        val targets = (0 until tileCount).map { k ->
            val raw = ((k + 0.5) / tileCount * durationMs).toLong()
            ((raw / overviewBucket) * overviewBucket).coerceIn(0L, durationMs)
        }.distinct()
        for (t in targets) stripCache.load(uri, t, stripHeightPx, precise = false)
        // Short videos have very few keyframes; upgrade overview to exact frames once sync frames are up.
        if (durationMs <= SHORT_VIDEO_EXACT_MS) {
            for (t in targets) stripCache.load(uri, t, stripHeightPx, precise = true)
        }
    }

    // Zoomed thumbnails: only when zoom has settled and window is still, ordered from cursor outward.
    LaunchedEffect(uri, zoomSettled, zoomWindowKey, tileCount) {
        if (!zoomSettled || widthPx <= 0) return@LaunchedEffect
        val start = zoom.windowStartMs
        val span = zoom.visibleMs
        val dur = zoom.durationMs
        if (span <= 0.0 || dur <= 0L) return@LaunchedEffect
        val cursorTime = zoom.positionDoubleMs
        val bucket = frameBucketMs(span, tileCount)
        val targets = (0 until tileCount).map { k ->
            val raw = (start + (k + 0.5) / tileCount * span).toLong().coerceIn(0L, dur)
            ((raw / bucket) * bucket).coerceIn(0L, dur)
        }.distinct().sortedBy { abs(it - cursorTime) }
        for (t in targets) stripCache.load(uri, t, stripHeightPx, precise = false)
        for (t in targets) stripCache.load(uri, t, stripHeightPx, precise = true)
    }

    val cacheVersion = stripCache.version
    val cornerRadiusPx = with(density) { STRIP_CORNER.toPx() }
    val borderPx = with(density) { 1.dp.toPx() }
    val cursorWidthPx = with(density) { CURSOR_WIDTH.toPx() }
    val cursorHeightPx = with(density) { CURSOR_HEIGHT.toPx() }
    val cursorOutlinePx = with(density) { 1.dp.toPx() }

    Box(
        modifier
            .height(48.dp)
            .alpha(if (enabled) 1f else CameraUiMetrics.DisabledAlpha)
            .onSizeChanged { widthPx = it.width }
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
            .pointerInput(uri, widthPx, enabled, alignWithRange) {
                if (!enabled || widthPx <= 0) return@pointerInput
                val trackWidthDp = stripWidthPx / density.density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val sessionDuration = currentDuration
                    if (sessionDuration <= 0L) return@awaitEachGesture
                    down.consume()

                    flags.scrubStarted = false
                    flags.dragging = false
                    val downXDp = (down.position.x - insetPx) / density.density
                    val jumped = zoom.down(downXDp, trackWidthDp, currentPosition, sessionDuration)
                    drawTick++
                    tickRunning = true
                    stripHeldChange(true)
                    val slop = viewConfiguration.touchSlop

                    try {
                        if (jumped) {
                            flags.scrubStarted = true
                            scrubStart()
                            scrubTo(zoom.positionMs)
                        }
                        if (zoom.zoomed) {
                            // Re-grabbed mid-zoom-out: engage scrubbing and hide play button immediately.
                            if (!flags.scrubStarted) {
                                flags.scrubStarted = true
                                scrubStart()
                            }
                            if (!flags.dragging) {
                                flags.dragging = true
                                dragChange(true)
                            }
                        }
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            if (!flags.dragging && (change.position - down.position).getDistance() > slop) {
                                flags.dragging = true
                                zoom.beginDrag(currentPosition)
                                if (!flags.scrubStarted) {
                                    flags.scrubStarted = true
                                    scrubStart()
                                }
                                dragChange(true)
                            }
                            if (flags.dragging) {
                                val nextMs = zoom.moveTo((change.position.x - insetPx) / density.density, currentPosition)
                                drawTick++
                                scrubTo(nextMs)
                            }
                        }
                    } finally {
                        zoom.up()
                        drawTick++
                        if (zoom.needsTick) tickRunning = true
                        stripHeldChange(false)
                        if (flags.dragging) {
                            flags.dragging = false
                            dragChange(false)
                        }
                        if (flags.scrubStarted) {
                            flags.scrubStarted = false
                            scrubEnd()
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Observe draw ticks, thumbnails and idle playback position inside the draw phase (zero recomposition per zoom frame).
            @Suppress("UNUSED_VARIABLE")
            val tick = drawTick
            @Suppress("UNUSED_VARIABLE")
            val version = cacheVersion
            @Suppress("UNUSED_VARIABLE")
            val pos = clampedPosition
            @Suppress("UNUSED_VARIABLE")
            val dur = durationMs

            val stripLeft = insetPx
            val stripW = (size.width - 2f * insetPx).coerceAtLeast(1f)
            val stripH = STRIP_HEIGHT.toPx()
            val stripTop = (size.height - stripH) / 2f
            val stripRect = Rect(stripLeft, stripTop, stripLeft + stripW, stripTop + stripH)
            val stripPath = Path().apply {
                addRoundRect(RoundRect(stripRect, CornerRadius(cornerRadiusPx, cornerRadiusPx)))
            }

            clipPath(stripPath) {
                drawRect(color = STRIP_BACKGROUND, topLeft = stripRect.topLeft, size = stripRect.size)
                val span = zoom.visibleMs
                val start = zoom.windowStartMs
                val count = ceil(stripW / stripH).toInt().coerceAtLeast(1)
                val tileW = stripW / count
                for (k in 0 until count) {
                    val t = if (span > 0.0) (start + (k + 0.5) / count * span).toLong() else 0L
                    val bmp = stripCache.nearest(uri, t) ?: fallbackImage
                    if (bmp != null) {
                        val bw = bmp.width
                        val bh = bmp.height
                        if (bw > 0 && bh > 0) {
                            val srcAspect = bw.toFloat() / bh.toFloat()
                            val dstAspect = tileW / stripH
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
                            val dstX = (stripLeft + k * tileW).roundToInt()
                            val dstNextX = (stripLeft + (k + 1) * tileW).roundToInt()
                            drawImage(
                                image = bmp,
                                srcOffset = IntOffset(srcLeft, srcTop),
                                srcSize = IntSize(srcW, srcH),
                                dstOffset = IntOffset(dstX, stripTop.roundToInt()),
                                dstSize = IntSize((dstNextX - dstX).coerceAtLeast(1), stripH.roundToInt().coerceAtLeast(1)),
                            )
                        }
                    }
                }
            }

            // Subtle border around the filmstrip so it reads cleanly against dark frames.
            drawRoundRect(
                color = STRIP_BORDER,
                topLeft = stripRect.topLeft,
                size = stripRect.size,
                cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                style = Stroke(width = borderPx),
            )

            // Crisp vertical playhead cursor, always clamped inside the strip bounds.
            val cursorX = stripLeft + zoom.cursorFrac * stripW
            val cursorTop = (size.height - cursorHeightPx) / 2f
            val cursorRadius = CornerRadius(cursorWidthPx / 2f, cursorWidthPx / 2f)
            drawRoundRect(
                color = CURSOR_OUTLINE,
                topLeft = Offset(cursorX - cursorWidthPx / 2f - cursorOutlinePx, cursorTop - cursorOutlinePx),
                size = Size(cursorWidthPx + cursorOutlinePx * 2f, cursorHeightPx + cursorOutlinePx * 2f),
                cornerRadius = CornerRadius(cursorRadius.x + cursorOutlinePx, cursorRadius.y + cursorOutlinePx),
            )
            drawRoundRect(
                color = CameraChromeColors.primaryGlyph,
                topLeft = Offset(cursorX - cursorWidthPx / 2f, cursorTop),
                size = Size(cursorWidthPx, cursorHeightPx),
                cornerRadius = cursorRadius,
            )
        }
    }
}

private val RANGE_ALIGNED_INSET = 10.dp // matches Material 3 RangeSlider handle center inset
private val NORMAL_INSET = 4.dp
private val STRIP_HEIGHT = 36.dp
private val STRIP_CORNER = 8.dp // matches CameraAppShapes.small
private val CURSOR_WIDTH = 3.dp
private val CURSOR_HEIGHT = 44.dp
private val STRIP_BACKGROUND = Color(0xFF1F1F1F)
private val STRIP_BORDER = Color.White.copy(alpha = 0.22f)
private val CURSOR_OUTLINE = Color.Black.copy(alpha = 0.55f)
private const val PLAYER_FIRST_MS = 1_500L
private const val SHORT_VIDEO_EXACT_MS = 8_000L
private const val MAX_FRAME_DT_MS = 64L
private const val STEP_HOLD_START_MS = 350L
private const val STEP_HOLD_INITIAL_MS = 180L
private const val STEP_HOLD_MIN_MS = 80L
