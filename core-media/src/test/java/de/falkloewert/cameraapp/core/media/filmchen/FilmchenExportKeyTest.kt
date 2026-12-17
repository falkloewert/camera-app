package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmchenExportKeyTest {
    private fun piece(id: String, dur: Long = 10_000) = FilmchenClip("content://media/$id", addedAt = 1, durationMs = dur, id = id)

    private val film = Filmchen(folder = "2026-12-07", createdAt = 1, clips = listOf(piece("p1"), piece("p2")), updatedAt = 5)

    private fun Filmchen.exported(at: Long = 9) = copy(film = ExportRecord(at, exportKey(), listOf("content://media/film")))

    @Test fun finishedUntilTheContentChangesAndAgainWhenItIsBack() {
        val done = film.exported()
        assertTrue(done.finished)
        val cut = FilmchenEdit.trim(done, "p1", 1_000, 10_000)
        assertFalse(cut.finished)
        assertTrue(FilmchenEdit.trim(cut, "p1", 0, 10_000).finished) // undone
        assertFalse(FilmchenEdit.setMuted(done, "p2", true).finished)
        assertFalse(FilmchenEdit.setFit(done, "p2", true).finished)
        assertFalse(FilmchenEdit.move(done, "p2", 0).finished)
        assertFalse(FilmchenEdit.setFormat(done, FilmFormat.SQUARE).finished)
        assertFalse(FilmchenEdit.add(done, listOf(piece("x"))).finished)
    }

    @Test fun nameLengthsAndSavingTimeDoNotCount() {
        val done = film.exported()
        assertTrue(done.copy(customName = "Urlaub", updatedAt = 99).finished)
        // A length filled in later (it was 0 while the scan had not seen the clip).
        val unknown = film.copy(clips = listOf(piece("p1", dur = 0), piece("p2"))).exported()
        assertTrue(unknown.copy(clips = film.clips).finished)
        assertEquals(film.exportKey(), film.copy(clips = film.clips.map { it.copy(id = it.id + "x", addedAt = 7) }).exportKey())
    }

    @Test fun eitherKindCountsAndTheTrashIsNeverFinished() {
        val cutsOnly = film.copy(cuts = ExportRecord(3, film.exportKey(), emptyList()))
        assertTrue(cutsOnly.finished)
        val staleFilm = cutsOnly.copy(film = ExportRecord(9, "old", emptyList()))
        assertTrue(staleFilm.finished)
        assertEquals(9L, staleFilm.lastExport?.at)
        // The list shows the date of the export it is finished by, not the newer stale one.
        assertEquals(3L, staleFilm.currentExport?.at)
        assertFalse(film.exported().copy(deletedAt = 10).finished)
        assertFalse(film.finished)
    }

    @Test fun theEditorsContentIgnoresExports() {
        assertTrue(film.sameContent(film.exported()))
        assertNotEquals(film.exportKey(), FilmchenEdit.setMuted(film, "p1", true).exportKey())
    }

    @Test fun tempoCountsForTheKeyAndOneTimesLeavesItAsItWas() {
        val done = film.exported()
        assertFalse(FilmchenEdit.setRate(done, "p1", 0.5).finished)
        assertNotEquals(FilmchenEdit.setRate(done, "p1", 0.5).exportKey(), FilmchenEdit.setRate(done, "p1", 0.2).exportKey())
        assertNotEquals(FilmchenEdit.setRate(done, "p1", 2.0).exportKey(), FilmchenEdit.setRate(done, "p1", 0.5).exportKey())
        // The automatic mute stays after going back to 1x (the user decides), so the key is the old one once sound is on again.
        val back = FilmchenEdit.setRate(FilmchenEdit.setRate(done, "p1", 0.5), "p1", 1.0)
        assertTrue(FilmchenEdit.setMuted(back, "p1", false).finished)
    }

    @Test fun oldSlowTemposKeepTheirExportKeysAndNewRatesGetTheirOwn() {
        fun legacyKeyWithTempo(token: String): String {
            val text = "null\ncontent://media/p1 0 null false false $token\ncontent://media/p2 0 null false false\n"
            return java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        val old2 = film.copy(clips = listOf(piece("p1").copy(speed = 2), piece("p2")))
        val old3 = film.copy(clips = listOf(piece("p1").copy(speed = 3), piece("p2")))
        assertEquals(legacyKeyWithTempo("x2"), old2.exportKey())
        assertEquals(legacyKeyWithTempo("x3"), old3.exportKey())
        // The same rate picked on the new scale has the same key as the old 0.5x, so nothing looks changed.
        val newHalf = film.copy(clips = listOf(FilmchenEdit.setRate(piece("p1"), "p1", 0.5), piece("p2")))
        assertEquals(old2.exportKey(), newHalf.exportKey())
        // Faster 2x must not collide with the old slow 2x token.
        val newFast = film.copy(clips = listOf(FilmchenEdit.setRate(piece("p1"), "p1", 2.0), piece("p2")))
        assertNotEquals(old2.exportKey(), newFast.exportKey())
        assertNotEquals(legacyKeyWithTempo("x2"), newFast.exportKey())
    }

    @Test fun aPhotosHoldAndZoomCountKeysWithoutZoomStayAsTheyWere() {
        val photo = FilmchenEdit.photoPiece("content://media/i1", 1).copy(id = "p3")
        val done = film.copy(clips = film.clips + photo).exported()
        assertTrue(done.finished)
        assertFalse(FilmchenEdit.setHold(done, "p3", 4_000).finished)
        assertFalse(FilmchenEdit.setZoom(done, "p3", true).finished)
        assertTrue(FilmchenEdit.setZoom(FilmchenEdit.setZoom(done, "p3", true), "p3", false).finished)
        // The key text of a piece without zoom is unchanged since before photos (the SHA-256 of format and pieces).
        val legacy = java.security.MessageDigest.getInstance("SHA-256")
            .digest("null\ncontent://media/p1 0 null false false\ncontent://media/p2 0 null false false\n".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(legacy, film.exportKey())
    }
}
