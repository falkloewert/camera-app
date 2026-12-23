package de.falkloewert.cameraapp.core.media.filmchen

import java.util.Locale
import kotlin.math.abs

/** The film's frame. Automatic (null in the manifest) follows the first piece: portrait 9:16, else 16:9. */
enum class FilmFormat(val key: String, val width: Int, val height: Int) {
    PORTRAIT("9:16", 9, 16),
    LANDSCAPE("16:9", 16, 9),
    SQUARE("1:1", 1, 1),
    ;

    val ratio: Float get() = width.toFloat() / height

    companion object {
        fun of(key: String?): FilmFormat? = entries.firstOrNull { it.key == key }

        /** [firstPortrait] of the first piece whose clip is there; null (none) = portrait. */
        fun auto(firstPortrait: Boolean?): FilmFormat = if (firstPortrait == false) LANDSCAPE else PORTRAIT
    }
}

/**
 * The editor's changes, each a pure Filmchen -> Filmchen; pieces are addressed by id. Nothing here touches the clips
 * themselves (non-destructive). An unknown id leaves the Filmchen unchanged.
 */
object FilmchenEdit {
    /** Shortest piece trimming leaves. */
    const val MIN_PIECE_MS = 200L

    /** A split needs this much on both sides, so no piece gets shorter than trimming allows. */
    const val MIN_SPLIT_MS = MIN_PIECE_MS

    /** How long a photo stands in the film: new photos [DEFAULT_HOLD_MS], set in [HOLD_STEP_MS] steps within the bounds. */
    const val DEFAULT_HOLD_MS = 3_000L
    const val MIN_HOLD_MS = 500L
    const val MAX_HOLD_MS = 10_000L
    const val HOLD_STEP_MS = 100L

    /** Splits the piece at [atMs] (time within its clip); null if too close to an end or a photo. */
    fun split(f: Filmchen, id: String, atMs: Long): Filmchen? {
        val i = f.clips.indexOfFirst { it.id == id }
        if (i < 0) return null
        val piece = f.clips[i]
        if (piece.photo) return null
        if (atMs - piece.startMs < MIN_SPLIT_MS || piece.outMs - atMs < MIN_SPLIT_MS) return null
        val first = piece.copy(endMs = atMs)
        val second = piece.copy(id = nextId(f), startMs = atMs)
        return f.copy(clips = f.clips.toMutableList().apply { set(i, first); add(i + 1, second) })
    }

    /**
     * New range within the clip: the start wins, the end keeps at least [MIN_PIECE_MS] behind it. Pieces of an
     * unknown or too short clip stay as they are. A photo's handles set its hold time ([setHold]).
     */
    fun trim(f: Filmchen, id: String, startMs: Long, endMs: Long): Filmchen = update(f, id) { p ->
        if (p.photo) return@update p.held(endMs - startMs)
        if (p.durationMs < MIN_PIECE_MS) return@update p
        val start = startMs.coerceIn(0, p.durationMs - MIN_PIECE_MS)
        val end = endMs.coerceIn(start + MIN_PIECE_MS, p.durationMs)
        p.copy(startMs = start, endMs = end.takeIf { it < p.durationMs })
    }

    fun move(f: Filmchen, id: String, toIndex: Int): Filmchen {
        val i = f.clips.indexOfFirst { it.id == id }
        if (i < 0) return f
        val list = f.clips.toMutableList()
        val piece = list.removeAt(i)
        list.add(toIndex.coerceIn(0, list.size), piece)
        return f.copy(clips = list)
    }

    fun remove(f: Filmchen, id: String): Filmchen {
        val i = f.clips.indexOfFirst { it.id == id }
        if (i < 0) return f
        val removed = RemovedPiece(f.clips[i], afterId = f.clips.getOrNull(i - 1)?.id)
        return f.copy(clips = f.clips.filterIndexed { k, _ -> k != i }, removed = f.removed + removed)
    }

    /** Back behind the piece it followed; first again if it was first; at the end if that piece is gone. */
    fun restore(f: Filmchen, id: String): Filmchen {
        val r = f.removed.firstOrNull { it.piece.id == id } ?: return f
        val index = when (val after = r.afterId) {
            null -> 0
            else -> f.clips.indexOfFirst { it.id == after }.let { if (it < 0) f.clips.size else it + 1 }
        }
        return f.copy(clips = f.clips.toMutableList().apply { add(index, r.piece) }, removed = f.removed - r)
    }

    /** A photo has no sound to switch. */
    fun setMuted(f: Filmchen, id: String, muted: Boolean): Filmchen = update(f, id) { if (it.photo) it else it.copy(muted = muted) }

    /** A photo's hold time, rounded to [HOLD_STEP_MS] within [MIN_HOLD_MS]..[MAX_HOLD_MS]; videos stay as they are. */
    fun setHold(f: Filmchen, id: String, holdMs: Long): Filmchen = update(f, id) { if (it.photo) it.held(holdMs) else it }

    /** Tempo scale of a video piece: the playback rate in the film (below 1 = slower, above 1 = faster). */
    val RATES = listOf(0.2, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0, 5.0, 10.0, 20.0)

