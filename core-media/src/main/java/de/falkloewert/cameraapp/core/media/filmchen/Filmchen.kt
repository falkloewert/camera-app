package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.serialization.Serializable

/**
 * One piece ("Stück") of the film: a range of a clip. [uri] is the clip's content URI (MediaStore, or the photo
 * picker's for [imported] gallery videos); several pieces may share it after a split. [endMs] null = to the end.
 * [id] is unique within its Filmchen, empty only until [Filmchen.withIds] runs (old manifests, the reconciler).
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
) {
    val outMs: Long get() = endMs ?: durationMs
    val lengthMs: Long get() = (outMs - startMs).coerceAtLeast(0)
}

/** A piece taken out of the film; it goes back behind [afterId] if that piece is still there, else to the end. */
@Serializable
data class RemovedPiece(val piece: FilmchenClip, val afterId: String? = null)

/**
 * [folder] is unique and doubles as id; [deletedAt] set = in the trash. [format] null = automatic (follows the
 * first piece), else a [FilmFormat.key]; unknown values read as automatic.
 */
@Serializable
data class Filmchen(
    val folder: String,
    val createdAt: Long, // epoch ms
    val dayIndex: Int = 1, // n of "(n)" for several Filmchen started the same day
    val customName: String? = null,
    val clips: List<FilmchenClip> = emptyList(),
    val updatedAt: Long,
    val exportedAt: Long? = null,
    val deletedAt: Long? = null,
    val removed: List<RemovedPiece> = emptyList(),
    val format: String? = null,
) {
    val totalDurationMs: Long get() = clips.sumOf { it.lengthMs }

    /** Distinct clips in the film (pieces of a split clip count once). */
    val clipCount: Int get() = clips.distinctBy { it.uri }.size

    /** Every clip URI the Filmchen knows, in the film or removed. */
    val allUris: Set<String> get() = clips.mapTo(LinkedHashSet()) { it.uri }.apply { removed.mapTo(this) { it.piece.uri } }

    /** Own recordings only, never imported gallery videos: what deleting moves to the system trash. */
    val ownRecordings: List<String>
        get() = (clips + removed.map { it.piece }).filter { !it.imported }.map { it.uri }.distinct()

    /** Gives pieces without an id the next free "p<n>"; deterministic, so a reload yields the same ids. */
    fun withIds(): Filmchen {
        val pieces = clips + removed.map { it.piece }
        if (pieces.none { it.id.isEmpty() }) return this
        var next = pieces.maxOfOrNull { it.id.removePrefix("p").toIntOrNull() ?: 0 } ?: 0
        fun FilmchenClip.ided() = if (id.isEmpty()) copy(id = "p${++next}") else this
        return copy(clips = clips.map { it.ided() }, removed = removed.map { it.copy(piece = it.piece.ided()) })
    }

    /** Same film, ignoring when it was saved. */
    fun sameContent(other: Filmchen): Boolean = copy(updatedAt = 0) == other.copy(updatedAt = 0)
}

/** Where the next video goes: [enabled] false = normal saving; [folder] null while enabled = a new Filmchen. */
@Serializable
data class FilmchenTarget(val enabled: Boolean = false, val folder: String? = null)
