package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What the strip reports; times are those of the clip. */
internal interface SpeedStripActions {
    /** A finger is on the film, moves the line and lets go. */
    fun scrubStart()
    fun scrub(clipMs: Long)
    fun scrubEnd()

    /** The frame under a moving handle, null once it is let go. */
    fun peek(clipMs: Long?)

    /** The handles were let go at [range]. */
    fun range(range: LongRange)
}

/**
 * The whole chosen piece across the view while its tempo is open (#222), in the timeline's place: here the film stands and
 * the line runs over it, so the handles are at the frames they are about. Between them the piece runs at its tempo,
 * outside, darker, in real time; both are written above, its own as [tempo], also while the wheel turns. [lineMs] is the clip time of the line.
 */
@Composable
internal fun SpeedStrip(
    piece: FilmchenClip,
    tempo: Double,
    lineMs: Long,
    media: EditorMedia,
    actions: SpeedStripActions,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val handler by rememberUpdatedState(actions)
    DisposableEffect(Unit) { onDispose { handler.peek(null) } }
    var dragged by remember { mutableStateOf<LongRange?>(null) }
    val handles = dragged ?: piece.handles
    val currentPiece by rememberUpdatedState(piece)
    val currentHandles by rememberUpdatedState(handles)
    fun move(startMs: Long, endMs: Long) {
        val now = currentHandles
        val next = movedRange(currentPiece, now, startMs, endMs)
        if (next == now) return
        dragged = next
        // The end itself no longer belongs to it.
        handler.peek(if (next.first != now.first) next.first else next.last - FRAME_MS)
    }
    fun release() {
        handler.peek(null)
        dragged?.let(handler::range)
        dragged = null
    }
    BoxWithConstraints(modifier.fillMaxWidth().height(TIMELINE_HEIGHT).testTag(VideoTool.EDITOR_SPEED_RANGE.name)) {
        val side = with(density) { SIDE.toPx() }
        val scale = StripScale(piece.startMs, piece.outMs, constraints.maxWidth - 2 * side)
        val currentScale by rememberUpdatedState(scale)
        val left = scale.xOf(handles.first)
        val right = scale.xOf(handles.last)
        fun Modifier.at(x: Float, y: Dp) = offset { IntOffset((side + x).roundToInt(), y.roundToPx()) }

        TempoLabels(
            inside = FilmchenLabels.tempo(tempo),
            outside = FilmchenLabels.tempo(1.0),
            left = left,
            right = right,
            modifier = Modifier.padding(horizontal = SIDE).offset(y = LABELS_TOP),
        )
        Box(
            Modifier
                .at(0f, STRIP_TOP)
                .size(with(density) { scale.widthPx.toDp() }, STRIP_HEIGHT)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clearAndSetSemantics {} // ‹ › move the line for TalkBack
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown() // a handle consumes its own downs
                        down.consume()
                        handler.scrubStart()
                        try {
                            handler.scrub(currentScale.timeAt(down.position.x))
                            drag(down.id) { change ->
                                handler.scrub(currentScale.timeAt(change.position.x))
                                change.consume()
                            }
                        } finally {
                            handler.scrubEnd()
                        }
                    }
                },
        ) {
            StripFrames(piece, scale, media)
            val shade = MaterialTheme.colorScheme.background.copy(alpha = 0.65f)
            Box(Modifier.size(with(density) { left.toDp() }, STRIP_HEIGHT).background(shade))
            Box(Modifier.offset { IntOffset(right.roundToInt(), 0) }.size(with(density) { (scale.widthPx - right).coerceAtLeast(0f).toDp() }, STRIP_HEIGHT).background(shade))
        }
        // The handles hold the range from outside, with an edge above and below: none covers a frame of it.
        val between = with(density) { (right - left).toDp() }
        val primary = MaterialTheme.colorScheme.primary
        Box(Modifier.at(left, STRIP_TOP - EDGE).size(between, EDGE).background(primary))
        Box(Modifier.at(left, STRIP_TOP + STRIP_HEIGHT).size(between, EDGE).background(primary))
        for (start in listOf(true, false)) {
            StripHandle(
                start = start,
                reach = minOf(HANDLE_REACH, between / 2),
                valueMs = if (start) handles.first else handles.last,
                piece = piece,
                onMove = { ms -> if (start) move(ms, currentHandles.last) else move(currentHandles.first, ms) },
                pxToMs = { currentScale.msOf(it) },
                // No ::release: two references to a local function are equal, whatever they captured, and the first would stay.
                onRelease = { release() },
                modifier = Modifier.at(if (start) left else right, STRIP_TOP - EDGE),
            )
        }
        // The line, with a dark rim: it also crosses white handles.
        Box(
            Modifier
                .at(scale.xOf(lineMs) - with(density) { 2.5.dp.toPx() }, STRIP_TOP - 6.dp)
                .size(5.dp, STRIP_HEIGHT + 12.dp)
                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                .padding(1.dp)
                .background(primary, CircleShape),
        )
    }
}

