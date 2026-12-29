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

    @Test fun slowMotionLengthensOnlyThatPiece() {
        val f = FilmchenEdit.setRate(abc, "p2", 0.5)
        assertEquals(listOf(1.0, 0.5, 1.0), f.clips.map { it.playbackRate })
        assertEquals(10_000L, f.clips[1].lengthMs) // the range stays in clip time
        assertEquals(20_000L, f.clips[1].filmMs)
        assertEquals(40_000L, f.totalDurationMs)
        // Fractions and faster rates: 0.2x is five times longer, 0.75x four thirds, 2x half, 20x a twentieth.
        assertEquals(50_000L, FilmchenEdit.setRate(abc, "p2", 0.2).clips[1].filmMs)
        assertEquals(13_333L, FilmchenEdit.setRate(abc, "p2", 0.75).clips[1].filmMs)
        assertEquals(5_000L, FilmchenEdit.setRate(abc, "p2", 2.0).clips[1].filmMs)
        assertEquals(6_667L, FilmchenEdit.setRate(abc, "p2", 1.5).clips[1].filmMs)
        assertEquals(500L, FilmchenEdit.setRate(abc, "p2", 20.0).clips[1].filmMs)
        assertEquals(1.0, FilmchenEdit.setRate(f, "p2", 1.0).clips[1].playbackRate, 0.0)
    }

    @Test fun theTempoLeavesTheSoundAloneAndUnknownRatesAreRefused() {
        val muted = FilmchenEdit.setMuted(abc, "p2", true)
        for (rate in FilmchenEdit.RATES) {
            assertEquals(false, FilmchenEdit.setRate(abc, "p2", rate).clips[1].muted)
            assertEquals(true, FilmchenEdit.setRate(muted, "p2", rate).clips[1].muted)
        }
        // Unknown or non-scale rates, negatives and 0 leave the piece unchanged; same rate is no change.
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", 1.0))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", 4.2))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", 0.33))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", 0.0))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", -1.0))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p2", 100.0))
        // An old 2x slower piece already is 0.5x: same rate, no change (keeps the old field).
        val legacy = film(piece("p1").copy(speed = 2))
        assertEquals(legacy, FilmchenEdit.setRate(legacy, "p1", 0.5))
    }

    @Test fun tempoIsOneTruthEvenForOddManifests() {
        assertEquals(1.0, piece("p1").copy(speed = 0).playbackRate, 0.0)
        assertEquals(10_000L, piece("p1").copy(speed = 0).filmMs)
        assertEquals(FilmchenEdit.LEGACY_RATE_THREE_TIMES_SLOWER, piece("p1").copy(speed = 7).playbackRate, 0.0)
        assertEquals(30_000L, piece("p1").copy(speed = 7).filmMs)
        assertEquals(FilmchenEdit.LEGACY_RATE_TWICE_SLOWER, piece("p1").copy(speed = 2).playbackRate, 0.0)
        assertEquals(20_000L, piece("p1").copy(speed = 2).filmMs)
        assertEquals(30_000L, piece("p1").copy(speed = 3).filmMs)
        // The new rate wins over the old field and reads tolerant: junk reads as 1x, the range is 0.2..20.
        assertEquals(2.0, piece("p1").copy(speed = 2, rate = 2.0).playbackRate, 0.0)
        assertEquals(1.0, piece("p1").copy(rate = 0.0).playbackRate, 0.0)
        assertEquals(1.0, piece("p1").copy(rate = -2.0).playbackRate, 0.0)
        assertEquals(1.0, piece("p1").copy(rate = Double.NaN).playbackRate, 0.0)
        assertEquals(1.0, piece("p1").copy(rate = Double.POSITIVE_INFINITY).playbackRate, 0.0)
        assertEquals(20.0, piece("p1").copy(rate = 1000.0).playbackRate, 0.0)
        assertEquals(0.2, piece("p1").copy(rate = 0.01).playbackRate, 0.0)
        // A value within the range but not on the scale stays exact (e.g. a hand-edited 0.33x).
        val odd = piece("p1").copy(rate = 0.33)
        assertEquals(0.33, odd.playbackRate, 0.0)
        assertEquals(30_303L, odd.filmMs)
        val photo = FilmchenEdit.photoPiece("content://media/external/images/media/9", 2).copy(id = "p1", speed = 2, rate = 2.0)
        assertEquals(1.0, photo.playbackRate, 0.0)
        assertEquals(photo.lengthMs, photo.filmMs)
        assertEquals(film(photo), FilmchenEdit.setRate(film(photo), "p1", 0.5))
    }

    @Test fun aSplitInASlowedPieceCutsWhereTheLineIsInTheClip() {
        // The film line 6 s into a 0.5x piece is 3 s into the clip.
        val slow = FilmchenEdit.setRate(abc, "p1", 0.5)
        val at = slow.clips[0].startMs + (6_000L * slow.clips[0].playbackRate).toLong()
        val halves = FilmchenEdit.split(slow, "p1", at)!!
        assertEquals(3_000L, halves.clips[0].lengthMs)
        assertEquals(6_000L, halves.clips[0].filmMs)
        assertEquals(14_000L, halves.clips[1].filmMs)
        assertEquals(listOf(0.5, 0.5), halves.clips.take(2).map { it.playbackRate })
    }

    @Test fun aPhotoHasNoTempoAndASplitKeepsIt() {
        val withPhoto = FilmchenEdit.add(abc, listOf(FilmchenEdit.photoPiece("content://media/external/images/media/9", 2)))
        assertEquals(withPhoto, FilmchenEdit.setRate(withPhoto, "p4", 0.5))
        val halves = FilmchenEdit.split(FilmchenEdit.setRate(abc, "p1", 0.5), "p1", 4_000)!!
        assertEquals(listOf(0.5, 0.5), halves.clips.take(2).map { it.playbackRate })
        assertEquals(20_000L, halves.clips[0].filmMs + halves.clips[1].filmMs)
        // Trimming works in clip time.
        assertEquals(12_000L, FilmchenEdit.trim(FilmchenEdit.setRate(abc, "p1", 0.5), "p1", 4_000, 10_000).clips[0].filmMs)
        // A faster piece shrinks on the timeline.
        assertEquals(5_000L, FilmchenEdit.setRate(abc, "p1", 2.0).clips[0].filmMs)
    }

    @Test fun aSlowMotionsTemposCountInRealTimeAndEndWhereTheFilesRateDoes() {
        assertEquals(FilmchenEdit.RATES, FilmchenEdit.tempos(1.0))
        assertEquals(listOf(0.125, 0.2, 0.25), FilmchenEdit.tempos(4.0).take(3))
        assertEquals(5.0, FilmchenEdit.tempos(4.0).last(), 0.0)
        assertEquals(listOf(0.125, 0.2), FilmchenEdit.tempos(8.0).take(2))
        assertEquals(2.5, FilmchenEdit.tempos(8.0).last(), 0.0)
        // 480 fps: as recorded is slower than any other.
        assertEquals(0.0625, FilmchenEdit.tempos(16.0).first(), 0.0)
        assertEquals(4.0, FilmchenEdit.setRate(abc, "p1", 1.0, realTimeRate = 4.0).clips[0].playbackRate, 0.0)
        assertEquals(0.5, FilmchenEdit.setRate(abc, "p1", 0.125, realTimeRate = 4.0).clips[0].playbackRate, 0.0)
        assertEquals(abc, FilmchenEdit.setRate(abc, "p1", 0.25, realTimeRate = 4.0))
        assertEquals(abc, FilmchenEdit.setRate(abc, "p1", 10.0, realTimeRate = 4.0))
        assertEquals("only for a slow motion", abc, FilmchenEdit.setRate(abc, "p1", 0.125))
    }

    @Test fun theHandlesOfTheSpeedRange() {
        fun ranged(f: Filmchen, from: Long, to: Long) = FilmchenEdit.setSpeedRange(f, "p1", from, to, 4.0)
        val f = ranged(abc, 2_000, 8_000)
        assertEquals(SpeedRange(2_000, 8_000, 4.0), f.clips[0].speedRange)
        assertEquals(7_000L, f.clips[0].filmMs)
        // Both outside again: no range. The tempo stays.
        assertEquals(abc, ranged(f, 0, 10_000))
        assertEquals("too short", f, ranged(f, 5_000, 5_033))
        assertEquals(f.clips[0].speedRange, FilmchenEdit.setRate(f, "p1", 0.5, 4.0).clips[0].speedRange)
        val photo = film(FilmchenEdit.photoPiece("content://media/external/images/media/9", 2).copy(id = "p1"))
        assertEquals(photo, ranged(photo, 1_000, 2_000))
    }

    @Test fun aHandleAtThePiecesEndStaysThereWhenThePieceGetsLonger() {
        val cut = FilmchenEdit.trim(abc, "p1", 2_000, 7_000)
        val f = FilmchenEdit.setSpeedRange(cut, "p1", 4_000, 7_000, 4.0)
        assertEquals(SpeedRange(4_000, 10_000, 4.0), f.clips[0].speedRange)
        assertEquals(SpeedRange(0, 6_000, 4.0), FilmchenEdit.setSpeedRange(cut, "p1", 2_000, 6_000, 4.0).clips[0].speedRange)
        // Cut into the range, a handle that is out of sight keeps its place.
        val inside = FilmchenEdit.trim(FilmchenEdit.setSpeedRange(abc, "p1", 1_000, 8_000, 4.0), "p1", 3_000, 10_000)
        assertEquals(SpeedRange(1_000, 6_000, 4.0), FilmchenEdit.setSpeedRange(inside, "p1", 3_000, 6_000, 4.0).clips[0].speedRange)
    }

    @Test fun aPieceBesideTheRangeStartsAnewInRealTime() {
        val f = FilmchenEdit.setSpeedRange(abc, "p1", 6_000, 8_000, 4.0)
        val beside = FilmchenEdit.split(f, "p1", 5_000)!!
        assertEquals(4.0, beside.clips[0].asSeen.playbackRate, 0.0)
        assertEquals(beside.clips[1], beside.clips[1].asSeen)
        assertEquals("already in real time", beside, FilmchenEdit.setRate(beside, "p1", 1.0, 4.0))
        val slowed = FilmchenEdit.setRate(beside, "p1", 0.25, 4.0).clips[0]
        assertEquals(1.0, slowed.playbackRate, 0.0)
        assertEquals(5_000L, slowed.filmMs)
        // New handles there: nothing gets slower by itself.
        val again = FilmchenEdit.setSpeedRange(beside, "p1", 1_000, 3_000, 4.0).clips[0]
        assertEquals(beside.clips[0].filmMs, again.filmMs)
    }

    @Test fun aBrokenRangeInAManifestReadsAsNormal() {
        for (odd in listOf(0.0, -4.0, Double.NaN)) {
            assertEquals(10_000L, piece("p1").copy(speedRange = SpeedRange(2_000, 8_000, odd)).filmMs)
        }
    }
}
