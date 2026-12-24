package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import kotlin.math.abs

/** Scale, position and the finger on the timeline: the film time at the playhead is the truth, dragX only while panning/trimming. */
internal class EditorTimelineState(initialPxPerMs: Float) {
    var pxPerMs by mutableFloatStateOf(initialPxPerMs)
    var timeMs by mutableLongStateOf(0L)
    var dragX by mutableStateOf<Float?>(null)
    var draft by mutableStateOf<Filmchen?>(null)
    var trim by mutableStateOf<TrimDrag?>(null)
    var reorder by mutableStateOf<Reorder?>(null)
    var snapEdge by mutableStateOf<Float?>(null)
    // Where the finger has dragged the timeline, before snapping: small moves add up and leave a cut again.
    var panRaw by mutableStateOf<Float?>(null)
    // A time chosen during an edit, applied once the edit is in the layout (else the old length cuts it off).
    var pendingTime by mutableStateOf<Long?>(null)
}

/** The timeline's gestures for this composition: [shown] and [viewX] are what is on screen now. */
@androidx.annotation.OptIn(UnstableApi::class) // scrubbing mode
internal fun EditorTimelineState.gestures(
    editor: FilmchenEditorState,
    player: ExoPlayer,
    f: Filmchen,
    shown: TimelineLayout,
    viewX: Float,
    missing: Set<String>,
    missingWidth: Float,
    density: Density,
    haptic: HapticFeedback,
    seekPlayer: (Long) -> Unit,
    setTime: (Long) -> Unit,
): TimelineGestures {
    val readOnly = f.clipsTrashed
    val minScale = with(density) { 1.dp.toPx() } / 1000f
    val maxScale = with(density) { 1.dp.toPx() }
    return object : TimelineGestures {
        override fun tap(contentX: Float) {
            val span = shown.spanAt(contentX)?.takeIf { contentX >= 0 && contentX <= shown.widthPx }
            editor.selectedId = span?.piece?.id?.takeIf { it != editor.selectedId }
        }

        override fun panStart() {
            player.pause()
            player.setScrubbingModeEnabled(true)
            dragX = shown.xOf(timeMs)
            panRaw = dragX
        }

        override fun pan(dx: Float) {
            val raw = ((panRaw ?: dragX ?: shown.xOf(timeMs)) - dx).coerceIn(0f, shown.widthPx)
            panRaw = raw
            var x = raw
            val snapPx = with(density) { 8.dp.toPx() }
            val edge = shown.edges.firstOrNull { abs(it - x) < snapPx }
            if (edge != null) {
                if (snapEdge != edge) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                x = edge
            }
            snapEdge = edge
            moveTo(x)
        }

        override fun glide(dx: Float): Boolean {
            val raw = (panRaw ?: dragX ?: shown.xOf(timeMs)) - dx
            val x = raw.coerceIn(0f, shown.widthPx)
            panRaw = x
            snapEdge = null
            moveTo(x)
            return x == raw
        }

        private fun moveTo(x: Float) {
            dragX = x
            timeMs = shown.timeAt(x)
            seekPlayer(timeMs)
        }

        override fun zoom(factor: Float) {
            val next = (pxPerMs * factor).coerceIn(minScale, maxScale)
            // Keep panning from the same time: the drag position in the new scale.
            dragX = dragX?.let { TimelineLayout(shown.spans.map { s -> s.piece }, missing, next, missingWidth).xOf(timeMs) }
            panRaw = dragX
            pxPerMs = next
        }

        override fun panEnd() {
            dragX = null
            panRaw = null
            snapEdge = null
            player.setScrubbingModeEnabled(false)
        }

        override fun longPress(contentX: Float, screenX: Float) {
            if (readOnly) return
            val span = shown.spanAt(contentX) ?: return
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            player.pause()
            editor.selectedId = null
            reorder = Reorder(span.piece.id, shown.spans.indexOf(span), screenX)
        }

        override fun longMove(screenX: Float) {
            reorder?.fingerX = screenX
        }

        override fun longEnd() {
            val r = reorder ?: return
            val target = r.target(f.clips.size, with(density) { TILE_STEP.toPx() })
            reorder = null
            editor.apply { FilmchenEdit.move(it, r.id, target) }
            setTime(0)
        }

        override fun handleStart(left: Boolean) {
            if (readOnly) return
            val p = editor.selected ?: return
            if (p.uri in missing) return
            player.pause()
            trim = TrimDrag(p.id, left, p.startMs, p.outMs, viewX, p.uri, if (left) p.startMs else p.outMs)
        }

        override fun handleDrag(dx: Float) {
            val t = trim ?: return
            val accumPx = t.accumPx + dx
            // The way on screen is film time; the piece's range is clip time.
            val deltaMs = (accumPx / pxPerMs * (f.clips.firstOrNull { it.id == t.id }?.playbackRate ?: 1.0)).toLong()
            // Each handle moves only its own end; the other stays put.
            val next = if (t.left) {
                FilmchenEdit.trim(f, t.id, minOf(t.start0 + deltaMs, t.end0 - FilmchenEdit.MIN_PIECE_MS), t.end0)
            } else {
                FilmchenEdit.trim(f, t.id, t.start0, maxOf(t.end0 + deltaMs, t.start0 + FilmchenEdit.MIN_PIECE_MS))
            }
            val p = next.clips.first { it.id == t.id }
            // The left handle moves the piece's start (a photo's: shortens its hold): keep its right end where it is on screen.
            val leftShiftMs = if (p.photo) t.end0 - p.outMs else p.startMs - t.start0
            dragX = if (t.left) t.viewX0 - (leftShiftMs / p.playbackRate * pxPerMs).toFloat() else t.viewX0
            draft = next
            trim = t.copy(accumPx = accumPx, peekMs = if (t.left) p.startMs else (p.outMs - FRAME_MS).coerceAtLeast(p.startMs))
        }

        override fun handleEnd() {
            val t = trim ?: return
            val d = draft
            val x = dragX
            trim = null
            draft = null
            dragX = null
            if (d == null) return
            val p = d.clips.first { it.id == t.id }
            editor.apply { FilmchenEdit.trim(it, t.id, p.startMs, p.outMs) }
            if (x != null) pendingTime = TimelineLayout(d.clips, missing, pxPerMs, missingWidth).timeAt(x)
        }

        override fun trimTo(id: String, left: Boolean, clipMs: Long): Boolean {
            val p = editor.filmchen.clips.firstOrNull { it.id == id } ?: return false
            if (readOnly || p.uri in missing) return false
            val range = p.trimmedTo(left, clipMs) ?: return false
            player.pause()
            return editor.apply { FilmchenEdit.trim(it, id, range.first, range.last) }
        }
    }
}

/** Sorting: the tile row scrolls when the finger nears an edge. */
@Composable
internal fun ReorderAutoScroll(reorder: Reorder?) {
    val density = LocalDensity.current
    val screenWidth = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    LaunchedEffect(reorder) {
        val r = reorder ?: return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val speed = with(density) { 6.dp.toPx() }
        while (true) {
            withFrameMillis { }
            if (r.fingerX < edge) r.shift += speed else if (r.fingerX > screenWidth - edge) r.shift -= speed
        }
    }
}

/** A trim handle on the move: the piece's range when it started, the view then, the way so far, the frame to show. */
internal data class TrimDrag(
    val id: String,
    val left: Boolean,
    val start0: Long,
    val end0: Long,
    val viewX0: Float,
    val peekUri: String,
    val peekMs: Long,
    val accumPx: Float = 0f,
)

internal const val FRAME_MS = 33L // about one frame, for the trim peek and a missing clip; ‹ › use the clip's rate