/** Where a piece's clip times lie on a strip [widthPx] wide. */
internal class StripScale(private val startMs: Long, private val outMs: Long, val widthPx: Float) {
    private val lengthMs = (outMs - startMs).coerceAtLeast(1)

    fun xOf(clipMs: Long): Float = widthPx * (clipMs.coerceIn(startMs, maxOf(startMs, outMs)) - startMs) / lengthMs
    fun timeAt(x: Float): Long = startMs + msOf(x.coerceIn(0f, widthPx))
    fun msOf(px: Float): Long = if (widthPx <= 0f) 0 else (px.toDouble() / widthPx * lengthMs).roundToLong()
}

@Composable
private fun StripFrames(piece: FilmchenClip, scale: StripScale, media: EditorMedia) {
    val density = LocalDensity.current
    val cell = with(density) { CELL_WIDTH.toPx() }
    val sizePx = with(density) { STRIP_HEIGHT.roundToPx() }
    for (k in 0 until ceil(scale.widthPx / cell).toInt()) {
        val t = scale.timeAt((k + 0.5f) * cell) / FRAME_GRID_MS * FRAME_GRID_MS
        Frame(piece, t.coerceAtLeast(piece.startMs), sizePx, media, Modifier.offset { IntOffset((k * cell).roundToInt(), 0) }.size(CELL_WIDTH, STRIP_HEIGHT))
    }
}

/** One end of the range, placed at it: the bar outside, the finger's area on both sides, [reach] into the range. */
@Composable
private fun StripHandle(
    start: Boolean,
    reach: Dp,
    valueMs: Long,
    piece: FilmchenClip,
    onMove: (Long) -> Unit,
    pxToMs: (Float) -> Long,
    onRelease: () -> Unit,
    modifier: Modifier,
) {
    val value by rememberUpdatedState(valueMs)
    val move by rememberUpdatedState(onMove)
    val release by rememberUpdatedState(onRelease)
    val toMs by rememberUpdatedState(pxToMs)
    val description = stringResource(if (start) R.string.filmchen_editor_tempo_range_start else R.string.filmchen_editor_tempo_range_end)
    val shape = if (start) RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp) else RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp)
    Box(
        modifier
            .offset(x = if (start) -SIDE else -reach)
            .size(SIDE + reach, STRIP_HEIGHT + EDGE * 2)
            .systemGestureExclusion() // at the ends of the piece it is where the system's back swipe starts
            .semantics {
                contentDescription = description
                stateDescription = FilmchenLabels.precise(value - piece.startMs)
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), piece.startMs.toFloat()..piece.outMs.toFloat())
                setProgress { to ->
                    val before = value
                    move(to.roundToLong())
                    release()
                    before != to.roundToLong()
                }
            }
            .pointerInput(start) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val from = value
                    var way = 0f
                    try {
                        drag(down.id) { change ->
                            way += change.positionChange().x
                            move(from + toMs(way))
                            change.consume()
                        }
                    } finally {
                        release()
                    }
                }
            },
    ) {
        Box(
            Modifier
                // A touch over the film: rounded to pixels there was a gap.
                .offset(x = if (start) SIDE - HANDLE_WIDTH else reach - 1.dp)
                .size(HANDLE_WIDTH + 1.dp, STRIP_HEIGHT + EDGE * 2)
                .background(MaterialTheme.colorScheme.primary, shape),
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.width(2.dp).height(22.dp).background(HANDLE_GRIP)) }
    }
}

