package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import kotlin.math.roundToLong

/** How manifests, target and backup are written; unknown keys are ignored for forward compatibility. */
internal val filmchenJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * "Tempo-Bereich" of a video piece (#222): the piece runs at its tempo only from [startMs] until [endMs] (clip time), else
 * in real time. [realTimeRate] is the playback rate of the file that is real time: 1, or 4 for a slow motion that took 120
 * frames a second and is saved at 30. Kept as set when the piece is split or trimmed; what lies outside it does not count.
 */
@Serializable
data class SpeedRange(val startMs: Long, val endMs: Long, val realTimeRate: Double = 1.0)

/**
 * One piece ("Stück") of the film: a range of a clip. [uri] is the clip's content URI (MediaStore, or the photo
 * picker's for [imported] gallery videos and photos; [imported] is also set on own recordings an older version moved
 * to the album, "In Galerie" #105, which count as gallery media since); several pieces may share it after a split. [endMs] null = to
 * the end. [id] is unique within its Filmchen, empty only until [Filmchen.withIds] runs (old manifests, the
 * reconciler). A [photo] stands still for its hold time, kept as [endMs] (from 0, [durationMs] stays 0), so the
 * range, the length and [Filmchen.exportKey] work as for a video; [zoom] = "Leichter Zoom", it slowly zooms in.
 * [rate] = "Tempo": the playback rate of a video piece (1 = normal, below = slower, above = faster, [FilmchenEdit.RATES]);
 * the range stays in clip time, so [filmMs] is what the piece takes in the film. [speed] is the old whole-number
 * slow-down (1, 2, 3 = so many times slower) from manifests before #158; it is only read, [rate] wins when set.
 * With a [speedRange] the tempo holds only there; null = for the whole piece.
 */
@Serializable
data class FilmchenClip(
    val uri: String,
    val addedAt: Long,
    val durationMs: Long = 0,
    val id: String = "",
    val startMs: Long = 0,
    val endMs: Long? = null,
    val muted: Boolean = false,
    val fit: Boolean = false, // "Ganz zeigen": letterboxed instead of cropped to the film's format
    val imported: Boolean = false,
    val photo: Boolean = false,
    val zoom: Boolean = false,
    val speed: Int = 1,
    val rate: Double? = null,
    val stabilize: Boolean = false, // Motion correction in the film and the editor's preview, never in the cuts.
    val speedRange: SpeedRange? = null,
) {
    val outMs: Long get() = endMs ?: if (photo) FilmchenEdit.DEFAULT_HOLD_MS else durationMs
    val lengthMs: Long get() = (outMs - startMs).coerceAtLeast(0)

    /**
     * The tempo as set: the playback rate of the file, a photo always 1 (a stored rate on a photo does nothing). Within
     * a [speedRange] only; everything that turns clip time into film time or back uses [speeds].
     */
    val playbackRate: Double get() = if (photo) 1.0 else FilmchenEdit.effectiveRate(rate, speed)

    /** How fast the piece runs where, and with it every way between clip time and film time. */
    val speeds: PieceSpeeds get() = PieceSpeeds.of(startMs, outMs, playbackRate, speedRange.takeIf { !photo })

    /** A piece cut off wholly beside its range just runs in real time: without the range, which has no handle left in it. */
    val asSeen: FilmchenClip
        get() = speedRange?.takeIf { !photo && (it.endMs <= startMs || it.startMs >= outMs) }?.let { copy(rate = speeds.rate, speed = 1, speedRange = null) } ?: this

    /** Time in the film, rounded to ms. */
    val filmMs: Long get() = if (lengthMs == 0L) 0L else speeds.filmMs.roundToLong()
}

/** A piece taken out of the film; it goes back behind [afterId] if that piece is still there, else to the end. */
@Serializable
data class RemovedPiece(val piece: FilmchenClip, val afterId: String? = null)

/**
 * The last export of one kind: when, the [content] it was made from ([Filmchen.exportKey]) and the MediaStore
 * URIs it wrote (one film, or the numbered clips for editing apps), which the next export of that kind replaces.
 */
@Serializable
data class ExportRecord(val at: Long, val content: String, val uris: List<String>)

/**
 * [folder] is unique and doubles as id; [deletedAt] set = in the trash. [format] null = automatic (follows the
 * first piece), else a [FilmFormat.key]; unknown values read as automatic. [film] and [cuts] are the last exports
 * ("Film", "Für Schnitt-Apps"); they are not part of the content the editor saves. [clipsTrashedAt] set = the own
 * recordings went to the system trash after the export (#118, "Clips gelöscht"): the Filmchen stays "Fertig" but is
 * locked. It counts as content, so an open editor sees it as a conflict and reloads.
 */
@Serializable
data class Filmchen(
    val folder: String,
    val createdAt: Long, // epoch ms
    val dayIndex: Int = 1, // n of "(n)" for several Filmchen started the same day
    val customName: String? = null,
    val clips: List<FilmchenClip> = emptyList(),
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val removed: List<RemovedPiece> = emptyList(),
    val format: String? = null,
    val film: ExportRecord? = null,
    val cuts: ExportRecord? = null,
    val clipsTrashedAt: Long? = null,
) {
    val totalDurationMs: Long get() = clips.sumOf { it.filmMs }

    /** Distinct clips in the film (pieces of a split clip count once). */
    val clipCount: Int get() = clips.distinctBy { it.uri }.size

    /** Every piece, in the film or removed. */
    val pieces: List<FilmchenClip> get() = clips + removed.map { it.piece }

    /** Every clip URI the Filmchen knows, in the film or removed. */
    val allUris: Set<String> get() = pieces.mapTo(LinkedHashSet()) { it.uri }

    /** The same Filmchen with the clips of [moved] (old URI to new URI) under their new URI, cuts and order kept. */
    fun withUris(moved: Map<String, String>): Filmchen = if (moved.isEmpty()) this else copy(
        clips = clips.map { p -> moved[p.uri]?.let { p.copy(uri = it) } ?: p },
        removed = removed.map { r -> moved[r.piece.uri]?.let { r.copy(piece = r.piece.copy(uri = it)) } ?: r },
    )

    /**
     * Own recordings and photos only, never imported gallery media: what deleting moves to the system trash.
     */
    val ownRecordings: List<String>
        get() = pieces.filter { !it.imported }.map { it.uri }.distinct()

    /** The own clips are in the system trash while the Filmchen itself is not ([deletedAt] is the other way round). */
    val clipsTrashed: Boolean get() = clipsTrashedAt != null

    /**
     * What the Filmchen occupies: the sizes in [sizes] (by clip URI) of its own recordings, each clip once. Gallery
     * media never count (not ours), nor does a Filmchen in the trash or with trashed clips (0).
     */
    fun ownBytes(sizes: Map<String, Long>): Long =
        if (deletedAt != null || clipsTrashedAt != null) 0 else ownRecordings.sumOf { sizes[it] ?: 0 }

    /** Gives pieces without an id the next free "p<n>"; deterministic, so a reload yields the same ids. */
    fun withIds(): Filmchen {
        if (pieces.none { it.id.isEmpty() }) return this
        var next = pieces.maxOfOrNull { it.id.removePrefix("p").toIntOrNull() ?: 0 } ?: 0
        fun FilmchenClip.ided() = if (id.isEmpty()) copy(id = "p${++next}") else this
        return copy(clips = clips.map { it.ided() }, removed = removed.map { it.copy(piece = it.piece.ided()) })
    }

    /** Same film, ignoring when it was saved and what was exported. */
    fun sameContent(other: Filmchen): Boolean = withoutBookkeeping() == other.withoutBookkeeping()

    private fun withoutBookkeeping() = copy(updatedAt = 0, film = null, cuts = null)

    /**
     * What an export is made of: format and each piece's clip, range, sound, fit, zoom and tempo. Not the ids, lengths
     * or names, so filling in a length or renaming keeps a Filmchen finished. The zoom and the tempo only where set,
     * so keys of Filmchen from before photos and Tempo stay the same. The old slow tempos keep their tokens (" x2"
     * for 0.5x, " x3" for 1/3x), new rates get " r<rate>", so an already exported Filmchen stays finished.
     */
    fun exportKey(): String {
        val text = buildString {
            append(format).append('\n')
            clips.forEach {
                append(it.uri).append(' ').append(it.startMs).append(' ').append(it.endMs).append(' ').append(it.muted).append(' ').append(it.fit)
                if (it.zoom) append(" zoom")
                if (!it.photo && it.stabilize) append(" stab")
                val rate = it.speeds.rate // real time for a piece beside its range
                if (rate != 1.0) {
                    when (rate) {
                        FilmchenEdit.LEGACY_RATE_TWICE_SLOWER -> append(" x2")
                        FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER -> append(" x3")
                        else -> append(" r").append(rate)
                    }
                }
                // Only one that changes something: at real time, or around the whole piece, it does not.
                if (it.speeds.outside != null) append(" range ").append(it.speeds.from).append(' ').append(it.speeds.to).append(' ').append(it.speeds.outside)
                append('\n')
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** The newest export of either kind. */
    val lastExport: ExportRecord? get() = listOfNotNull(film, cuts).maxByOrNull { it.at }

    /** The newest export made from the content as it is now; null = changed since (or never exported). */
    val currentExport: ExportRecord?
        get() = exportKey().let { key -> listOfNotNull(film, cuts).filter { it.content == key }.maxByOrNull { it.at } }

    /** "Fertig": exported and the content is still what an export was made from. */
    val finished: Boolean get() = deletedAt == null && currentExport != null
}

/**
 * Clips that another Filmchen than [folder] still needs (a duplicate shares the files, #293): these never go to the
 * system trash with it. One in the trash or with trashed clips needs none.
 */
fun List<Filmchen>.clipsUsedBesides(folder: String): Set<String> =
    filter { it.folder != folder && it.deletedAt == null && !it.clipsTrashed }.flatMapTo(HashSet()) { it.allUris }

/** Where the next photo or video goes: [enabled] false = normal saving; [folder] null while enabled = a new Filmchen. */
@Serializable
data class FilmchenTarget(val enabled: Boolean = false, val folder: String? = null)
