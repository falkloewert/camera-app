package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmchenEditTest {
    private fun piece(id: String, uri: String = "content://media/external/video/media/$id", dur: Long = 10_000) =
        FilmchenClip(uri, addedAt = 1, durationMs = dur, id = id)

    private fun film(vararg pieces: FilmchenClip) =
        Filmchen(folder = "2026-12-07", createdAt = 1, clips = pieces.toList(), updatedAt = 5)

    private val abc = film(piece("p1"), piece("p2"), piece("p3"))

    @Test fun splitMakesTwoAdjacentPiecesOfTheSameClip() {
        val f = FilmchenEdit.split(abc, "p2", 4_000)!!
        assertEquals(listOf("p1", "p2", "p4", "p3"), f.clips.map { it.id })
        val (first, second) = f.clips[1] to f.clips[2]
        assertEquals(first.uri, second.uri)
        assertEquals(0L to 4_000L, first.startMs to first.outMs)
        assertEquals(4_000L to 10_000L, second.startMs to second.outMs)
        assertNull(second.endMs) // still "to the end", grows with a later longer duration
        assertEquals(abc.totalDurationMs, f.totalDurationMs)
        assertEquals(3, f.clipCount)
    }

    @Test fun splitTooCloseToAnEndIsRefused() {
        assertNull(FilmchenEdit.split(abc, "p1", 199))
        assertNull(FilmchenEdit.split(abc, "p1", 9_801))
        assertNull(FilmchenEdit.split(abc, "nope", 5_000))
        assertTrue(FilmchenEdit.split(abc, "p1", 200) != null)
    }

    @Test fun splitPiecesKeepMuteAndFit() {
        val f = FilmchenEdit.split(FilmchenEdit.setFit(FilmchenEdit.setMuted(abc, "p1", true), "p1", true), "p1", 5_000)!!
        assertTrue(f.clips.take(2).all { it.muted && it.fit })
    }

    @Test fun trimClampsToTheClipAndAMinimumLength() {
        assertEquals(2_000L to 7_000L, FilmchenEdit.trim(abc, "p1", 2_000, 7_000).clips[0].let { it.startMs to it.outMs })
        assertEquals(0L to 10_000L, FilmchenEdit.trim(abc, "p1", -50, 20_000).clips[0].let { it.startMs to it.outMs })
        assertNull(FilmchenEdit.trim(abc, "p1", 0, 10_000).clips[0].endMs)
        // The start wins, the end stays at least MIN_PIECE_MS behind it.
        val crossed = FilmchenEdit.trim(abc, "p1", 6_000, 5_000).clips[0]
        assertEquals(6_000L to 6_000L + FilmchenEdit.MIN_PIECE_MS, crossed.startMs to crossed.outMs)
        val atEnd = FilmchenEdit.trim(abc, "p1", 10_000, 10_000).clips[0]
        assertEquals(10_000L - FilmchenEdit.MIN_PIECE_MS, atEnd.startMs)
    }

    @Test fun trimLeavesAPieceOfUnknownLengthAlone() {
        val unknown = film(piece("p1", dur = 0))
        assertEquals(unknown, FilmchenEdit.trim(unknown, "p1", 1_000, 2_000))
    }

    @Test fun moveClampsTheIndex() {
        assertEquals(listOf("p2", "p3", "p1"), FilmchenEdit.move(abc, "p1", 99).clips.map { it.id })
        assertEquals(listOf("p3", "p1", "p2"), FilmchenEdit.move(abc, "p3", -1).clips.map { it.id })
        assertSame(abc, FilmchenEdit.move(abc, "nope", 0))
    }

    @Test fun removeAndRestoreGoBackToTheOldPlace() {
        val removed = FilmchenEdit.remove(abc, "p2")
        assertEquals(listOf("p1", "p3"), removed.clips.map { it.id })
        assertEquals(RemovedPiece(abc.clips[1], afterId = "p1"), removed.removed.single())
        assertEquals(abc, FilmchenEdit.restore(removed, "p2"))
        // The first piece goes back to the front.
        assertEquals(abc, FilmchenEdit.restore(FilmchenEdit.remove(abc, "p1"), "p1"))
    }

    @Test fun restoreGoesToTheEndWhenItsNeighbourIsGone() {
        val f = FilmchenEdit.remove(FilmchenEdit.remove(abc, "p2"), "p1")
        val back = FilmchenEdit.restore(f, "p2")
        assertEquals(listOf("p3", "p2"), back.clips.map { it.id })
        assertEquals(listOf("p1"), back.removed.map { it.piece.id })
    }

    @Test fun addGivesFreshIdsAfterRemovedOnes() {
        val f = FilmchenEdit.add(FilmchenEdit.remove(abc, "p3"), listOf(piece("", uri = "content://media/picker/0/x/1").copy(imported = true)))
        assertEquals(listOf("p1", "p2", "p4"), f.clips.map { it.id })
        assertTrue(f.clips.last().imported)
    }

    @Test fun formatIsStoredByKeyAndUnknownKeysReadAsAutomatic() {
        assertEquals("1:1", FilmchenEdit.setFormat(abc, FilmFormat.SQUARE).format)
        assertNull(FilmchenEdit.setFormat(abc, null).format)
        assertNull(FilmFormat.of("4:3"))
        assertEquals(FilmFormat.LANDSCAPE, FilmFormat.auto(firstPortrait = false))
        assertEquals(FilmFormat.PORTRAIT, FilmFormat.auto(firstPortrait = null))
    }

    @Test fun withIdsNumbersOnlyMissingOnesAndIsStable() {
        val raw = film(piece("p2"), piece(""), piece("")).copy(removed = listOf(RemovedPiece(piece(""))))
        val ided = raw.withIds()
        assertEquals(listOf("p2", "p3", "p4"), ided.clips.map { it.id })
        assertEquals("p5", ided.removed.single().piece.id)
        assertEquals(ided, raw.withIds())
        assertSame(ided, ided.withIds())
    }

    @Test fun ownRecordingsSkipImportsAndDuplicates() {
        val picker = piece("p9", uri = "content://media/picker/0/x/9").copy(imported = true)
        val f = FilmchenEdit.split(abc, "p1", 5_000)!!.let { FilmchenEdit.add(it, listOf(picker)) }.let { FilmchenEdit.remove(it, "p3") }
        assertEquals(abc.clips.map { it.uri }, f.ownRecordings.sorted())
        assertEquals(abc.clips.map { it.uri }.toSet() + picker.uri, f.allUris)
    }
}