/** The tempo over the range and the one before and after it, each in the middle of its part. */
@Composable
private fun TempoLabels(inside: String, outside: String, left: Float, right: Float, modifier: Modifier) {
    val style = MaterialTheme.typography.labelMedium
    val gap = with(LocalDensity.current) { 6.dp.toPx() }
    Layout(
        // TalkBack has the tempo on the wheel.
        modifier = modifier.fillMaxWidth().clearAndSetSemantics {},
        content = {
            Text(
                inside, style = style, color = MaterialTheme.colorScheme.onPrimary, maxLines = 1, softWrap = false,
                modifier = Modifier.background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
            )
            repeat(2) { Text(outside, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false, modifier = Modifier.padding(vertical = 2.dp)) }
        },
    ) { measurables, constraints ->
        val (middle, before, after) = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = constraints.maxWidth
        val places = tempoLabelPlaces(width.toFloat(), left, right, middle.width.toFloat(), before.width.toFloat(), gap)
        layout(width, middle.height) {
            middle.place(places.inside.roundToInt(), 0)
            places.before?.let { before.place(it.roundToInt(), 0) }
            places.after?.let { after.place(it.roundToInt(), 0) }
        }
    }
}

internal data class TempoLabelPlaces(val inside: Float, val before: Float?, val after: Float?)

/**
 * Left edges of the labels over a strip [width] wide with the range from [left] to [right]: the one of the range over its
 * middle but on the strip, those beside it only where they fit with a [gap].
 */
internal fun tempoLabelPlaces(width: Float, left: Float, right: Float, insideWidth: Float, outsideWidth: Float, gap: Float): TempoLabelPlaces {
    val inside = ((left + right - insideWidth) / 2).coerceIn(0f, maxOf(0f, width - insideWidth))
    val before = (left - outsideWidth) / 2
    val after = (right + width - outsideWidth) / 2
    return TempoLabelPlaces(
        inside,
        before.takeIf { it >= 0f && it + outsideWidth + gap <= inside },
        after.takeIf { it + outsideWidth <= width && it >= inside + insideWidth + gap },
    )
}

/**
 * The handles of [piece]'s speed range after the finger moved them from [now] to [startMs] and [endMs]: within the piece,
 * a frame apart, only the one it has.
 */
internal fun movedRange(piece: FilmchenClip, now: LongRange, startMs: Long, endMs: Long): LongRange =
    if (startMs != now.first) {
        startMs.coerceIn(piece.startMs, maxOf(piece.startMs, now.last - FilmchenEdit.MIN_RANGE_MS))..now.last
    } else {
        now.first..endMs.coerceIn(minOf(piece.outMs, now.first + FilmchenEdit.MIN_RANGE_MS), piece.outMs)
    }

/** Where the handles stand: at the piece's ends without a range, or where one is out of sight. */
internal val FilmchenClip.handles: LongRange
    get() = speedRange?.let { it.startMs.coerceIn(startMs, outMs)..it.endMs.coerceIn(startMs, outMs) } ?: startMs..outMs

private val SIDE = 34.dp // beside the film, a handle's bar and room for the finger
private val HANDLE_WIDTH = 14.dp
private val HANDLE_REACH = 14.dp
private val EDGE = 3.dp
private val LABELS_TOP = CONTROLS_HEIGHT + 2.dp
private val STRIP_TOP = CONTROLS_HEIGHT + 30.dp
private val STRIP_HEIGHT = 60.dp
private const val FRAME_GRID_MS = 100L
