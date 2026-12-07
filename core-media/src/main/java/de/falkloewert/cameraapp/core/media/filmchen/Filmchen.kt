package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.serialization.Serializable

/** One recorded or imported clip; [uri] is the MediaStore content URI string. */
@Serializable
data class FilmchenClip(val uri: String, val addedAt: Long, val durationMs: Long = 0)

/** [folder] is unique and doubles as id; [deletedAt] set = in the trash. */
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
) {
    val totalDurationMs: Long get() = clips.sumOf { it.durationMs }
}

/** Where the next video goes: [enabled] false = normal saving; [folder] null while enabled = a new Filmchen. */
@Serializable
data class FilmchenTarget(val enabled: Boolean = false, val folder: String? = null)
