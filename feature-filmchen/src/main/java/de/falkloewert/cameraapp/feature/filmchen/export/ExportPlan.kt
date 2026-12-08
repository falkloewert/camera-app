package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.feature.filmchen.editor.ClipInfo
import kotlin.math.max

/** One piece as it goes into an export: a range of a readable clip. [endMs] null = to the clip's end. */
data class ExportPiece(
    val uri: String,
    val startMs: Long,
    val endMs: Long?,
    val lengthMs: Long,
    val muted: Boolean,
    val fit: Boolean,
)

/**
 * What one export writes, fixed before it starts: the playable pieces in film order (pieces of missing clips are
 * skipped, as in the editor's playback), the film's frame in 1080p, where the files go ([subfolder] below the
 * album, [names] one per output file) and the [content] it is made from ([Filmchen.exportKey]). [cuts] = the
 * clips for editing apps, one file per piece and the picture as recorded; else one film. [replaces] are the files
 * of the last export of this kind.
 */
data class ExportPlan(
    val folder: String,
    val cuts: Boolean,
    val pieces: List<ExportPiece>,
    val format: FilmFormat,
    val skipped: Int,
    val content: String,
    val subfolder: String?,
    val names: List<String>,
    val replaces: List<String>,
) {
    val totalMs: Long get() = pieces.sumOf { it.lengthMs }

    /** Output frame of the film, the short side [SHORT_SIDE]. */
    val width: Int get() = if (format.width >= format.height) SHORT_SIDE * format.width / format.height else SHORT_SIDE
    val height: Int get() = if (format.height > format.width) SHORT_SIDE * format.height / format.width else SHORT_SIDE

    /** 1-based number of the piece being written at [fraction] of the film's time. */
    fun pieceAt(fraction: Float): Int {
        val at = (fraction.coerceIn(0f, 1f) * totalMs).toLong()
        var end = 0L
        pieces.forEachIndexed { i, p ->
            end += p.lengthMs
            if (at < end) return i + 1
        }
        return pieces.size
    }

    companion object {
        const val SHORT_SIDE = 1080
        const val CUTS_ROOT = "Schnitt-Apps"

        /**
         * [infos] of every clip of [f], null = missing; a piece whose clip is missing or has no known length is
         * skipped, as the editor does. [all] for names that must not clash.
         */
        fun of(f: Filmchen, cuts: Boolean, infos: Map<String, ClipInfo?>, all: List<Filmchen>): ExportPlan {
            val pieces = f.clips.mapNotNull { p ->
                val info = infos[p.uri] ?: return@mapNotNull null
                val duration = if (p.durationMs > 0) p.durationMs else info.durationMs
                val length = (p.endMs ?: duration) - p.startMs
                if (length <= 0) null else ExportPiece(p.uri, p.startMs, p.endMs, length, p.muted, p.fit)
            }
            val format = FilmFormat.of(f.format) ?: FilmFormat.auto(pieces.firstOrNull()?.let { infos[it.uri]?.portrait })
            return ExportPlan(
                folder = f.folder,
                cuts = cuts,
                pieces = pieces,
                format = format,
                skipped = f.clips.size - pieces.size,
                content = f.exportKey(),
                subfolder = if (cuts) "$CUTS_ROOT/${uniqueName(f, all)}" else null,
                names = if (cuts) pieces.indices.map { cutFile(it, pieces.size) } else listOf(uniqueName(f, all) + ".mp4"),
                replaces = (if (cuts) f.cuts else f.film)?.uris.orEmpty(),
            )
        }

        /** The Filmchen's own name for files, else "Filmchen <folder>"; never a hidden file or a path. */
        fun baseName(f: Filmchen): String {
            val own = f.customName?.let(MediaNaming::sanitize)?.trimStart('.', ' ')
            return if (own.isNullOrEmpty()) "Filmchen ${f.folder}" else own
        }

        /**
         * Name of the film and of the clips' folder: the name, plus the Filmchen's folder when another one has the
         * same name (the gallery ignores case), so two Filmchen never replace or mix each other's files.
         */
        fun uniqueName(f: Filmchen, all: List<Filmchen>): String {
            val name = baseName(f)
            val clash = all.any { it.folder != f.folder && baseName(it).equals(name, ignoreCase = true) }
            return if (clash) "$name (${f.folder})" else name
        }

        /** "01.mp4" …, with as many digits as the count needs, at least two. */
        fun cutFile(index: Int, count: Int): String = "%0${max(2, count.toString().length)}d.mp4".format(index + 1)
    }
}
