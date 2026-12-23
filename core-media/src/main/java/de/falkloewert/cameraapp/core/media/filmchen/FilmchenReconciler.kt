package de.falkloewert.cameraapp.core.media.filmchen

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A video found under Movies/<album>/Filmchen/<folder>/ or a [photo] under Pictures/<album>/Filmchen/<folder>/ (not trashed). */
data class ScannedClip(
    val uri: String,
    val folder: String,
    val dateAddedMs: Long,
    val durationMs: Long,
    val photo: Boolean = false,
    val takenMs: Long? = null, // capture time from an own file name ([takenMsOfName]), null for other names
) {
    fun piece(): FilmchenClip = if (photo) FilmchenEdit.photoPiece(uri, dateAddedMs) else FilmchenClip(uri, dateAddedMs, durationMs)
}

object FilmchenReconciler {
    const val TRASH_DAYS = 30

    /** A file this much longer than its clip in the manifest: the manifest has the length of an unfinished file. */
    private const val CUT_SHORT_MS = 500L

    /**
     * Brings manifests in line with the clips on disk, e.g. after a crash before the manifest was written, or for a
     * folder without a manifest. Returns only the changed or new Filmchen (with updatedAt = now). Rules:
     * - known folder, not deleted: append clips whose uri is neither in the film nor removed from it, ordered by
     *   dateAddedMs; fill durationMs of known pieces (in the film or removed) that have 0 or are cut short, and turn a piece the
     *   scan finds to be a photo into one.
     * - deleted Filmchen (deletedAt != null): never changed, except for a clip's new URI.
     * - folder without manifest: new Filmchen from the clips no manifest knows (a duplicate may still use the clips of
     *   an expired one, #293), createdAt = earliest dateAddedMs, dayIndex from parseFolder if it
     *   parses, else customName = folder.
     * - photos taken while a video was recording are saved before it and go behind it ([joinedBy]).
     * - clips in the manifest that are missing on disk are kept (they may be imported from elsewhere).
     *   An own clip that a gallery app put back under a new URI takes its old place instead of being appended ([relinked]),
     *   in every Filmchen that uses it.
     * [present]: every clip on disk, if [scanned] is only a part of them.
     */
    fun reconcile(
        existing: List<Filmchen>,
        scanned: List<ScannedClip>,
        now: Long,
        present: Set<String> = scanned.mapTo(HashSet()) { it.uri },
    ): List<Filmchen> {
        var all = existing
        for (folder in existing.filter { it.deletedAt == null }.map { it.folder }) {
            val filmchen = all.first { it.folder == folder }
            val moved = relinked(filmchen, scanned, filmchen.allUris.filterTo(HashSet()) { it !in present }, all)
            if (moved.isNotEmpty()) all = all.map { it.withUris(moved) }
        }
        val byFolder = all.associateBy { it.folder }
        val knownUris = all.flatMapTo(HashSet()) { it.allUris }
        val byUri = scanned.associateBy { it.uri }
        val inFolder = scanned.groupBy { it.folder }
        val updated = all.mapIndexedNotNull { i, filmchen ->
            val next = if (filmchen.deletedAt != null) filmchen else update(filmchen, inFolder[filmchen.folder].orEmpty().sortedBy { it.dateAddedMs }, byUri)
            when {
                next == existing[i] -> null
                next.deletedAt != null -> next
                else -> next.copy(updatedAt = now)
            }
        }
        return updated + scanned
            .filter { it.folder !in byFolder && it.uri !in knownUris && FilmchenNaming.isValidFolder(it.folder) }
            .groupBy { it.folder }
            .map { (folder, found) -> newFilmchen(folder, found.sortedBy { it.dateAddedMs }, now) }
    }

    private fun newFilmchen(folder: String, sorted: List<ScannedClip>, now: Long): Filmchen {
        val parsed = FilmchenNaming.parseFolder(folder)
        return Filmchen(
            folder = folder,
            createdAt = sorted.first().dateAddedMs,
            dayIndex = parsed?.second ?: 1,
            customName = if (parsed == null) folder else null,
            clips = sorted.distinctBy { it.uri }.fold(emptyList()) { clips, found -> clips.joinedBy(found) },
            updatedAt = now,
        )
    }

