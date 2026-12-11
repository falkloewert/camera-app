package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FilmchenNamingTest {
    private val day = LocalDate.of(2026, 12, 7)

    @Test fun firstFolderIsPlainDate() {
        assertEquals("2026-12-07" to 1, FilmchenNaming.newFolder(day, emptySet()))
    }

    @Test fun countsUpAndSkipsTakenNames() {
        assertEquals("2026-12-07 (2)" to 2, FilmchenNaming.newFolder(day, setOf("2026-12-07")))
        assertEquals(
            "2026-12-07 (3)" to 3,
            FilmchenNaming.newFolder(day, setOf("2026-12-07", "2026-12-07 (2)")),
        )
        // A gap is filled, other days do not count.
        assertEquals("2026-12-07" to 1, FilmchenNaming.newFolder(day, setOf("2026-12-06", "2026-12-07 (2)")))
    }

    @Test fun parseRoundtrip() {
        val taken = mutableSetOf<String>()
        repeat(12) {
            val (folder, index) = FilmchenNaming.newFolder(day, taken)
            assertEquals(day to index, FilmchenNaming.parseFolder(folder))
            taken += folder
        }
    }

    @Test fun foreignFoldersParseToNull() {
        for (f in listOf("Urlaub", "2026-12-07 (1)", "2026-12-07 (02)", "2026-13-40", "2026-12-07 x", "2026-12-07 (2) ", "", "2026-12-07 (99999999999)")) {
            assertNull(f, FilmchenNaming.parseFolder(f))
        }
    }

    @Test fun subfolder() {
        assertEquals("Filmchen/2026-12-07", FilmchenNaming.subfolder("2026-12-07"))
    }

    @Test fun validFolder() {
        assertTrue(FilmchenNaming.isValidFolder("2026-12-07 (2)"))
        assertTrue(FilmchenNaming.isValidFolder("Urlaub"))
        for (bad in listOf("", " ", "target", "a/b", "a\\b", ".x")) assertFalse(bad, FilmchenNaming.isValidFolder(bad))
    }

    @Test fun freeFileNameAppendsTheNumberBeforeTheExtension() {
        assertEquals("FK_1.mp4", FilmchenNaming.freeFileName("FK_1.mp4", setOf("FK_2.mp4")))
        assertEquals("FK_1 (2).mp4", FilmchenNaming.freeFileName("FK_1.mp4", setOf("FK_1.mp4")))
        assertEquals("FK_1 (3).mp4", FilmchenNaming.freeFileName("FK_1.mp4", setOf("fk_1.MP4", "FK_1 (2).mp4")))
        assertEquals("FK_1 (2)", FilmchenNaming.freeFileName("FK_1", setOf("FK_1")))
        assertEquals(".hidden (2)", FilmchenNaming.freeFileName(".hidden", setOf(".hidden")))
    }
}
