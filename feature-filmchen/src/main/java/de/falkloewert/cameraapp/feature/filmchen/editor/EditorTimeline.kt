package de.falkloewert.cameraapp.feature.filmchen.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign

/** Sorting after a long press: the pieces become equal tiles, the held one follows the finger. */
internal class Reorder(val id: String, val from: Int, val startX: Float) {
    var fingerX by mutableFloatStateOf(startX)
    var shift by mutableFloatStateOf(0f) // auto-scroll of the tile row

    /** Index the held tile would land on, for [count] pieces with tiles [step] apart. */
    fun target(count: Int, step: Float): Int =
        (from + ((fingerX - startX - shift) / step).roundToInt()).coerceIn(0, count - 1)
}

/** What the timeline reports; content x = position on the whole timeline, screen x = within the view. */
internal interface TimelineGestures {
    fun tap(contentX: Float)
    fun panStart()
    fun pan(dx: Float)

    /** [pan] without the finger: past the cuts without snapping to them; false once an end of the timeline is reached. */
    fun glide(dx: Float): Boolean
    fun zoom(factor: Float)
    fun panEnd()
    fun longPress(contentX: Float, screenX: Float)
    fun longMove(screenX: Float)
    fun longEnd()
    fun handleStart(left: Boolean)
    fun handleDrag(dx: Float)
    fun handleEnd()

    /** TalkBack: puts one end of piece [id] at [clipMs]; false if that changes nothing. */
    fun trimTo(id: String, left: Boolean, clipMs: Long): Boolean
}

/**
 * The timeline: ruler, pieces as wide as long with frames, the selected piece with trim handles, the playhead fixed
 * in the middle at [viewX]. Only the visible part is composed (a long clip at full zoom is far wider than a view
 * may be). While [reorder] runs it shows equal tiles instead. The plus right after the last piece opens "Hinzufügen";
 * it stays at the view's right edge while the end is further right.
 */
