package de.falkloewert.cameraapp.v2.sweep

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepStoreTest {
    private fun dir(): File = Files.createTempDirectory("sweeps").toFile().also { it.deleteOnExit() }

    @Test fun `lists sweeps from oldest to newest and counts their photos`() {
        val files = dir()
        val older = File(files, "sweeps/1000").also { it.mkdirs() }
        File(older, "0001.jpg").writeText("a")
        File(older, "0002.jpg").writeText("b")
        File(older, "result.jpg").writeText("r")
        File(older, "result-full.jpg").writeText("f")
        val newer = File(files, "sweeps/2000").also { it.mkdirs() }
        File(newer, "0001.jpg").writeText("a")
        File(files, "sweeps/not-a-sweep").mkdirs()
        File(files, "sweeps/notes.txt").writeText("x")

        val got = loadSweeps(files)

        assertEquals(listOf(1000L, 2000L), got.map { it.stampMs })
        assertEquals(2, got[0].photos)
        assertTrue(got[0].result != null)
        assertTrue(got[0].full != null)
        assertTrue(got[0].picture == got[0].full)
        assertEquals(1, got[1].photos)
        assertNull(got[1].result)
        assertNull(got[1].full)
        assertNull(got[1].picture)
    }

    @Test fun `empty storage gives no entries`() {
        assertTrue(loadSweeps(dir()).isEmpty())
    }

    @Test fun `describes time and photo count in English`() {
        assertEquals("1 photo", sweepPhotos(1))
        assertEquals("84 photos", sweepPhotos(84))
        assertFalse(sweepTime(1_798_375_324_000L).isEmpty())
        assertTrue(sweepTime(1_798_375_324_000L).contains("2026"))
    }
}
