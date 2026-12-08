package de.falkloewert.cameraapp.core.media.filmchen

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

    /** Splits the piece at [atMs] (time within its clip); null if too close to an end. */
    fun split(f: Filmchen, id: String, atMs: Long): Filmchen? {
        val i = f.clips.indexOfFirst { it.id == id }
        if (i < 0) return null
        val piece = f.clips[i]
        if (atMs - piece.startMs < MIN_SPLIT_MS || piece.outMs - atMs < MIN_SPLIT_MS) return null
        val first = piece.copy(endMs = atMs)
        val second = piece.copy(id = nextId(f), startMs = atMs)
        return f.copy(clips = f.clips.toMutableList().apply { set(i, first); add(i + 1, second) })
    }

    /**
     * New range within the clip: the start wins, the end keeps at least [MIN_PIECE_MS] behind it. Pieces of an
     * unknown or too short clip stay as they are.
     */
    fun trim(f: Filmchen, id: String, startMs: Long, endMs: Long): Filmchen = update(f, id) { p ->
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

    fun setMuted(f: Filmchen, id: String, muted: Boolean): Filmchen = update(f, id) { it.copy(muted = muted) }

    fun setFit(f: Filmchen, id: String, fit: Boolean): Filmchen = update(f, id) { it.copy(fit = fit) }

    fun setFormat(f: Filmchen, format: FilmFormat?): Filmchen = f.copy(format = format?.key)

    /** Appends gallery videos as whole pieces. */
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