@Composable
internal fun EditorTimeline(
    layout: TimelineLayout,
    viewX: Float,
    selectedId: String?,
    reorder: Reorder?,
    media: EditorMedia,
    gestures: TimelineGestures,
    fling: Fling,
    onAdd: (() -> Unit)?, // null = nothing can be added
    readOnly: Boolean,
    kindOf: (FilmchenClip) -> ClipKind?,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val currentViewX by rememberUpdatedState(viewX)
    val handler by rememberUpdatedState(gestures)
    val currentWidth by rememberUpdatedState(layout.widthPx)
    val fingers = remember { Fingers() }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(TIMELINE_HEIGHT)
            .clipToBounds()
            // Only the pieces in view exist: TalkBack scrolls on to the next ones like in any list.
            .semantics {
                horizontalScrollAxisRange = ScrollAxisRange({ currentViewX }, { currentWidth })
                scrollBy { dx, _ ->
                    handler.panStart()
                    handler.pan(-dx)
                    handler.panEnd()
                    true
                }
            }
            // Before the handles see an event: each of them only knows the fingers on itself.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) fingers.down = awaitPointerEvent(PointerEventPass.Initial).changes.count { it.pressed }
                }
            }
            .pointerInput(fling) { timelineGestures({ handler }, { currentViewX - size.width / 2f }, fling) },
    ) {
        val viewWidth = constraints.maxWidth.toFloat()
        val left = viewX - viewWidth / 2f
        if (reorder != null) {
            ReorderTiles(layout, reorder, media)
            return@BoxWithConstraints
        }
        Ruler(layout, left, viewWidth)
        val margin = with(density) { 48.dp.toPx() }
        layout.spans.forEachIndexed { index, span ->
            if (span.right < left - margin || span.x > left + viewWidth + margin) return@forEachIndexed
            // Keyed: while a handle moves the view, pieces come and go and the held handle must stay the same.
            key(span.piece.id) {
                PieceView(span, kindOf(span.piece), index + 1, layout.spans.size, left, viewWidth, margin, span.piece.id == selectedId, readOnly, layout.pxPerMs, media, handler, fingers)
            }
        }
        if (!readOnly && onAdd != null) {
            val addSize = with(density) { ADD_SIZE.toPx() }
            val addGap = with(density) { 8.dp.toPx() }
            val addX = minOf(layout.widthPx - left + addGap, viewWidth - addSize - addGap)
            // Floating over the pieces it would hide the selected piece's right handle: it gives way while one is under it.
            val selectedEnd = layout.spans.firstOrNull { it.piece.id == selectedId }?.right?.minus(left)
            val handleWidth = with(density) { HANDLE_WIDTH.toPx() }
            if (selectedEnd == null || selectedEnd <= addX || selectedEnd - handleWidth > addX + addSize) {
                AddButton(
                    onAdd,
                    Modifier.offset { IntOffset(addX.roundToInt(), (PIECE_TOP + (PIECE_HEIGHT - ADD_SIZE) / 2).roundToPx()) },
                )
            }
        }
        // The playhead.
        Box(
            Modifier
                .offset { IntOffset((viewWidth / 2f - with(density) { 1.dp.toPx() }).roundToInt(), with(density) { PIECE_TOP.roundToPx() } - 4) }
                .width(2.dp)
                .height(PIECE_HEIGHT + 8.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/** One gesture at a time: tap, pan (one finger, a fast one glides on) and pinch (two), or long press + drag to sort. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.timelineGestures(
    handler: () -> TimelineGestures,
    left: () -> Float,
    fling: Fling,
) = awaitEachGesture {
    val down = awaitFirstDown() // a trim handle consumes its own downs
    val slop = viewConfiguration.touchSlop
    val velocity = VelocityTracker().apply { addPointerInputChange(down) }
    var way = Offset.Zero // of the finger when it became a pan
    var lifted = false
    // A finger that stopped a glide has the timeline at once, as in any list.
    val kind = if (fling.caught) Kind.PAN else withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) return@withTimeoutOrNull Kind.NONE
            if (event.changes.count { it.pressed } > 1) return@withTimeoutOrNull Kind.PAN
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull Kind.NONE
            velocity.addPointerInputChange(change)
            // The way first: on a busy phone a quick swipe may come as down and up alone, that is no tap.
            if ((change.position - down.position).getDistance() > slop) {
                way = change.position - down.position
                lifted = !change.pressed
                return@withTimeoutOrNull Kind.PAN
            }
            if (!change.pressed) return@withTimeoutOrNull Kind.TAP
        }
        @Suppress("UNREACHABLE_CODE")
        Kind.NONE
    } ?: Kind.LONG
    when (kind) {
        Kind.TAP -> handler().tap(left() + down.position.x)
        Kind.PAN -> {
            handler().panStart()
            // What a quick finger did in its first step counts, only the slop is lost.
            if (abs(way.x) > slop) handler().pan(way.x - slop * sign(way.x))
            var glides = true
            while (!lifted) {
                val event = awaitPointerEvent()
                if (event.changes.size > 1) glides = false // the last finger of a zoom does not throw the timeline
                event.changes.firstOrNull { it.id == down.id }?.let(velocity::addPointerInputChange)
                if (event.changes.none { it.pressed }) break
                if (event.changes.singleOrNull()?.isConsumed == true) { // a handle took the finger; two always zoom on
                    glides = false
                    break
                }
                // Pan first, in the scale the view has; then zoom about the playhead.
                handler().pan(event.calculatePan().x)
                val zoom = event.calculateZoom()
                if (zoom != 1f) handler().zoom(zoom)
                event.changes.forEach { it.consume() }
            }
            val max = viewConfiguration.maximumFlingVelocity
            if (glides) fling.release(velocity.calculateVelocity(Velocity(max, max)).x) else handler().panEnd()
        }
        Kind.LONG -> {
            handler().longPress(left() + down.position.x, down.position.x)
            drag(down.id) { change ->
                handler().longMove(change.position.x)
                change.consume()
            }
            handler().longEnd()
        }
        Kind.NONE -> Unit
    }
}

private enum class Kind { TAP, PAN, LONG, NONE }

@Composable
private fun Ruler(layout: TimelineLayout, left: Float, viewWidth: Float) {
    val density = LocalDensity.current
    val minGap = with(density) { 64.dp.toPx() }
    val step = STEPS_MS.firstOrNull { it * layout.pxPerMs >= minGap } ?: STEPS_MS.last()
    val from = floor(layout.timeAt(left) / step.toDouble()).toLong().coerceAtLeast(0)
    val to = ceil(layout.timeAt(left + viewWidth) / step.toDouble()).toLong()
    val labelWidth = 64.dp
    for (i in from..to) {
        val t = i * step
        if (t > layout.totalMs) break
        val x = layout.xOf(t) - left
        Box(
            Modifier
                .offset { IntOffset((x - with(density) { labelWidth.toPx() } / 2f).roundToInt(), (PIECE_TOP + PIECE_HEIGHT + 4.dp).roundToPx()) }
                .size(labelWidth, RULER_HEIGHT)
                .clearAndSetSemantics {}, // TalkBack goes from piece to piece; the time is in the control row
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (step < 1000) FilmchenLabels.precise(t).dropLast(1) else FilmchenLabels.duration(t),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PieceView(
    span: TimelineLayout.Span,
    kind: ClipKind?,
    number: Int,
    count: Int,
    left: Float,
    viewWidth: Float,
    margin: Float,
    selected: Boolean,
    readOnly: Boolean,
    pxPerMs: Float,
    media: EditorMedia,
    gestures: TimelineGestures,
    fingers: Fingers,
) {
    val density = LocalDensity.current
    // Only the visible part of the piece; its rounded ends only where the piece really ends.
    val from = maxOf(span.x, left - margin)
    val to = minOf(span.right, left + viewWidth + margin)
    val startsHere = from == span.x
    val endsHere = to == span.right
    val corner = 6.dp
    val shape = RoundedCornerShape(
        topStart = if (startsHere) corner else 0.dp,
        bottomStart = if (startsHere) corner else 0.dp,
        topEnd = if (endsHere) corner else 0.dp,
        bottomEnd = if (endsHere) corner else 0.dp,
    )
    val gap = with(density) { 2.dp.toPx() }
    val x0 = from - left + if (startsHere) gap / 2 else 0f
    val width = (to - from - if (startsHere) gap else 0f).coerceAtLeast(1f)
    val top = with(density) { PIECE_TOP.roundToPx() }
    Box(
        Modifier
            .offset { IntOffset(x0.roundToInt(), top) }
            // Wider than the view by the margins: held to its width, a long piece seemed to end before the right edge.
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .size(with(density) { width.toDp() }, PIECE_HEIGHT)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clearAndSetSemantics(pieceSemantics(span, kind, number, count, selected, readOnly, gestures)),
    ) {
        if (span.missing) {
            Column(
                Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.filmchen_editor_missing), fontSize = 10.sp, lineHeight = 11.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                if (span.piece.filmMs > 0L) {
                    Text(FilmchenLabels.seconds(span.piece.filmMs), fontSize = 11.sp, lineHeight = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                }
            }
        } else {
            Frames(span, from, to, pxPerMs, media)
            RangeMark(span, from, to, pxPerMs, left, viewWidth, if (selected) HANDLE_WIDTH else 0.dp)
            // Its length bottom left, held at the view's left edge while the piece runs on past it.
            val visible = with(density) { (minOf(x0 + width, viewWidth) - maxOf(x0, 0f)).toDp() }
            if (visible >= MIN_LABEL_PIECE) {
                val handle = if (selected && startsHere) HANDLE_WIDTH else 0.dp
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = with(density) { (-x0).coerceAtLeast(0f).toDp() } + handle + 4.dp, bottom = 4.dp)
                        .background(Color.Black.copy(alpha = 0.55f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (kind != null && visible - handle >= MIN_KIND_PIECE) {
                        Icon(painterResource(kind.icon), contentDescription = null, tint = CameraChromeColors.primaryGlyph, modifier = Modifier.padding(end = 2.dp).size(12.dp))
                    }
                    Text(FilmchenLabels.seconds(span.piece.filmMs), fontSize = 10.sp, color = CameraChromeColors.primaryGlyph, maxLines = 1, softWrap = false)
                }
            }
            if (span.piece.muted && endsHere) {
                Icon(
                    painterResource(R.drawable.ic_volume_off),
                    contentDescription = stringResource(R.string.filmchen_editor_sound_off),
                    tint = CameraChromeColors.primaryGlyph,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = if (selected) 22.dp else 4.dp, bottom = 4.dp)
                        .size(16.dp).background(Color.Black.copy(alpha = 0.55f), MaterialTheme.shapes.extraSmall),
                )
            }
        }
    }
    if (selected && !span.missing && !readOnly) {
        // A photo has no start to trim: both its handles set the time it stands.
        if (startsHere) Handle(x0, width, top, left = true, gestures, fingers)
        if (endsHere) Handle(x0, width, top, left = false, gestures, fingers)
    }
}

/**
 * A piece for TalkBack: which one it is, chosen or not, how long, and its ends to trim without dragging. The handles
 * are no elements of their own: they would cover the chosen piece, a short one entirely, and hide it.
 */
@Composable
private fun pieceSemantics(
    span: TimelineLayout.Span,
    kind: ClipKind?,
    number: Int,
    count: Int,
    selected: Boolean,
    readOnly: Boolean,
    gestures: TimelineGestures,
): SemanticsPropertyReceiver.() -> Unit {
    val piece = span.piece
    val name = when {
        span.missing -> R.string.filmchen_editor_missing
        piece.photo -> R.string.filmchen_editor_piece_photo
        kind != null -> kind.label
        else -> R.string.filmchen_editor_piece_video
    }
    val description = listOfNotNull(
        stringResource(R.string.filmchen_export_piece, number, count),
        stringResource(name),
        if (piece.muted) stringResource(R.string.filmchen_editor_sound_off) else null,
    ).joinToString()
    // Unknown for a clip that went missing before it was ever measured: no "0,0 s", as on the piece itself.
    val length = if (piece.filmMs > 0L) FilmchenLabels.seconds(piece.filmMs) else null
    val state = if (selected && length != null) stringResource(R.string.filmchen_editor_piece_selected, length) else length
    val tapLabel = stringResource(if (selected) R.string.filmchen_editor_piece_deselect else R.string.filmchen_editor_piece_select)
    val actions = if (readOnly || span.missing) {
        emptyList()
    } else {
        TrimStep.entries.filter { it.target(piece) != null }.map { step ->
            CustomAccessibilityAction(stringResource(step.label)) {
                step.target(piece)?.let { gestures.trimTo(piece.id, step.left, it) } ?: false
            }
        }
    }
    return {
        contentDescription = description
        if (state != null) stateDescription = state
        this.selected = selected
        onClick(tapLabel) {
            gestures.tap(span.x + span.width / 2)
            true
        }
        customActions = actions
    }
}

/**
 * The piece's speed range (#222) on the visible part [from]..[to]: darker outside it, its tempo on top, as on the
 * [SpeedStrip] where it is set. The label stays in view as long as there is room for it.
 */
@Composable
private fun RangeMark(span: TimelineLayout.Span, from: Float, to: Float, pxPerMs: Float, left: Float, viewWidth: Float, handle: Dp) {
    val speeds = span.speeds
    val outside = speeds.outside ?: return
    val density = LocalDensity.current
    fun x(clipMs: Long) = span.x + (speeds.filmAt(clipMs.toDouble()) * pxPerMs).toFloat()
    val start = x(speeds.from).coerceIn(from, to)
    val end = x(speeds.to).coerceIn(start, to)
    val shade = MaterialTheme.colorScheme.background.copy(alpha = 0.6f)
    Box(Modifier.size(with(density) { (start - from).toDp() }, PIECE_HEIGHT).background(shade))
    Box(Modifier.offset { IntOffset((end - from).roundToInt(), 0) }.size(with(density) { (to - end).toDp() }, PIECE_HEIGHT).background(shade))
    val bar = with(density) { handle.toPx() }
    val seen = maxOf(start, left, span.x + bar)..minOf(end, left + viewWidth, span.right - bar)
    if (seen.endInclusive - seen.start < with(density) { MIN_LABEL_PIECE.toPx() }) return
    Text(
        FilmchenLabels.tempo(speeds.rate / outside),
        fontSize = 10.sp,
        lineHeight = 14.sp,
        color = MaterialTheme.colorScheme.onPrimary,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .offset { IntOffset((seen.start - from + 4.dp.toPx()).roundToInt(), 6.dp.roundToPx()) }
            .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 4.dp),
    )
}

/** Frames along the visible part, one per cell, at the time under the cell's middle (rounded, so zoom reuses them). */
@Composable
private fun Frames(span: TimelineLayout.Span, from: Float, to: Float, pxPerMs: Float, media: EditorMedia) {
    val density = LocalDensity.current
    val cell = with(density) { CELL_WIDTH.toPx() }
    val sizePx = with(density) { PIECE_HEIGHT.roundToPx() }
    val first = floor((from - span.x) / cell).toInt()
    val last = ceil((to - span.x) / cell).toInt()
    for (k in first until last) {
        val t = span.piece.speeds.clipAt(((k + 0.5f) * cell / pxPerMs).toDouble()).toLong()
        val rounded = (t / FRAME_STEP_MS * FRAME_STEP_MS).coerceAtMost(span.piece.outMs)
        Frame(span.piece, rounded, sizePx, media, Modifier.offset { IntOffset((span.x + k * cell - from).roundToInt(), 0) }.size(CELL_WIDTH, PIECE_HEIGHT))
    }
}

@Composable
internal fun Frame(piece: FilmchenClip, timeMs: Long, sizePx: Int, media: EditorMedia, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, piece.uri, timeMs) { value = media.thumb(piece.uri, timeMs, sizePx) }
    bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier) }
}

