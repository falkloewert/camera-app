package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilmchenStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store() = FilmchenStore(File(tmp.root, "filmchen"))

    private fun film(folder: String, updatedAt: Long, createdAt: Long = 1) =
        Filmchen(folder = folder, createdAt = createdAt, updatedAt = updatedAt)

    @Test fun roundtrip() {
        val f = Filmchen(
            folder = "2026-12-07",
            createdAt = 10,
            dayIndex = 2,
            customName = "Urlaub",
            clips = listOf(FilmchenClip("content://media/1", 11, 2000), FilmchenClip("content://media/2", 12)),
            updatedAt = 20,
            film = ExportRecord(30, "key", listOf("content://media/9")),
            deletedAt = 40,
        )
        val s = store()
        s.save(f)
        assertEquals(listOf(f), s.loadAll())
        assertEquals(2000L, s.loadAll().single().totalDurationMs)
    }

    @Test fun saveOverwritesAndLeavesNoTmpFiles() {
        val s = store()
        s.save(film("a", 1))
        s.save(film("a", 2))
        s.saveTarget(FilmchenTarget(true, "a"))
        s.saveTarget(FilmchenTarget(true, null))
        assertEquals(2L, s.loadAll().single().updatedAt)
        val names = File(tmp.root, "filmchen").list()!!.toSet()
        assertEquals(setOf("a.json", "target.json"), names)
    }

    @Test fun loadAllSortedByUpdatedAtDescending() {
        val s = store()
        s.save(film("a", 5))
        s.save(film("b", 9))
        s.save(film("c", 7))
        assertEquals(listOf("b", "c", "a"), s.loadAll().map { it.folder })
    }

    @Test fun corruptFilesAreSetAsideNotDeletedOrOverwritten() {
        val s = store()
        s.save(film("good", 1))
        val dir = File(tmp.root, "filmchen")
        File(dir, "bad.json").writeText("{ not json")
        File(dir, "empty.json").writeText("")
        File(dir, "stale.json.tmp").writeText("{}")
        assertEquals(listOf("good"), s.loadAll().map { it.folder })
        val aside = dir.list().orEmpty().filter { it.endsWith(".broken") }
        assertEquals(2, aside.size)
        assertTrue(aside.any { it.startsWith("bad.json.") })
        assertEquals("{ not json", File(dir, aside.first { it.startsWith("bad.json.") }).readText())
        // A new manifest for the folder no longer replaces the broken one.
        s.save(film("bad", 2))
        assertEquals(listOf("bad", "good"), s.loadAll().map { it.folder })
        assertEquals(2, dir.list().orEmpty().count { it.endsWith(".broken") })
        assertTrue(File(dir, "stale.json.tmp").exists())
    }

    @Test fun oldManifestWithoutEditorFieldsReadsWithDefaults() {
        val dir = File(tmp.root, "filmchen").apply { mkdirs() }
        File(dir, "2026-12-07.json").writeText(
            """{"folder":"2026-12-07","createdAt":1,"dayIndex":1,"customName":null,""" +
                """"clips":[{"uri":"content://media/external/video/media/1","addedAt":2,"durationMs":3000}],"updatedAt":5}""",
        )
        val f = store().loadAll().single()
        val piece = f.clips.single()
        assertEquals(0L, piece.startMs)
        assertEquals(3000L, piece.lengthMs)
        assertFalse(piece.muted || piece.fit || piece.imported)
        assertTrue(f.removed.isEmpty())
        assertNull(f.format)
        assertNull(f.clipsTrashedAt)
    }

    @Test fun trashedClipsSurviveARestart() {
        val s = store()
        s.save(film("a", 1).copy(clipsTrashedAt = 77))
        assertEquals(77L, s.loadAll().single().clipsTrashedAt)
    }

    @Test fun aMovedClipKeepsItsGalleryFlagOnDisk() {
        val moved = film("a", 1).copy(clips = listOf(FilmchenClip("content://media/1", 11, 2000, id = "p1").let { it.copy(imported = true) }))
        val s = store()
        s.save(moved)
        assertTrue(s.loadAll().single().clips.single().imported)
        assertTrue(s.loadAll().single().ownRecordings.isEmpty())
    }

    @Test fun emptyOrMissingDirIsEmpty() {
        assertTrue(store().loadAll().isEmpty())
        assertEquals(FilmchenTarget(), store().loadTarget())
    }

    @Test fun targetRoundtripAndDefaults() {
        val s = store()
        assertEquals(FilmchenTarget(false, null), s.loadTarget())
        s.saveTarget(FilmchenTarget(true, "2026-12-07"))
        assertEquals(FilmchenTarget(true, "2026-12-07"), s.loadTarget())
        assertTrue(s.loadAll().isEmpty()) // target.json is not a Filmchen
    }

    @Test fun corruptTargetReadsAsDefault() {
        val s = store()
        s.saveTarget(FilmchenTarget(true, "x"))
        File(tmp.root, "filmchen/target.json").writeText("garbage")
        assertEquals(FilmchenTarget(), s.loadTarget())
    }

    @Test fun unknownKeysAreIgnored() {
        val dir = File(tmp.root, "filmchen").also { it.mkdirs() }
        File(dir, "x.json").writeText(
            """{"folder":"x","createdAt":1,"updatedAt":2,"future":{"a":1},"clips":[{"uri":"u","addedAt":3,"wobble":2}]}""",
        )
        File(dir, "target.json").writeText("""{"enabled":true,"newField":7}""")
        val s = FilmchenStore(dir)
        assertEquals(listOf("u"), s.loadAll().single().clips.map { it.uri })
        assertEquals(FilmchenTarget(true, null), s.loadTarget())
    }

    @Test fun removeDeletesOnlyThatManifest() {
        val s = store()
        s.save(film("a", 1))
        s.save(film("b", 2))
        s.remove("a")
        s.remove("missing")
        s.remove("../evil")
        assertEquals(listOf("b"), s.loadAll().map { it.folder })
    }

    @Test fun invalidFolderIsRejected() {
        val s = store()
        for (bad in listOf("target", "a/b", "", ".hidden")) {
            val ok = runCatching { s.save(film(bad, 1)) }.isSuccess
            assertFalse(bad, ok)
        }
        assertNull(s.loadAll().firstOrNull())
    }

    @Test fun aManifestFromBeforeTempoReadsAsOneTimesAndTempoRoundTrips() {
        val s = store()
        File(tmp.root, "filmchen").mkdirs()
        File(tmp.root, "filmchen/2026-12-01.json").writeText(
            """{"folder":"2026-12-01","createdAt":1,"updatedAt":2,"clips":[{"uri":"content://media/1","addedAt":1,"durationMs":4000,"id":"p1","muted":true}]}""",
        )
        val old = s.loadAll().single()
        assertEquals(1, old.clips.single().speed)
        assertEquals(4_000L, old.totalDurationMs)
        val slow = FilmchenEdit.setSpeed(old, "p1", 2)
        s.save(slow)
        assertEquals(slow, s.loadAll().single())
        assertEquals(8_000L, s.loadAll().single().totalDurationMs)
    }

    @Test fun aPhotoPieceRoundTripsAndOldPiecesAreVideos() {
        val photo = FilmchenEdit.setZoom(
            Filmchen(folder = "2026-12-08", createdAt = 1, clips = listOf(FilmchenEdit.photoPiece("content://media/external/images/media/4", 2).copy(id = "p1")), updatedAt = 3),
            "p1",
            true,
        )
        store().save(photo)
        assertEquals(photo, store().loadAll().single())
        assertFalse(FilmchenClip("u", 1, 1000).photo)
    }
}
