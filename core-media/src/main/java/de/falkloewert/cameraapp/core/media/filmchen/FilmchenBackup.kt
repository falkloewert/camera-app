package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * "Filmchen-Sicherung": a copy of every manifest, the recording target and the settings, kept in the shared storage
 * so it outlives an uninstall (the app's own files do not). Only a mirror: the app's files stay the truth, the
 * backup is read only to bring Filmchen back after a reinstall ([mergeInto]). [settings] are the app's stored
 * settings as their string keys and values.
 */
@Serializable
data class FilmchenBackup(
    val version: Int = VERSION,
    val savedAt: Long,
    val filmchen: List<Filmchen>,
    val target: FilmchenTarget = FilmchenTarget(),
    val settings: Map<String, String> = emptyMap(),
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    /**
     * What a reinstalled app takes over, minus the Filmchen whose trash time is over: each Filmchen whose folder it has
     * no manifest for; for a folder it has one for (it recorded into the old folder before taking over), the backup's
     * with the pieces only the app's manifest knows appended, unless either is deleted (then the app's stays). The
     * target only while the app has none of its own and its Filmchen is there and not deleted. [existing] are the app's manifests now,
     * [target] its target. Returns what is to be saved.
     */
    fun mergeInto(existing: List<Filmchen>, target: FilmchenTarget, now: Long): Taken {
        val have = existing.associateBy { it.folder }
        val expired = FilmchenReconciler.expired(filmchen, now).toSet()
        val taken = filmchen.filter { it.folder !in expired && FilmchenNaming.isValidFolder(it.folder) }
            .distinctBy { it.folder }
            .mapNotNull { old ->
                val mine = have[old.folder] ?: return@mapNotNull old
                if (old.deletedAt != null || mine.deletedAt != null) return@mapNotNull null
                // Their ids may clash with the backup's: Filmchen.withIds gives them new ones.
                val added = mine.clips.filter { it.uri !in old.allUris }.map { it.copy(id = "") }
                val addedRemoved = mine.removed.filter { it.piece.uri !in old.allUris }
                    .map { it.copy(piece = it.piece.copy(id = "")) }
                // Active clips recorded into a previously clip-trashed folder lift the lock so they remain editable.
                old.copy(
                    clips = old.clips + added,
                    removed = old.removed + addedRemoved,
                    clipsTrashedAt = if (added.isNotEmpty()) null else old.clipsTrashedAt,
                    updatedAt = maxOf(old.updatedAt, mine.updatedAt),
                )
            }
        // A deleted or clip-trashed Filmchen is no target: it cannot take new recordings as-is.
        val folders = (have + taken.associateBy { it.folder }).values
            .filter { it.deletedAt == null && !it.clipsTrashed }
            .mapTo(HashSet()) { it.folder }
        val untouched = target == FilmchenTarget()
        val takenTarget = this.target.takeIf { untouched && (it.folder == null || it.folder in folders) }
        return Taken(taken, takenTarget)
    }

    /** [target] null = the app keeps its own. */
    data class Taken(val filmchen: List<Filmchen>, val target: FilmchenTarget?)

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "Filmchen-Sicherung.json"

        /** Null for anything that is not a backup (a wrong file picked, cut off while written). */
        fun decode(text: String): FilmchenBackup? = try {
            json.decodeFromString(serializer(), text)
        } catch (_: Exception) {
            null
        }

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
