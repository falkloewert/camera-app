package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class FilmchenReconcilerTest {
    private val now = 1_000_000L

    private fun scanned(uri: String, folder: String, added: Long, dur: Long = 1000) =
        ScannedClip(uri, folder, added, dur)

    private fun film(folder: String = "2026-12-07", clips: List<FilmchenClip> = emptyList(), deletedAt: Long? = null) =
        Filmchen(folder = folder, createdAt = 1, clips = clips, updatedAt = 5, deletedAt = deletedAt)

    @Test fun appendsMissingClipsOrderedByDateWithoutDuplicates() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 1000)))
        val result = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(
                scanned("u3", "2026-12-07", 30),
                scanned("u1", "2026-12-07", 10),
                scanned("u2", "2026-12-07", 20),
                scanned("u2", "2026-12-07", 20),
            ),
            now,
        )
        val f = result.single()
        assertEquals(listOf("u1", "u2", "u3"), f.clips.map { it.uri })
        assertEquals(now, f.updatedAt)
        assertEquals(existing.createdAt, f.createdAt)
    }

    @Test fun removedPiecesAreNotAddedAgainButGetTheirDuration() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 1000, id = "p1")))
            .copy(removed = listOf(RemovedPiece(FilmchenClip("u2", 20, 0, id = "p2"), afterId = "p1")))
        val f = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(scanned("u1", "2026-12-07", 10), scanned("u2", "2026-12-07", 20, dur = 4000)),
            now,
        ).single()
        assertEquals(listOf("u1"), f.clips.map { it.uri })
        assertEquals(4000L, f.removed.single().piece.durationMs)
    }

    @Test fun splitPiecesOfOneClipAllGetTheDuration() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 0, id = "p1", endMs = 500), FilmchenClip("u1", 10, 0, id = "p2", startMs = 500)))
        val f = FilmchenReconciler.reconcile(listOf(existing), listOf(scanned("u1", "2026-12-07", 10, dur = 3000)), now).single()
        assertEquals(listOf(500L, 2500L), f.clips.map { it.lengthMs })
    }

    @Test fun unchangedFilmchenIsNotReturned() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 1000)))
        assertTrue(FilmchenReconciler.reconcile(listOf(existing), listOf(scanned("u1", "2026-12-07", 10)), now).isEmpty())
    }

    @Test fun fillsMissingDurationOnly() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 0), FilmchenClip("u2", 20, 500)))
        val f = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(scanned("u1", "2026-12-07", 10, 1234), scanned("u2", "2026-12-07", 20, 9999)),
            now,
        ).single()
        assertEquals(listOf(1234L, 500L), f.clips.map { it.durationMs })
        // A scan that cannot tell the duration either changes nothing.
        assertTrue(
            FilmchenReconciler.reconcile(listOf(existing), listOf(scanned("u1", "2026-12-07", 10, 0)), now).isEmpty(),
        )
    }

    @Test fun deletedFilmchenIsNeverChanged() {
        val trashed = film(deletedAt = 3)
        assertTrue(FilmchenReconciler.reconcile(listOf(trashed), listOf(scanned("u1", "2026-12-07", 10)), now).isEmpty())
    }

    @Test fun clipsMissingOnDiskAreKept() {
        val existing = film(clips = listOf(FilmchenClip("imported", 10, 100)))
        val f = FilmchenReconciler.reconcile(listOf(existing), listOf(scanned("u2", "2026-12-07", 20)), now).single()
        assertEquals(listOf("imported", "u2"), f.clips.map { it.uri })
        // No scan results for the folder at all: nothing happens.
        assertTrue(FilmchenReconciler.reconcile(listOf(existing), emptyList(), now).isEmpty())
    }

    @Test fun orphanFolderWithParsableName() {
        val f = FilmchenReconciler.reconcile(
            emptyList(),
            listOf(scanned("b", "2026-12-07 (2)", 200, 7), scanned("a", "2026-12-07 (2)", 100, 5)),
            now,
        ).single()
        assertEquals("2026-12-07 (2)", f.folder)
        assertEquals(2, f.dayIndex)
        assertNull(f.customName)
        assertEquals(100L, f.createdAt)
        assertEquals(now, f.updatedAt)
        assertEquals(listOf("a", "b"), f.clips.map { it.uri })
        assertEquals(listOf(FilmchenClip("a", 100, 5), FilmchenClip("b", 200, 7)), f.clips)
        assertNull(f.deletedAt)
    }

    @Test fun orphanFolderWithForeignNameKeepsFolderAsName() {
        val f = FilmchenReconciler.reconcile(emptyList(), listOf(scanned("a", "Urlaub", 100)), now).single()
        assertEquals("Urlaub", f.folder)
        assertEquals("Urlaub", f.customName)
        assertEquals(1, f.dayIndex)
    }

    @Test fun severalFoldersAreHandledIndependently() {
        val existing = film(folder = "2026-12-06", clips = listOf(FilmchenClip("u1", 1, 1)))
        val result = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(scanned("u1", "2026-12-06", 1, 1), scanned("n1", "2026-12-07", 50)),
            now,
        )
        assertEquals(listOf("2026-12-07"), result.map { it.folder })
    }

    @Test fun unusableFolderNamesAreIgnored() {
        assertTrue(FilmchenReconciler.reconcile(emptyList(), listOf(scanned("a", "target", 1)), now).isEmpty())
    }

    @Test fun expiredBoundaryIsThirtyDays() {
        val day = TimeUnit.DAYS.toMillis(1)
        val t = 100 * day
        val list = listOf(
            film("exactly30", deletedAt = t - 30 * day),
            film("over30", deletedAt = t - 30 * day - 1),
            film("young", deletedAt = t - 29 * day),
            film("alive"),
        )
        assertEquals(listOf("over30"), FilmchenReconciler.expired(list, t))
    }

    @Test fun photosAndVideosOfTheSameFolderMakeOneFilmchenPhotosStandThreeSeconds() {
        val f = FilmchenReconciler.reconcile(
            emptyList(),
            listOf(scanned("v1", "2026-12-07", 10), ScannedClip("i1", "2026-12-07", 20, 0, photo = true)),
            now,
        ).single()
        assertEquals(listOf("v1", "i1"), f.clips.map { it.uri })
        assertEquals(listOf(false, true), f.clips.map { it.photo })
        assertEquals(1000L + FilmchenEdit.DEFAULT_HOLD_MS, f.totalDurationMs)
    }

    @Test fun aPhotoTakenForAVideoBecomesAPhotoOnceTheScanSeesIt() {
        val existing = film(clips = listOf(FilmchenClip("i1", 10, 0, id = "p1")))
        val f = FilmchenReconciler.reconcile(listOf(existing), listOf(ScannedClip("i1", "2026-12-07", 10, 0, photo = true)), now).single()
        val piece = f.clips.single()
        assertTrue(piece.photo)
        assertEquals("p1", piece.id)
        assertEquals(FilmchenEdit.DEFAULT_HOLD_MS, piece.lengthMs)
        // Once a photo, nothing more to change.
        assertTrue(FilmchenReconciler.reconcile(listOf(f), listOf(ScannedClip("i1", "2026-12-07", 10, 0, photo = true)), now).isEmpty())
    }

    @Test fun aClipMovedToTheGalleryStaysInTheFilmAndIsNotAddedOrDroppedByTheScan() {
        val moved = FilmchenClip("u1", 10, 1000, id = "p1", imported = true)
        val removed = RemovedPiece(FilmchenClip("u2", 20, 1000, id = "p2", imported = true))
        val existing = film(clips = listOf(moved, FilmchenClip("u3", 30, 1000, id = "p3"))).copy(removed = listOf(removed))
        // The folder holds only what was not moved: u1 and u2 are gone from it.
        assertTrue(FilmchenReconciler.reconcile(listOf(existing), listOf(scanned("u3", "2026-12-07", 30)), now).isEmpty())
        // Another clip arrives: the moved ones stay as they are, the new one is appended once.
        val f = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(scanned("u3", "2026-12-07", 30), scanned("u4", "2026-12-07", 40), scanned("u4", "2026-12-07", 40)),
            now,
        ).single()
        assertEquals(listOf("u1", "u3", "u4"), f.clips.map { it.uri })
        assertTrue(f.clips.first().imported)
        assertEquals(listOf(removed), f.removed)
    }

    @Test fun aNewClipLiftsTheLockOfAFilmchenWithTrashedClipsAndNothingElseDoes() {
        val locked = film(clips = listOf(FilmchenClip("u1", 10, 1000, id = "p1"))).copy(clipsTrashedAt = 7)
        // The trashed clip is hidden from the scan: nothing new, the lock stays.
        assertTrue(FilmchenReconciler.reconcile(listOf(locked), emptyList(), now).isEmpty())
        assertTrue(FilmchenReconciler.reconcile(listOf(locked), listOf(scanned("u1", "2026-12-07", 10)), now).isEmpty())

        val joined = FilmchenReconciler.reconcile(listOf(locked), listOf(scanned("u2", "2026-12-07", 20)), now).single()
        assertNull(joined.clipsTrashedAt)
        assertEquals(listOf("u1", "u2"), joined.clips.map { it.uri })
    }

    @Test fun aFolderScanWithNothingLeftDoesNotTouchAMovedOnlyFilmchen() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 1000, id = "p1", imported = true)))
        assertTrue(FilmchenReconciler.reconcile(listOf(existing), emptyList(), now).isEmpty())
    }
}