    /** [known] with the new clips of its folder ([sorted]) and what [byUri] tells about its pieces. */
    private fun update(known: Filmchen, sorted: List<ScannedClip>, byUri: Map<String, ScannedClip>): Filmchen {
        fun FilmchenClip.filled(): FilmchenClip {
            val found = byUri[uri]
            return when {
                found == null -> this
                // Added before the scan saw it and taken for a video: a photo without a length.
                found.photo && !photo -> copy(photo = true, durationMs = 0, startMs = 0, endMs = FilmchenEdit.DEFAULT_HOLD_MS)
                // Unknown, or an own clip read while it was still being recorded (photos while filming, before 2026-12-23).
                durationMs == 0L && found.durationMs > 0 || !imported && !photo && found.durationMs > durationMs + CUT_SHORT_MS -> copy(durationMs = found.durationMs)
                else -> this
            }
        }
        val filled = known.clips.map { it.filled() }
        val removed = known.removed.map { it.copy(piece = it.piece.filled()) }
        val knownUris = known.allUris
        val added = sorted
            .filter { it.uri !in knownUris }
            .distinctBy { it.uri }
        // A clip joining a Filmchen whose clips are in the trash (#118) lifts the lock: it is not "Clips gelöscht" any more.
        return known.copy(clips = added.fold(filled) { clips, found -> clips.joinedBy(found) }, removed = removed, clipsTrashedAt = if (added.isEmpty()) known.clipsTrashedAt else null)
    }

    /**
     * [found] at the end of the film. A photo taken during a recording (#195) is in the film before the video is
     * saved: the video goes in front of the own photos at the end that are not older than its start (the time in its
     * name), else the photo would open the scene it was taken in.
     */
    private fun List<FilmchenClip>.joinedBy(found: ScannedClip): List<FilmchenClip> {
        val start = found.takenMs?.takeUnless { found.photo } ?: return this + found.piece()
        val during = takeLastWhile { it.photo && !it.imported && it.addedAt >= start }
        return dropLast(during.size) + found.piece() + during
    }

    /** How far a file name's second may be off the clip's addedAt (rounding, the time the row was written). */
    private const val NAME_SLACK_MS = 3_000L

    /**
     * Missing own clips a gallery app put back under a new URI (#113, Aves and Google Fotos delete the row and add a
     * new one on restore, measured 14.12.2026): pairs each of [missing] (not imported) with a [scanned] clip of the
     * same kind that the Filmchen does not know (in another folder, as for a duplicate: that none of [all] knows,
     * or only as the same piece, its addedAt, because that Filmchen got the new URI first),
     * whose file name time fits its addedAt (a video is named at its start, its row may be written at its end). Closest first, each clip once; old URI to new URI.
     */
    fun relinked(filmchen: Filmchen, scanned: List<ScannedClip>, missing: Set<String>, all: List<Filmchen> = listOf(filmchen)): Map<String, String> {
        if (missing.isEmpty()) return emptyMap()
        val elsewhere = all.flatMap { f -> f.clips + f.removed.map { it.piece } }.groupBy({ it.uri }, { it.addedAt })
        val known = filmchen.allUris
        val gone = (filmchen.clips + filmchen.removed.map { it.piece })
            .filter { it.uri in missing && !it.imported }
            .distinctBy { it.uri }
        val back = scanned.filter { it.uri !in known && it.takenMs != null }.distinctBy { it.uri }
        val pairs = gone.flatMap { piece ->
            back.mapNotNull { clip ->
                if (clip.folder != filmchen.folder && elsewhere[clip.uri]?.contains(piece.addedAt) == false) return@mapNotNull null
                val late = piece.addedAt - clip.takenMs!!
                if (clip.photo != piece.photo || late < -NAME_SLACK_MS || late > NAME_SLACK_MS + piece.durationMs) null
                else Triple(abs(late), piece.uri, clip.uri)
            }
        }.sortedBy { it.first }
        val moved = LinkedHashMap<String, String>()
        pairs.forEach { (_, old, new) -> if (old !in moved && new !in moved.values) moved[old] = new }
        return moved
    }


    /** Folders of deleted Filmchen whose deletedAt is more than [TRASH_DAYS] ago. */
    fun expired(existing: List<Filmchen>, now: Long): List<String> {
        val limit = TimeUnit.DAYS.toMillis(TRASH_DAYS.toLong())
        return existing.filter { f -> f.deletedAt?.let { now - it > limit } == true }.map { it.folder }
    }
}

private val OWN_NAME = Regex("""(?:^|_)(?:IMG|VID|SLO|TLP)_(\d{8}_\d{6})(?!\d)""")
private val NAME_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

/**
 * The capture time in an own file name (`FK_IMG_20261214_180905.jpg`, see MediaNaming; also with a gallery's
 * " (1)"), read in [zone] as the camera wrote it; null for other names.
 */
fun takenMsOfName(name: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val stamp = OWN_NAME.find(name ?: return null)?.groupValues?.get(1) ?: return null
    return runCatching { LocalDateTime.parse(stamp, NAME_STAMP).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
}
