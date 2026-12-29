package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import kotlin.math.roundToLong

/**
 * Px per ms at which a film of [totalMs] fills [roomPx], within [range]: a long one keeps running out of the view. The
 * piece [pieceMs] just changed is at least [minPiecePx] wide, so it can still be seen and tapped.
 */
internal fun fittingScale(totalMs: Long, roomPx: Float, range: ClosedFloatingPointRange<Float>, pieceMs: Long = 0, minPiecePx: Float = 0f): Float {
    if (totalMs <= 0L) return range.start
    val piece = if (pieceMs > 0L) minPiecePx / pieceMs else 0f
    return maxOf(roomPx / totalMs, piece).coerceIn(range)
}

/**
 * Where the pieces sit on the timeline: as wide as they are long ([pxPerMs]), one after the other. A missing piece
 * ([missingUris]) keeps its exact cut length ([FilmchenClip.filmMs]) so playback never skips it and nothing shifts
 * once it is restored (#113).
 * ponytail: a video that went missing before its length was ever known has `filmMs == 0` and falls back to
 * [missingWidthPx] with 0 ms until restored.
 * [timed] (spans with `filmMs > 0`) is the single source of truth for the preview player's playlist indices.
 */
class TimelineLayout(
    pieces: List<FilmchenClip>,
    missingUris: Set<String>,
    val pxPerMs: Float,
    missingWidthPx: Float,
) {
    data class Span(val piece: FilmchenClip, val x: Float, val width: Float, val startMs: Long, val missing: Boolean) {
        val endMs: Long get() = startMs + piece.filmMs
        val right: Float get() = x + width

        /** [timeMs] or the nearest time inside this piece; its end belongs to the next one. */
        fun inside(timeMs: Long): Long = timeMs.coerceIn(startMs, maxOf(startMs, endMs - 1))

        /** The piece's tempo in the preview player: a missing placeholder already has [FilmchenClip.filmMs] as its item duration. */
        val speeds: PieceSpeeds = if (missing) PieceSpeeds.of(piece.startMs, piece.startMs + piece.filmMs, 1.0, null) else piece.speeds

        /** Where the player, which counts from the piece's start, is [offsetMs] of film into the piece, and back. */
        fun positionAt(offsetMs: Long): Long = (speeds.clipAt(offsetMs.toDouble()) - speeds.startMs).roundToLong()

        fun offsetAt(positionMs: Long): Long = speeds.filmAt((speeds.startMs + positionMs).toDouble()).roundToLong().coerceIn(0, piece.filmMs)

        /** How fast it runs at the player's [positionMs]. */
        fun rateAt(positionMs: Long): Double = speeds.rateAt((speeds.startMs + positionMs).toDouble())
    }

    val spans: List<Span>
    val widthPx: Float
    val totalMs: Long

    init {
        var x = 0f
        var t = 0L
        spans = pieces.map { p ->
            val missing = p.uri in missingUris
            val w = if (p.filmMs > 0L) p.filmMs * pxPerMs else missingWidthPx
            Span(p, x, w, t, missing).also {
                x += w
                t += p.filmMs
            }
        }
        widthPx = x
        totalMs = t
    }

    /** Spans that have a positive duration in the film and form the preview player's 1:1 playlist. */
    val timed: List<Span> get() = spans.filter { it.piece.filmMs > 0L }

    /** The playhead's x for a film time; a boundary belongs to the next timed piece. */
    fun xOf(timeMs: Long): Float {
        val span = spans.firstOrNull { it.piece.filmMs > 0L && timeMs < it.endMs } ?: return widthPx
        return span.x + (timeMs - span.startMs).coerceAtLeast(0) * pxPerMs
    }

    fun spanAt(x: Float): Span? = spans.firstOrNull { x >= it.x && x < it.right } ?: spans.lastOrNull()?.takeIf { x >= it.right && x <= widthPx }

    /** Film time under [x]; a 0-ms piece has none and reads as its start. */
    fun timeAt(x: Float): Long {
        val span = spanAt(x.coerceIn(0f, widthPx)) ?: return 0
        if (span.piece.filmMs <= 0L) return span.startMs
        return (span.startMs + ((x - span.x) / pxPerMs).roundToLong()).coerceIn(span.startMs, span.endMs)
    }

    /** The timed piece (playable or missing placeholder) at a film time and the film-time offset within it. */
    fun timedAt(timeMs: Long): Pair<Span, Long>? {
        val list = timed
        val span = list.firstOrNull { timeMs < it.endMs } ?: list.lastOrNull() ?: return null
        return span to (timeMs - span.startMs).coerceIn(0, span.piece.filmMs)
    }

    /** Where the last piece of the clip [uri] begins, 0 if the film has none. */
    fun startOf(uri: String): Long = spans.lastOrNull { it.piece.uri == uri }?.startMs ?: 0

    /** The piece [id] if it has a time of its own: selected it plays in a loop with the line inside it (#342). */
    fun timed(id: String?): Span? = if (id == null) null else timed.firstOrNull { it.piece.id == id }

    /**
     * The film time after an edit that turned [before] into this layout: with the piece [selectedId] selected the line
     * stays on the picture it was on, or at least inside that piece.
     */
    fun timeAfter(before: TimelineLayout, selectedId: String?, timeMs: Long): Long {
        val now = timed(selectedId) ?: return timeMs.coerceAtMost(totalMs)
        val old = before.timed(selectedId)?.takeIf { timeMs in it.startMs until it.endMs } ?: return now.inside(timeMs)
        val clipMs = old.speeds.clipAt((timeMs - old.startMs).toDouble())
        return now.inside(now.startMs + now.speeds.filmAt(clipMs).roundToLong())
    }

    /** Piece boundaries in px, for snapping. */
    val edges: List<Float> get() = spans.map { it.x } + widthPx
}
