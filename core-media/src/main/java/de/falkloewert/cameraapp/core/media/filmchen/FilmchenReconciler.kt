package de.falkloewert.cameraapp.core.media.filmchen

import java.util.concurrent.TimeUnit

/** A video found under Movies/<album>/Filmchen/<folder>/ or a [photo] under Pictures/<album>/Filmchen/<folder>/ (not trashed). */
data class ScannedClip(val uri: String, val folder: String, val dateAddedMs: Long, val durationMs: Long, val photo: Boolean = false) {
    fun piece(): FilmchenClip = if (photo) FilmchenEdit.photoPiece(uri, dateAddedMs) else FilmchenClip(uri, dateAddedMs, durationMs)
}

object FilmchenReconciler {
    const val TRASH_DAYS = 30

    /**
     * Brings manifests in line with the clips on disk, e.g. after a crash before the manifest was written, or for a
     * folder without a manifest. Returns only the changed or new Filmchen (with updatedAt = now). Rules:
     * - known folder, not deleted: append clips whose uri is neither in the film nor removed from it, ordered by
     *   dateAddedMs; fill durationMs of known pieces (in the film or removed) that have 0, and turn a piece the
     *   scan finds to be a photo into one.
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
            clips = sorted.distinctBy { it.uri }.map { it.piece() },
            updatedAt = now,
        )
    }

    private fun update(known: Filmchen, sorted: List<ScannedClip>, now: Long): Filmchen? {
        val byUri = sorted.associateBy { it.uri }
        fun FilmchenClip.filled(): FilmchenClip {
            val found = byUri[uri]
            return when {
                found == null -> this
                // Added before the scan saw it and taken for a video: a photo without a length.
                found.photo && !photo -> copy(photo = true, durationMs = 0, startMs = 0, endMs = FilmchenEdit.DEFAULT_HOLD_MS)
                durationMs == 0L && found.durationMs > 0 -> copy(durationMs = found.durationMs)
                else -> this
            }
        }
        val filled = known.clips.map { it.filled() }
        val removed = known.removed.map { it.copy(piece = it.piece.filled()) }
        val knownUris = known.allUris
        val added = sorted
            .filter { it.uri !in knownUris }
            .distinctBy { it.uri }
            .map { it.piece() }
        if (added.isEmpty() && filled == known.clips && removed == known.removed) return null
        // A clip joining a Filmchen whose clips are in the trash (#118) lifts the lock: it is not "Clips gelöscht" any more.
        return known.copy(clips = filled + added, removed = removed, updatedAt = now, clipsTrashedAt = if (added.isEmpty()) known.clipsTrashedAt else null)
    }

    /** Folders of deleted Filmchen whose deletedAt is more than [TRASH_DAYS] ago. */
    fun expired(existing: List<Filmchen>, now: Long): List<String> {
        val limit = TimeUnit.DAYS.toMillis(TRASH_DAYS.toLong())
        return existing.filter { f -> f.deletedAt?.let { now - it > limit } == true }.map { it.folder }
    }
}
