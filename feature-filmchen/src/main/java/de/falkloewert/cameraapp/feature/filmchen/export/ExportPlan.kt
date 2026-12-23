package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import de.falkloewert.cameraapp.feature.filmchen.editor.ClipInfo
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * One piece as it goes into an export: a range of a readable clip. [endMs] null = to the clip's end. A [photo] stands
 * for [lengthMs], with [zoom] slowly zooming in. A video runs at [rate] in the film (1 for the clips for editing apps);
 * [lengthMs] is then its time in the film (clip range divided by [rate]), as the editor shows it.
 */
data class ExportPiece(
    val uri: String,
    val startMs: Long,
    val endMs: Long?,
    val lengthMs: Long,
    val muted: Boolean,
    val fit: Boolean,
    val photo: Boolean = false,
    val zoom: Boolean = false,
    val rate: Double = 1.0,
    val stabilize: StabilizeLevel? = null,
    val sourceLengthMs: Long = lengthMs,
)

/**
 * What one export writes, fixed before it starts: the playable pieces in film order (pieces of missing clips are
 * skipped, as in the editor's playback), the film's frame with [shortSide] (1080p, or "Beste"), where the files go
 * ([subfolder] below the album, [names] one per output file) and the [content] it is made from
 * ([Filmchen.exportKey]). [cuts] = the clips for editing apps, one file per piece and the picture as recorded; else
 * one film. [replaces] are the files of the last export of this kind. [deleteClips] ("Danach Clips löschen", off by
 * default): once the export is recorded, the Filmchen's own clips go to the trash.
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
    val shortSide: Int = SHORT_SIDE,
    val deleteClips: Boolean = false,
) {
    val totalMs: Long get() = pieces.sumOf { it.lengthMs }
    val analysisMs: Long = pieces.sumOf { if (it.stabilize != null) it.sourceLengthMs else 0L }

    /** Output frame of the film, the short side [shortSide]; even, as encoders want it. */
    val width: Int get() = if (format.width >= format.height) even(shortSide * format.width / format.height) else shortSide
    val height: Int get() = if (format.height > format.width) even(shortSide * format.height / format.width) else shortSide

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

        /** "Beste" goes up to 4K. */
        const val MAX_SHORT_SIDE = 2160
        const val CUTS_ROOT = "Schnitt-Apps"

        /**
         * Short side of the film for "Beste": the sharpest video piece of [f] (up to [MAX_SHORT_SIDE]); null when that
         * is no more than [SHORT_SIDE], then 1080p already is the best and there is no choice. Photos do not count,
         * every photo is sharper than any video.
         */
        fun bestShortSide(f: Filmchen, infos: Map<String, ClipInfo?>): Int? =
            if (f.clips.any { it.stabilizeLevel != null }) null
            else f.clips.filterNot { it.photo }.mapNotNull { infos[it.uri]?.shortSide }.maxOrNull()
                ?.coerceAtMost(MAX_SHORT_SIDE)?.let(::even)?.takeIf { it > SHORT_SIDE }

        /** Pieces of [plan] recorded below its short side, which an upscaled film shows softer. */
        fun softPieces(plan: ExportPlan, infos: Map<String, ClipInfo?>): Int =
            plan.pieces.count { (infos[it.uri]?.shortSide ?: 0) in 1 until plan.shortSide }

        private fun even(px: Int) = px / 2 * 2

        /**
         * [infos] of every clip of [f], null = missing; a piece whose clip is missing or has no known length is
         * skipped, as the editor does. [all] for names that must not clash. [shortSide] of the film, see [bestShortSide].
         */
        fun of(
            f: Filmchen,
            cuts: Boolean,
            infos: Map<String, ClipInfo?>,
            all: List<Filmchen>,
            shortSide: Int = SHORT_SIDE,
        ): ExportPlan {
            val pieces = f.clips.mapNotNull { p ->
                val info = infos[p.uri] ?: return@mapNotNull null
                if (p.photo) return@mapNotNull ExportPiece(p.uri, 0, null, p.lengthMs, muted = true, fit = p.fit, photo = true, zoom = p.zoom)
                val duration = if (p.durationMs > 0) p.durationMs else info.durationMs
                val clipLength = (p.endMs ?: duration) - p.startMs
                // The clips for editing apps keep the clip's own speed; the editing app slows it down or speeds it up itself.
                val rate = if (cuts) 1.0 else p.playbackRate
                val length = if (cuts) clipLength else (clipLength / rate).roundToLong()
                if (clipLength <= 0 || length <= 0) null else ExportPiece(
                    p.uri, p.startMs, p.endMs, length, p.muted, p.fit, rate = rate,
                    stabilize = if (cuts) null else p.stabilizeLevel, sourceLengthMs = clipLength,
                )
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
                shortSide = if (pieces.any { it.stabilize != null }) SHORT_SIDE else shortSide,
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
