package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.TimeUnit

class FilmchenBackupTest {
    private val now = 1_800_000_000_000L
    private val day = TimeUnit.DAYS.toMillis(1)

    private fun filmchen(folder: String, deletedAt: Long? = null, name: String? = null) =
        Filmchen(folder = folder, createdAt = now - day, customName = name, updatedAt = now - day, deletedAt = deletedAt)

    @Test
    fun aBackupReadsBackAsWritten() {
        val backup = FilmchenBackup(
            savedAt = now,
            filmchen = listOf(
                filmchen("2026-12-06").copy(
                    clips = listOf(
                        FilmchenClip("content://media/1", now, 4000, id = "p1", startMs = 200, muted = true, rate = 0.75),
                        FilmchenClip("content://media/2", now, 4000, id = "p2", speed = 2),
                    ),
                ),
            ),
            target = FilmchenTarget(enabled = true, folder = "2026-12-06"),
            settings = mapOf("timer_seconds" to "3"),
        )

        assertEquals(backup, FilmchenBackup.decode(backup.encode()))
        val back = FilmchenBackup.decode(backup.encode())!!.filmchen.single().clips
        assertEquals(listOf(0.75, 0.5), back.map { it.playbackRate })
    }

    @Test
    fun anythingElseIsNoBackup() {
        assertNull(FilmchenBackup.decode("{\"folder\": \"x\"}"))
        assertNull(FilmchenBackup.decode("{\"savedAt\": 1, \"filmchen\": [{\"fold"))
        assertNull(FilmchenBackup.decode("not json"))
    }

    @Test
    fun theBackupComesBackWithoutTheExpiredOnes() {
        val backup = FilmchenBackup(
            savedAt = now,
            filmchen = listOf(filmchen("b"), filmchen("c", deletedAt = now - 31 * day), filmchen("d", deletedAt = now - day)),
        )

        assertEquals(listOf("b", "d"), backup.mergeInto(emptyList(), FilmchenTarget(), now).filmchen.map { it.folder })
    }

    @Test
    fun aFolderRecordedIntoBeforeTakingOverKeepsTheBackupsCutsAndGetsTheNewClipsAppended() {
        val cut = FilmchenClip("content://media/1", now - day, 4000, id = "p1", endMs = 2500)
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(filmchen("a", name = "Urlaub").copy(clips = listOf(cut))))
        // The app's manifest of the same folder: the old clip seen again by the scan, plus a new one.
        val mine = filmchen("a").copy(
            clips = listOf(FilmchenClip("content://media/1", now - day, 4000, id = "p1"), FilmchenClip("content://media/9", now, 2000, id = "p2")),
            updatedAt = now,
        )

        val taken = backup.mergeInto(listOf(mine), FilmchenTarget(), now).filmchen.single()

        assertEquals("Urlaub", taken.customName)
        assertEquals(listOf(cut, FilmchenClip("content://media/9", now, 2000)), taken.clips)
        assertEquals(now, taken.updatedAt)
    }

    @Test
    fun aDeletedFilmchenOnEitherSideLeavesTheAppsManifestAlone() {
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(filmchen("a", deletedAt = now - day), filmchen("b")))

        val taken = backup.mergeInto(listOf(filmchen("a"), filmchen("b", deletedAt = now)), FilmchenTarget(), now)

        assertEquals(emptyList<Filmchen>(), taken.filmchen)
    }

    @Test
    fun theTargetComesBackOnlyWhileTheAppHasNoneAndItsFilmchenIsThere() {
        val target = FilmchenTarget(enabled = true, folder = "b")
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(filmchen("b")), target = target)

        assertEquals(target, backup.mergeInto(emptyList(), FilmchenTarget(), now).target)
        assertNull(backup.mergeInto(emptyList(), FilmchenTarget(enabled = true), now).target)
        assertNull(backup.copy(target = FilmchenTarget(enabled = true, folder = "gone")).mergeInto(emptyList(), FilmchenTarget(), now).target)
        // A new Filmchen as the target needs no folder.
        assertEquals(FilmchenTarget(enabled = true), backup.copy(target = FilmchenTarget(enabled = true)).mergeInto(emptyList(), FilmchenTarget(), now).target)
    }

    @Test
    fun aDeletedFilmchenOfTheAppIsNoTargetEvenWhenTheBackupNamesIt() {
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(filmchen("a")), target = FilmchenTarget(enabled = true, folder = "b"))

        // New clips would go into a Filmchen the reconcile never shows.
        val taken = backup.mergeInto(listOf(filmchen("b", deletedAt = now)), FilmchenTarget(), now)

        assertNull(taken.target)
    }

    @Test
    fun mergingNewClipsIntoAClipTrashedBackupLiftsTheLockAndExcludesLockedTarget() {
        val locked = filmchen("a").copy(
            clips = listOf(FilmchenClip("c1", now - day, 1000)),
            clipsTrashedAt = now - day,
        )
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(locked), target = FilmchenTarget(enabled = true, folder = "a"))

        // Without new clips: stays locked and cannot become the active target.
        val unchanged = backup.mergeInto(emptyList(), FilmchenTarget(), now)
        assertNull(unchanged.target)
        assertEquals(now - day, unchanged.filmchen.single().clipsTrashedAt)

        // With a newly recorded clip in that folder: lock lifts so the new clip is editable.
        val merged = backup.mergeInto(
            listOf(filmchen("a").copy(clips = listOf(FilmchenClip("c2", now, 1000)))),
            FilmchenTarget(),
            now,
        )
        assertNull(merged.filmchen.single().clipsTrashedAt)
        assertEquals(listOf("c1", "c2"), merged.filmchen.single().clips.map { it.uri })
    }
}