    /** Tolerance for comparing rates picked from [RATES]. */
    const val RATE_TOLERANCE = 1e-6

    /** From this rate on the sound turns off automatically (10x, 20x). */
    const val MUTE_FROM_RATE = 10.0

    /** Old manifest `speed` values: 2 = twice slower (0.5x), 3 and above = three times slower (1/3x). */
    const val LEGACY_RATE_TWICE_SLOWER = 0.5
    val LEGACY_RATE_THREE_TIMES_SLOWER = 1.0 / 3.0

    /**
     * The playback rate a stored piece uses: [rate] when set (sane and within 0.2..20, otherwise 1x), else derived
     * from the old [speed] (1 = 1x, 2 = 0.5x, 3 and above = 1/3x, as the old clamp read them).
     */
    fun effectiveRate(rate: Double?, speed: Int): Double = when {
        rate != null -> if (!rate.isFinite() || rate <= 0.0) 1.0 else rate.coerceIn(RATES.first(), RATES.last())
        speed <= 1 -> 1.0
        speed == 2 -> LEGACY_RATE_TWICE_SLOWER
        else -> LEGACY_RATE_THREE_TIMES_SLOWER
    }

    /** The rate as shown on the scale: [RATES] exact to two decimals, e.g. "0.5x", "1x", old 1/3 as "0.33x". */
    fun rateText(rate: Double): String {
        val number = String.format(Locale.US, "%.2f", rate).trimEnd('0').trimEnd('.')
        return (number.ifEmpty { "0" }) + "x"
    }

    private fun crossedIntoSilentRegion(from: Double, to: Double): Boolean {
        val intoSlow = from >= 1.0 - RATE_TOLERANCE && to < 1.0 - RATE_TOLERANCE
        val intoHigh = from < MUTE_FROM_RATE - RATE_TOLERANCE && to >= MUTE_FROM_RATE - RATE_TOLERANCE
        return intoSlow || intoHigh
    }

    /**
     * Sets the piece's tempo, a rate from [RATES] ([rate] not on the scale = unchanged; photos stay; same effective
     * rate = unchanged, so an old 0.5x stays as it is). Entering the slow region (from 1x or faster) or reaching
     * [MUTE_FROM_RATE] turns the sound off (it would sound wrong); from there the Sound button decides and a later
     * change of tempo leaves it as it is, so nobody's own choice is overwritten.
     */
    fun setRate(f: Filmchen, id: String, rate: Double): Filmchen = update(f, id) { p ->
        val next = RATES.firstOrNull { abs(it - rate) < RATE_TOLERANCE }
        if (p.photo || next == null || abs(p.playbackRate - next) < RATE_TOLERANCE) {
            p
        } else {
            p.copy(rate = next, speed = 1, muted = p.muted || crossedIntoSilentRegion(p.playbackRate, next))
        }
    }

    /** Null = off. */
    fun setStabilize(f: Filmchen, id: String, level: StabilizeLevel?): Filmchen =
        update(f, id) { if (it.photo) it else it.copy(stabilize = level != null, stabilizeStrong = level == StabilizeLevel.STRONG) }

    /** "Leichter Zoom" of a photo. */
    fun setZoom(f: Filmchen, id: String, zoom: Boolean): Filmchen = update(f, id) { if (it.photo) it.copy(zoom = zoom) else it }

    /** Scale of "Leichter Zoom" at the end of the photo's hold time; it starts at 1 and grows evenly. */
    const val ZOOM_END_SCALE = 1.18f

    /** Scale of "Leichter Zoom" at [fraction] (0..1) of the photo's hold time, the same in preview and export. */
    fun zoomAt(fraction: Float): Float = 1f + (ZOOM_END_SCALE - 1f) * fraction.coerceIn(0f, 1f)

    /** A new photo piece at the default hold time. */
    fun photoPiece(uri: String, addedAt: Long, imported: Boolean = false) =
        FilmchenClip(uri, addedAt, endMs = DEFAULT_HOLD_MS, imported = imported, photo = true)

    private fun FilmchenClip.held(holdMs: Long): FilmchenClip {
        val rounded = (holdMs + HOLD_STEP_MS / 2) / HOLD_STEP_MS * HOLD_STEP_MS
        return copy(startMs = 0, endMs = rounded.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS))
    }

    fun setFit(f: Filmchen, id: String, fit: Boolean): Filmchen = update(f, id) { it.copy(fit = fit) }

    fun setFormat(f: Filmchen, format: FilmFormat?): Filmchen = f.copy(format = format?.key)

    /** Appends gallery videos as whole pieces and gallery photos at their hold time. */
    fun add(f: Filmchen, clips: List<FilmchenClip>): Filmchen {
        var g = f
        clips.forEach { g = g.copy(clips = g.clips + it.copy(id = nextId(g))) }
        return g
    }

    private fun update(f: Filmchen, id: String, change: (FilmchenClip) -> FilmchenClip): Filmchen =
        f.copy(clips = f.clips.map { if (it.id == id) change(it) else it })

    private fun nextId(f: Filmchen): String =
        "p" + (((f.clips + f.removed.map { it.piece }).maxOfOrNull { it.id.removePrefix("p").toIntOrNull() ?: 0 } ?: 0) + 1)
}
