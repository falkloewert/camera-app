package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import kotlin.math.roundToLong

/**
 * Where the pieces sit on the timeline: as wide as they are long ([pxPerMs]), one after the other. A piece whose
 * clip is missing ([missingUris]) gets [missingWidthPx] and no film time, playback skips it. Film time (a slowed
 * piece is longer than its range) runs over the playable pieces only, which is also the player's playlist ([playable]).
 */
class TimelineLayout(
    pieces: List<FilmchenClip>,
    missingUris: Set<String>,
    val pxPerMs: Float,
    missingWidthPx: Float,
) {
    data class Span(val piece: FilmchenClip, val x: Float, val width: Float, val startMs: Long, val missing: Boolean) {
        val endMs: Long get() = if (missing) startMs else startMs + piece.filmMs
        val right: Float get() = x + width
    }

    val spans: List<Span>
    val widthPx: Float
    val totalMs: Long

    init {
        var x = 0f
        var t = 0L
        spans = pieces.map { p ->
            val missing = p.uri in missingUris
            val w = if (missing) missingWidthPx else p.filmMs * pxPerMs
            Span(p, x, w, t, missing).also {
                x += w
                if (!missing) t += p.filmMs
            }
        }
        widthPx = x
        totalMs = t
    }

    val playable: List<Span> get() = spans.filterNot { it.missing }

    /** The playhead's x for a film time; a boundary belongs to the next piece. */
    fun xOf(timeMs: Long): Float {
        val span = spans.firstOrNull { !it.missing && timeMs < it.endMs } ?: return widthPx
        return span.x + (timeMs - span.startMs).coerceAtLeast(0) * pxPerMs
    }

    fun spanAt(x: Float): Span? = spans.firstOrNull { x >= it.x && x < it.right } ?: spans.lastOrNull()?.takeIf { x >= it.right && x <= widthPx }

    /** Film time under [x]; a missing piece has none, it reads as its start. */
    fun timeAt(x: Float): Long {
        val span = spanAt(x.coerceIn(0f, widthPx)) ?: return 0
        if (span.missing) return span.startMs
        return (span.startMs + ((x - span.x) / pxPerMs).roundToLong()).coerceIn(span.startMs, span.endMs)
    }

    /** The playable piece at a film time (the end of the film belongs to the last one) and the time within it. */
    fun playableAt(timeMs: Long): Pair<Span, Long>? {
        val list = playable
        val span = list.firstOrNull { timeMs < it.endMs } ?: list.lastOrNull() ?: return null
        return span to (timeMs - span.startMs).coerceIn(0, span.piece.filmMs)
    }

    /** Piece boundaries in px, for snapping. */
    val edges: List<Float> get() = spans.map { it.x } + widthPx
}
