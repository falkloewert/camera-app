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
            exportedAt = 30,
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

    @Test fun corruptFilesAreSetAsideNotDeleted() {
        val s = store()
        s.save(film("good", 1))
        val dir = File(tmp.root, "filmchen")
        File(dir, "bad.json").writeText("{ not json")
        File(dir, "empty.json").writeText("")
        File(dir, "stale.json.tmp").writeText("{}")
        assertEquals(listOf("good"), s.loadAll().map { it.folder })
        // Renamed, so a rebuilt manifest for the folder cannot overwrite the cut.
        assertEquals("{ not json", File(dir, "bad.json.bad").readText())
        assertTrue(File(dir, "empty.json.bad").exists())
        assertFalse(File(dir, "bad.json").exists())
        assertTrue(File(dir, "stale.json.tmp").exists())
        assertEquals(listOf("good"), s.loadAll().map { it.folder })
        // Broken again later: the first copy stays.
        File(dir, "bad.json").writeText("{ still not json")
        s.loadAll()
        assertEquals("{ not json", File(dir, "bad.json.bad").readText())
        assertEquals(1, dir.listFiles()!!.count { it.name.startsWith("bad.json.") && it.name.endsWith(".bad") && it.name != "bad.json.bad" })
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
            """{"folder":"x","createdAt":1,"updatedAt":2,"future":{"a":1},"clips":[{"uri":"u","addedAt":3,"zoom":2}]}""",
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
}