@Composable
private fun Handle(pieceX: Float, pieceWidth: Float, top: Int, left: Boolean, gestures: TimelineGestures, fingers: Fingers) {
    val density = LocalDensity.current
    val handler by rememberUpdatedState(gestures)
    val barWidth = with(density) { HANDLE_WIDTH.toPx() }
    val touchX = handleTouchX(pieceX, pieceWidth, left, barWidth, with(density) { HANDLE_TOUCH.toPx() }).roundToInt()
    // The bar sits inside the piece's end, wherever the wider touch area around it lies.
    val barX by rememberUpdatedState((if (left) pieceX else pieceX + pieceWidth - barWidth).roundToInt() - touchX)
    val shape = if (left) RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp) else RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp)
    Box(
        Modifier
            .offset { IntOffset(touchX, top - 4) }
            .size(HANDLE_TOUCH, PIECE_HEIGHT + 8.dp)
            .pointerInput(left) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (fingers.down > 1) return@awaitEachGesture // the second finger of a zoom
                    val onBar = down.position.x >= barX && down.position.x < barX + barWidth
                    val way = if (onBar) 0f else awaitSidewaysDrag(down, fingers) ?: return@awaitEachGesture
                    down.consume()
                    handler.handleStart(left)
                    try {
                        if (way != 0f) handler.handleDrag(way)
                        drag(down.id) { change ->
                            handler.handleDrag(change.positionChange().x)
                            change.consume()
                        }
                    } finally {
                        handler.handleEnd()
                    }
                }
            },
    ) {
        Box(
            Modifier
                .offset { IntOffset(barX, 0) }
                .size(HANDLE_WIDTH, PIECE_HEIGHT + 8.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(2.dp).height(22.dp).background(HANDLE_GRIP))
        }
    }
}

