package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.annotation.StringRes
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlin.math.roundToLong

/** How far one TalkBack step moves a piece's end, in film time. */
internal const val TRIM_STEP_MS = 500L

/** [TRIM_STEP_MS] in the clip's own time. */
internal val FilmchenClip.trimStepMs: Long get() = (TRIM_STEP_MS * playbackRate).roundToLong().coerceAtLeast(1)

/**
 * Where a piece's start ([left]) or end may lie in its clip; null if it cannot be trimmed there: the clip's length is
 * unknown or too short, or it is a photo's start (a photo only stands shorter or longer, which its end sets).
 */
internal fun FilmchenClip.trimRange(left: Boolean): LongRange? = when {
    photo -> if (left) null else FilmchenEdit.MIN_HOLD_MS..FilmchenEdit.MAX_HOLD_MS
    durationMs < FilmchenEdit.MIN_PIECE_MS -> null
    left -> 0L..(outMs - FilmchenEdit.MIN_PIECE_MS).coerceAtLeast(0)
    else -> (startMs + FilmchenEdit.MIN_PIECE_MS).coerceAtMost(durationMs)..durationMs
}

/** The piece's new range with one end put at [clipMs], as far as it goes; null if nothing changes. */
internal fun FilmchenClip.trimmedTo(left: Boolean, clipMs: Long): LongRange? {
    val end = trimRange(left)?.let { clipMs.coerceIn(it) } ?: return null
    if (end == if (left) startMs else outMs) return null
    return if (left) end..outMs else startMs..end
}

/** What TalkBack offers on a piece instead of dragging its handles. */
internal enum class TrimStep(val left: Boolean, private val sign: Int, @param:StringRes val label: Int) {
    START_SHORTER(true, 1, R.string.filmchen_editor_start_shorter),
    START_LONGER(true, -1, R.string.filmchen_editor_start_longer),
    END_SHORTER(false, -1, R.string.filmchen_editor_end_shorter),
    END_LONGER(false, 1, R.string.filmchen_editor_end_longer),
    ;

    /** Where this step puts the end of [piece] in its clip; null if there is nothing left to move. */
    fun target(piece: FilmchenClip): Long? {
        val to = (if (left) piece.startMs else piece.outMs) + sign * piece.trimStepMs
        return piece.trimmedTo(left, to)?.let { if (left) it.first else it.last }
    }
}

/**
 * Left edge of a handle's touch area ([touch] wide around the [bar]): evenly around the bar, on a narrow piece further
 * out, so the areas of its two handles meet in the middle and never overlap.
 */
internal fun handleTouchX(pieceX: Float, pieceWidth: Float, left: Boolean, bar: Float, touch: Float): Float {
    val inside = minOf((touch + bar) / 2, pieceWidth / 2)
    return if (left) pieceX + inside - touch else pieceX + pieceWidth - inside
}
