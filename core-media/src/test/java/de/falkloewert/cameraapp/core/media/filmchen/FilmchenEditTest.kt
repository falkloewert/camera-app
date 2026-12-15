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

    private val withPhoto = film(piece("p1"), FilmchenEdit.photoPiece("content://media/external/images/media/9", 2).copy(id = "p2"))

    @Test fun aPhotoStandsThreeSecondsAndItsHoldIsSetInTenthsWithinBounds() {
        assertEquals(13_000L, withPhoto.totalDurationMs)
        assertEquals(3_400L, FilmchenEdit.setHold(withPhoto, "p2", 3_449).clips[1].lengthMs)
        assertEquals(3_500L, FilmchenEdit.setHold(withPhoto, "p2", 3_450).clips[1].lengthMs)
        assertEquals(500L, FilmchenEdit.setHold(withPhoto, "p2", 10).clips[1].lengthMs)
        assertEquals(10_000L, FilmchenEdit.setHold(withPhoto, "p2", 60_000).clips[1].lengthMs)
        // A video has no hold time.
        assertEquals(withPhoto, FilmchenEdit.setHold(withPhoto, "p1", 3_000))
    }

    @Test fun aPhotosHandlesSetItsHoldAndNeverMoveItsStart() {
        val longer = FilmchenEdit.trim(withPhoto, "p2", -1_000, 3_000).clips[1]
        assertEquals(0L to 4_000L, longer.startMs to longer.outMs)
        val shorter = FilmchenEdit.trim(withPhoto, "p2", 0, 2_000).clips[1]
        assertEquals(0L to 2_000L, shorter.startMs to shorter.outMs)
    }

    @Test fun aPhotoCannotBeSplitOrMutedButZooms() {
        assertNull(FilmchenEdit.split(withPhoto, "p2", 1_500))
        assertEquals(withPhoto, FilmchenEdit.setMuted(withPhoto, "p2", true))
        assertTrue(FilmchenEdit.setZoom(withPhoto, "p2", true).clips[1].zoom)
        assertEquals(withPhoto, FilmchenEdit.setZoom(withPhoto, "p1", true))
    }

    @Test fun theGentleZoomGrowsEvenlyToItsEndScale() {
        assertEquals(1f, FilmchenEdit.zoomAt(0f), 0f)
        assertEquals(1f + (FilmchenEdit.ZOOM_END_SCALE - 1f) / 2, FilmchenEdit.zoomAt(0.5f), 1e-6f)
        assertEquals(FilmchenEdit.ZOOM_END_SCALE, FilmchenEdit.zoomAt(2f), 0f)
    }

    @Test fun slowMotionLengthensOnlyThatPieceAndTurnsItsSoundOff() {
        val f = FilmchenEdit.setSpeed(abc, "p2", 2)
        assertEquals(listOf(1, 2, 1), f.clips.map { it.speed })
        assertEquals(10_000L, f.clips[1].lengthMs) // the range stays in clip time
        assertEquals(20_000L, f.clips[1].filmMs)
        assertEquals(40_000L, f.totalDurationMs)
        assertEquals(listOf(false, true, false), f.clips.map { it.muted })
        assertEquals(30_000L, FilmchenEdit.setSpeed(abc, "p2", 3).clips[1].filmMs)
    }

    @Test fun onlyTheStepFromOneTimesTurnsTheSoundOffAndUnknownSpeedsAreRefused() {
        val slow = FilmchenEdit.setSpeed(abc, "p2", 3)
        // The user's own choice stays: sound turned on again at 3x is not turned off by 3x -> 2x, nor on or off by 1x.
        val unmuted = FilmchenEdit.setMuted(slow, "p2", false)
        assertEquals(false, FilmchenEdit.setSpeed(unmuted, "p2", 2).clips[1].muted)
        assertEquals(false, FilmchenEdit.setSpeed(unmuted, "p2", 1).clips[1].muted)
        assertEquals(true, FilmchenEdit.setSpeed(slow, "p2", 1).clips[1].muted)
        val mutedBefore = FilmchenEdit.setMuted(abc, "p2", true)
        assertEquals(true, FilmchenEdit.setSpeed(FilmchenEdit.setSpeed(mutedBefore, "p2", 2), "p2", 1).clips[1].muted)
        assertEquals(abc, FilmchenEdit.setSpeed(abc, "p2", 1))
        assertEquals(abc, FilmchenEdit.setSpeed(abc, "p2", 4))
        assertEquals(abc, FilmchenEdit.setSpeed(abc, "p2", 1))
        assertEquals(abc, FilmchenEdit.setSpeed(abc, "p2", 0))
        // The Sound button can turn the sound on again at 3x.
        assertEquals(false, FilmchenEdit.setMuted(slow, "p2", false).clips[1].muted)
    }

    @Test fun tempoIsOneTruthEvenForOddManifests() {
        assertEquals(1, piece("p1").copy(speed = 0).tempo)
        assertEquals(10_000L, piece("p1").copy(speed = 0).filmMs)
        assertEquals(3, piece("p1").copy(speed = 7).tempo)
        val photo = FilmchenEdit.photoPiece("content://media/external/images/media/9", 2).copy(speed = 2)
        assertEquals(1, photo.tempo)
        assertEquals(photo.lengthMs, photo.filmMs)
    }

    @Test fun aSplitInASlowedPieceCutsWhereTheLineIsInTheClip() {
        // The film line 6 s into a 2x piece is 3 s into the clip.
        val slow = FilmchenEdit.setSpeed(abc, "p1", 2)
        val at = slow.clips[0].startMs + 6_000L / slow.clips[0].tempo
        val halves = FilmchenEdit.split(slow, "p1", at)!!
        assertEquals(3_000L, halves.clips[0].filmMs / 2)
        assertEquals(6_000L, halves.clips[0].filmMs)
        assertEquals(14_000L, halves.clips[1].filmMs)
    }

    @Test fun aPhotoHasNoTempoAndASplitKeepsIt() {
        val withPhoto = FilmchenEdit.add(abc, listOf(FilmchenEdit.photoPiece("content://media/external/images/media/9", 2)))
        assertEquals(withPhoto, FilmchenEdit.setSpeed(withPhoto, "p4", 2))
        val halves = FilmchenEdit.split(FilmchenEdit.setSpeed(abc, "p1", 2), "p1", 4_000)!!
        assertEquals(listOf(2, 2), halves.clips.take(2).map { it.speed })
        assertEquals(20_000L, halves.clips[0].filmMs + halves.clips[1].filmMs)
        // Trimming works in clip time.
        assertEquals(12_000L, FilmchenEdit.trim(FilmchenEdit.setSpeed(abc, "p1", 2), "p1", 4_000, 10_000).clips[0].filmMs)
    }

}