/**
 * Beside its bar a handle shares the finger with the timeline, see [HandleClaim]. Null leaves the gesture to the
 * timeline, else the way past the touch slop.
 */
private suspend fun AwaitPointerEventScope.awaitSidewaysDrag(down: PointerInputChange, fingers: Fingers): Float? {
    val claim = HandleClaim(viewConfiguration.touchSlop)
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (!change.pressed || change.isConsumed) return null
        // The finger's own steps, not its place on the handle: that moves along while the film plays.
        when (claim.move(change.positionChange(), fingers.down)) {
            HandleClaim.Verdict.WAIT -> Unit
            HandleClaim.Verdict.LEAVE -> return null
            HandleClaim.Verdict.TAKE -> {
                change.consume()
                return claim.pastSlop
            }
        }
    }
}

@Composable
private fun ReorderTiles(layout: TimelineLayout, reorder: Reorder, media: EditorMedia) {
    val density = LocalDensity.current
    val tile = with(density) { TILE_WIDTH.toPx() }
    val step = with(density) { TILE_STEP.toPx() }
    val pieces = layout.spans
    val target = reorder.target(pieces.size, step)
    val held = pieces.firstOrNull { it.piece.id == reorder.id } ?: return
    val others = pieces.filter { it !== held }
    val order = others.toMutableList().apply { add(target, held) }
    // Slot of the held tile at the start sits under the finger.
    val origin = reorder.startX - reorder.from * step - tile / 2 + reorder.shift
    val top = with(density) { (PIECE_TOP + (PIECE_HEIGHT - TILE_HEIGHT) / 2).roundToPx() }
    order.forEachIndexed { i, span ->
        if (span === held) return@forEachIndexed
        Tile(span, media, Modifier.offset { IntOffset((origin + i * step).roundToInt(), top) })
    }
    Tile(held, media, Modifier.offset { IntOffset((reorder.fingerX - tile / 2).roundToInt(), top - with(density) { 6.dp.roundToPx() }) }, lifted = true)
}

