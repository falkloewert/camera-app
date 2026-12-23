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

    @Test fun photosTakenDuringARecordingGoBehindItsVideo() {
        fun photo(uri: String, added: Long) = scanned(uri, "2026-12-07", added, 0).copy(photo = true)
        fun video(uri: String, start: Long, end: Long) = scanned(uri, "2026-12-07", end).copy(takenMs = start)
        val older = photo("older", 5)
        val video = video("video", start = 20, end = 50)
        val during = listOf(photo("a", 20), photo("b", 30))
        val order = listOf("older", "video", "a", "b")

        // One by one as the camera saves them: the photos are in the film before the video is.
        val saved = FilmchenReconciler.reconcile(listOf(film(clips = listOf(older.piece()))), listOf(older) + during, now).single()
        assertEquals(listOf("older", "a", "b"), saved.clips.map { it.uri })
        assertEquals(order, FilmchenReconciler.reconcile(listOf(saved), listOf(older) + during + video, now).single().clips.map { it.uri })
        // All at once after a crash, with and without a manifest.
        assertEquals(order, FilmchenReconciler.reconcile(listOf(film()), listOf(older) + during + video, now).single().clips.map { it.uri })
        assertEquals(order, FilmchenReconciler.reconcile(emptyList(), listOf(older) + during + video, now).single().clips.map { it.uri })
        // The next recording goes behind them.
        val next = video("next", start = 60, end = 90)
        assertEquals(order + "next", FilmchenReconciler.reconcile(emptyList(), listOf(older) + during + video + next, now).single().clips.map { it.uri })
        // A gallery photo the user added is not from the recording.
        val gallery = FilmchenEdit.photoPiece("gallery", 40, imported = true)
        assertEquals(listOf("gallery", "video"), FilmchenReconciler.reconcile(listOf(film(clips = listOf(gallery))), listOf(video), now).single().clips.map { it.uri })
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

    @Test fun aClipReadWhileStillRecordingGetsItsWholeLengthBackAndKeepsItsCut() {
        val whole = FilmchenClip("u1", 10, 5_260)
        val cut = FilmchenClip("u2", 20, 5_260, startMs = 1_000, endMs = 3_000)
        val gallery = FilmchenClip("u3", 30, 5_260, imported = true)
        val found = listOf("u1", "u2", "u3").map { scanned(it, "2026-12-07", 10, 17_260) }
        val f = FilmchenReconciler.reconcile(listOf(film(clips = listOf(whole, cut, gallery))), found, now).single()
        assertEquals(listOf(17_260L, 2_000L, 5_260L), f.clips.map { it.lengthMs })
        assertEquals(listOf(17_260L, 17_260L, 5_260L), f.clips.map { it.durationMs })
    }

    @Test fun fillsMissingDurationOnly() {
        val existing = film(clips = listOf(FilmchenClip("u1", 10, 0), FilmchenClip("u2", 20, 500)))
        val f = FilmchenReconciler.reconcile(
            listOf(existing),
            listOf(scanned("u1", "2026-12-07", 10, 1234), scanned("u2", "2026-12-07", 20, 540)),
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

class FilmchenRelinkTest {
    private val zone = java.time.ZoneId.of("Europe/Berlin")
    private fun at(stamp: String) = java.time.LocalDateTime.parse(stamp).atZone(zone).toInstant().toEpochMilli()

    @Test fun readsTheCaptureTimeFromOwnFileNamesOnly() {
        assertEquals(at("2026-12-14T18:09:05"), takenMsOfName("FK_IMG_20261214_180905.jpg", zone))
        assertEquals(at("2026-12-14T18:09:05"), takenMsOfName("IMG_20261214_180905 (1).jpg", zone))
        assertEquals(at("2026-12-14T18:08:55"), takenMsOfName("FK_VID_20261214_180855.mp4", zone))
        assertNull(takenMsOfName("PXL_20261214_180905.jpg", zone))
        assertNull(takenMsOfName(null, zone))
    }

    // Measured on the Pixel (14.12.2026): Aves deleted both photos and put them back with the same name, new IDs.
    private val folder = "2026-12-14"
    private val manifest = Filmchen(
        folder = folder, createdAt = 1, updatedAt = 5,
        clips = listOf(
            FilmchenClip("content://media/external/video/media/93930", at("2026-12-14T18:08:56"), 6367, id = "p1"),
            FilmchenClip("content://media/external/images/media/93932", at("2026-12-14T18:09:06"), 0, id = "p2", endMs = 3000, photo = true),
            FilmchenClip("content://media/external/images/media/93933", at("2026-12-14T18:09:10"), 0, id = "p3", endMs = 7300, photo = true),
        ),
    )
    private val restoredAt = at("2026-12-14T20:03:35")
    private val scan = listOf(
        ScannedClip("content://media/external/video/media/93930", folder, at("2026-12-14T18:08:56"), 6367, takenMs = at("2026-12-14T18:08:55")),
        ScannedClip("content://media/external/images/media/93953", folder, restoredAt, 0, photo = true, takenMs = at("2026-12-14T18:09:05")),
        ScannedClip("content://media/external/images/media/93954", folder, restoredAt, 0, photo = true, takenMs = at("2026-12-14T18:09:09")),
    )

    @Test fun photosAGalleryAppPutBackUnderANewUriTakeTheirOldPlaceWithTheirCuts() {
        val f = FilmchenReconciler.reconcile(listOf(manifest), scan, 99).single()
        assertEquals(
            listOf("content://media/external/video/media/93930", "content://media/external/images/media/93953", "content://media/external/images/media/93954"),
            f.clips.map { it.uri },
        )
        assertEquals(listOf("p1", "p2", "p3"), f.clips.map { it.id })
        assertEquals(listOf(null, 3000L, 7300L), f.clips.map { it.endMs })
    }

    @Test fun onlyMissingOwnClipsOfTheSameKindAndTimeAreRelinked() {
        val missing = setOf("content://media/external/images/media/93932")
        assertEquals(
            mapOf("content://media/external/images/media/93932" to "content://media/external/images/media/93953"),
            FilmchenReconciler.relinked(manifest, scan, missing),
        )
        val imported = manifest.copy(clips = manifest.clips.map { it.copy(imported = true) })
        assertTrue(FilmchenReconciler.relinked(imported, scan, missing).isEmpty())
        val otherTime = scan.map { it.copy(takenMs = it.takenMs?.plus(60_000)) }
        assertTrue(FilmchenReconciler.relinked(manifest, otherTime, missing).isEmpty())
        val asVideo = scan.map { it.copy(photo = false) }
        assertTrue(FilmchenReconciler.relinked(manifest, asVideo, missing).isEmpty())
    }

    @Test fun aMissingPhotoNeverTakesOneAnotherFilmchenHasFromTheSameSecond() {
        // Two photos in quick succession into two Filmchen, the first deleted for good (#293 looks in every folder).
        val t = at("2026-12-14T10:00:00")
        val gone = Filmchen("2026-12-14", createdAt = 1, updatedAt = 5, clips = listOf(FilmchenClip("a", t, id = "p1", endMs = 3000, photo = true)))
        val other = Filmchen("2026-12-14 (2)", createdAt = 2, updatedAt = 5, clips = listOf(FilmchenClip("b", t + 2000, id = "p1", endMs = 3000, photo = true)))
        val found = listOf(ScannedClip("b", other.folder, t + 2000, 0, photo = true, takenMs = t + 2000))
        assertTrue(FilmchenReconciler.reconcile(listOf(gone, other), found, 99).isEmpty())
        // A clip on disk outside the part that was scanned is not missing.
        val new = listOf(ScannedClip("c", other.folder, t + 2500, 0, photo = true, takenMs = t + 2500))
        val changed = FilmchenReconciler.reconcile(listOf(gone, other), new, 99, present = setOf("a", "b", "c"))
        assertEquals(listOf(other.folder), changed.map { it.folder })
        assertEquals(listOf("b", "c"), changed.single().clips.map { it.uri })
    }

    @Test fun aLongVideoNamedAtItsStartStillMatchesARowAddedAtItsEnd() {
        val start = at("2026-12-14T10:00:00")
        val film = Filmchen(folder = folder, createdAt = 1, updatedAt = 5, clips = listOf(FilmchenClip("old", start + 60_000, 60_000, id = "p1")))
        val back = listOf(ScannedClip("new", folder, restoredAt, 60_000, takenMs = start))
        assertEquals(mapOf("old" to "new"), FilmchenReconciler.relinked(film, back, setOf("old")))
    }
}
