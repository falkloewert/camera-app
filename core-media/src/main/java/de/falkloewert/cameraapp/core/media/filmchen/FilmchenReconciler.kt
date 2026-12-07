package de.falkloewert.cameraapp.core.media.filmchen

import java.util.concurrent.TimeUnit

/** A video found under Movies/<album>/Filmchen/<folder>/ (not trashed). */
data class ScannedClip(val uri: String, val folder: String, val dateAddedMs: Long, val durationMs: Long)

object FilmchenReconciler {
    const val TRASH_DAYS = 30

    /**
     * Brings manifests in line with the clips on disk, e.g. after a crash before the manifest was written, or for a
     * folder without a manifest. Returns only the changed or new Filmchen (with updatedAt = now). Rules:
     * - known folder, not deleted: append clips whose uri is not in the manifest, ordered by dateAddedMs; fill
     *   durationMs of known clips that have 0.
     * - deleted Filmchen (deletedAt != null): never changed.
     * - folder without manifest: new Filmchen, createdAt = earliest dateAddedMs, dayIndex from parseFolder if it
     *   parses, else customName = folder.
     * - clips in the manifest that are missing on disk are kept (they may be imported from elsewhere).
     */
    fun reconcile(existing: List<Filmchen>, scanned: List<ScannedClip>, now: Long): List<Filmchen> {
        val byFolder = existing.associateBy { it.folder }
        return scanned
            .filter { FilmchenNaming.isValidFolder(it.folder) }
            .groupBy { it.folder }
            .mapNotNull { (folder, found) ->
                val sorted = found.sortedBy { it.dateAddedMs }
                val known = byFolder[folder]
                when {
                    known == null -> newFilmchen(folder, sorted, now)
                    known.deletedAt != null -> null
                    else -> update(known, sorted, now)
                }
            }
    }

    private fun newFilmchen(folder: String, sorted: List<ScannedClip>, now: Long): Filmchen {
        val parsed = FilmchenNaming.parseFolder(folder)
        return Filmchen(
            folder = folder,
            createdAt = sorted.first().dateAddedMs,
            dayIndex = parsed?.second ?: 1,
            customName = if (parsed == null) folder else null,
            clips = sorted.distinctBy { it.uri }.map { FilmchenClip(it.uri, it.dateAddedMs, it.durationMs) },
            updatedAt = now,
        )
    }

    private fun update(known: Filmchen, sorted: List<ScannedClip>, now: Long): Filmchen? {
        val byUri = sorted.associateBy { it.uri }
        val filled = known.clips.map { clip ->
            val found = byUri[clip.uri]
            if (clip.durationMs == 0L && found != null && found.durationMs > 0) {
                clip.copy(durationMs = found.durationMs)
            } else {
                clip
            }
        }
        val knownUris = known.clips.mapTo(HashSet()) { it.uri }
        val added = sorted
            .filter { it.uri !in knownUris }
            .distinctBy { it.uri }
            .map { FilmchenClip(it.uri, it.dateAddedMs, it.durationMs) }
        if (added.isEmpty() && filled == known.clips) return null
        return known.copy(clips = filled + added, updatedAt = now)
    }

    /** Folders of deleted Filmchen whose deletedAt is more than [TRASH_DAYS] ago. */
    fun expired(existing: List<Filmchen>, now: Long): List<String> {
        val limit = TimeUnit.DAYS.toMillis(TRASH_DAYS.toLong())
        return existing.filter { f -> f.deletedAt?.let { now - it > limit } == true }.map { it.folder }
    }
}
