package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmchenMediaRowsTest {
    private val prefix = "Movies/Falks Kamera/Filmchen/"

    private fun video(durationMs: Long?, probe: () -> Long = { error("must not probe") }) =
        clipOfRow(prefix, "${prefix}2026-12-07/", "content://v/1", 1_700_000_000, durationMs, photo = false, probe = probe)

    @Test fun aVideoKeepsItsDurationFromTheMediaStore() {
        assertEquals(5_000L, video(5_000)?.durationMs)
    }

    @Test fun aVideoWithoutADurationIsProbed() {
        assertEquals(7_000L, video(null) { 7_000 }?.durationMs)
        assertEquals(7_000L, video(0) { 7_000 }?.durationMs)
    }

    @Test fun aPhotoHasNoDuration() {
        val photo = clipOfRow("Pictures/A/Filmchen/", "Pictures/A/Filmchen/x/", "content://p/1", 1, null, photo = true) { error("must not probe") }
        assertEquals(0L, photo?.durationMs)
        assertTrue(photo!!.photo)
    }

    @Test fun onlyDirectSubfoldersOfTheFilmchenRootCount() {
        assertEquals("2026-12-07", video(1)?.folder)
        assertEquals("2026-12-07", folderOfPath(prefix, "${prefix}2026-12-07"))
        assertNull(folderOfPath(prefix, "${prefix}a/b/"))
        assertNull(folderOfPath(prefix, prefix))
        assertNull(folderOfPath(prefix, "Movies/FalksXKamera/Filmchen/a/"))
        assertNull(folderOfPath(prefix, null))
    }
}