@Composable
private fun Tile(span: TimelineLayout.Span, media: EditorMedia, modifier: Modifier, lifted: Boolean = false) {
    val density = LocalDensity.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .size(TILE_WIDTH, TILE_HEIGHT)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (lifted) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (span.missing) {
            Icon(painterResource(R.drawable.ic_warning), contentDescription = stringResource(R.string.filmchen_editor_missing), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Frame(span.piece, span.piece.startMs, with(density) { TILE_HEIGHT.roundToPx() }, media, Modifier.fillMaxHeight().fillMaxWidth())
            Text(
                FilmchenLabels.duration(span.piece.filmMs),
                fontSize = 10.sp,
                color = CameraChromeColors.primaryGlyph,
                modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp),
            )
        }
    }
}

/** The plus at the end of the timeline, also beside the empty-timeline hint. */
@Composable
internal fun AddButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
        modifier = modifier.size(ADD_SIZE),
    ) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.filmchen_editor_add))
    }
}

// The editor's control row on top, the pieces, the second marks below them (#128: under the buttons they were hidden):
// as tall as the old control row and timeline together, so the preview keeps its size.
internal val TIMELINE_HEIGHT = 152.dp
internal val CONTROLS_HEIGHT = 48.dp
private val RULER_HEIGHT = 24.dp
internal val TILE_STEP = 68.dp // tile + gap, also for the auto-scroll
private val PIECE_TOP = CONTROLS_HEIGHT + 8.dp
private val ADD_SIZE = 40.dp
private val MIN_LABEL_PIECE = 40.dp
private val MIN_KIND_PIECE = 56.dp // the kind's sign before the length
private val PIECE_HEIGHT = 64.dp
private val HANDLE_WIDTH = 18.dp
private val HANDLE_TOUCH = 48.dp
internal val HANDLE_GRIP = Color(0xFF555555)
internal val CELL_WIDTH = 44.dp
private val TILE_WIDTH = 60.dp
private val TILE_HEIGHT = 84.dp
private const val FRAME_STEP_MS = 500L
private val STEPS_MS = longArrayOf(100, 200, 500, 1_000, 2_000, 5_000, 10_000, 30_000, 60_000, 120_000, 300_000)
