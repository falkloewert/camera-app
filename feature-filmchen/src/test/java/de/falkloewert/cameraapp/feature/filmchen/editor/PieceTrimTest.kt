package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.ui.geometry.Offset
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PieceTrimTest {
    private val video = FilmchenClip("u", addedAt = 1, durationMs = 5_000, id = "p1", startMs = 1_000, endMs = 4_000)
    private val photo = FilmchenEdit.photoPiece("img", 1).copy(id = "p1")

    @Test fun eachStepMovesOnlyItsOwnEndByHalfASecond() {
        assertEquals(1_500L, TrimStep.START_SHORTER.target(video))
        assertEquals(500L, TrimStep.START_LONGER.target(video))
        assertEquals(3_500L, TrimStep.END_SHORTER.target(video))
        assertEquals(4_500L, TrimStep.END_LONGER.target(video))
        assertEquals(1_500L..4_000L, video.trimmedTo(left = true, clipMs = 1_500))
        assertEquals(1_000L..3_500L, video.trimmedTo(left = false, clipMs = 3_500))
    }

    @Test fun aStepIsHalfASecondOfFilmAtAnyTempo() {
        assertEquals(2_000L, TrimStep.START_SHORTER.target(video.copy(rate = 2.0)))
        assertEquals(1_250L, TrimStep.START_SHORTER.target(video.copy(rate = 0.5)))
    }

    @Test fun stepsStopAtTheClipAndTheShortestPieceAndAreThenNotOffered() {
        val whole = video.copy(startMs = 0, endMs = null)
        assertNull(TrimStep.START_LONGER.target(whole))
        assertNull(TrimStep.END_LONGER.target(whole))
        val short = video.copy(startMs = 1_000, endMs = 1_300)
        assertEquals(1_100L, TrimStep.START_SHORTER.target(short))
        assertEquals(1_200L, TrimStep.END_SHORTER.target(short))
        val shortest = video.copy(startMs = 1_000, endMs = 1_000 + FilmchenEdit.MIN_PIECE_MS)
        assertNull(TrimStep.START_SHORTER.target(shortest))
        assertNull(TrimStep.END_SHORTER.target(shortest))
    }

    @Test fun aPhotoOnlyStandsShorterOrLonger() {
        assertNull(photo.trimRange(left = true))
        assertNull(TrimStep.START_SHORTER.target(photo))
        assertNull(TrimStep.START_LONGER.target(photo))
        assertEquals(2_500L, TrimStep.END_SHORTER.target(photo))
        assertEquals(3_500L, TrimStep.END_LONGER.target(photo))
        assertNull(TrimStep.END_LONGER.target(photo.copy(endMs = FilmchenEdit.MAX_HOLD_MS)))
        assertNull(TrimStep.END_SHORTER.target(photo.copy(endMs = FilmchenEdit.MIN_HOLD_MS)))
    }

    @Test fun aClipOfUnknownLengthOffersNothing() {
        assertTrue(TrimStep.entries.all { it.target(video.copy(durationMs = 0, startMs = 0, endMs = null)) == null })
    }

    @Test fun whatIsOfferedIsWhatTheEditTakesOver() {
        for (piece in listOf(video, photo, video.copy(rate = 3.0), video.copy(startMs = 0, endMs = 300))) {
            val film = Filmchen("2026-12-24", createdAt = 1, updatedAt = 1, clips = listOf(piece))
            for (step in TrimStep.entries) {
                val target = step.target(piece) ?: continue
                val range = piece.trimmedTo(step.left, target)!!
                val next = FilmchenEdit.trim(film, piece.id, range.first, range.last).clips.single()
                assertNotEquals("$step", piece, next)
                assertEquals("$step", range, next.startMs..next.outMs)
            }
        }
    }

    @Test fun handlesTake48DpAroundTheirBarAndNeverOverlap() {
        // 18 px bar, 48 px touch: 15 px on each side of the bar.
        assertEquals(85f, handleTouchX(100f, 400f, left = true, bar = 18f, touch = 48f), 0f)
        assertEquals(467f, handleTouchX(100f, 400f, left = false, bar = 18f, touch = 48f), 0f)
        for (width in listOf(1f, 12f, 40f, 66f, 67f, 500f)) {
            val startsUntil = handleTouchX(100f, width, left = true, bar = 18f, touch = 48f) + 48f
            val endsFrom = handleTouchX(100f, width, left = false, bar = 18f, touch = 48f)
            assertFalse("width $width", startsUntil > endsFrom)
        }
    }

    @Test fun aLoneFingerTakesTheHandleOnlyByADragAlongTheTimeline() {
        val along = HandleClaim(slop = 8f)
        assertEquals(HandleClaim.Verdict.WAIT, along.move(Offset(-5f, 1f), fingers = 1))
        assertEquals(HandleClaim.Verdict.TAKE, along.move(Offset(-5f, -1f), fingers = 1))
        assertEquals(-2f, along.pastSlop, 0.001f)
        val across = HandleClaim(slop = 8f)
        assertEquals(HandleClaim.Verdict.LEAVE, across.move(Offset(5f, 9f), fingers = 1))
    }

    @Test fun aSecondFingerAnywhereOnTheTimelineKeepsTheHandleOut() {
        assertEquals(HandleClaim.Verdict.LEAVE, HandleClaim(slop = 8f).move(Offset(40f, 0f), fingers = 2))
        val later = HandleClaim(slop = 8f)
        assertEquals(HandleClaim.Verdict.WAIT, later.move(Offset(6f, 0f), fingers = 1))
        assertEquals(HandleClaim.Verdict.LEAVE, later.move(Offset(6f, 0f), fingers = 2))
    }

    @Test fun aFingerThatTremblesOnTheSpotNeverTakesTheHandle() {
        val claim = HandleClaim(slop = 8f)
        repeat(50) { assertEquals(HandleClaim.Verdict.WAIT, claim.move(Offset(if (it % 2 == 0) 3f else -3f, 0f), fingers = 1)) }
    }

    @Test fun barsThatAreTheSameChangeInPlace() {
        val tempo = EditorBar.Tempo(video)
        assertEquals(tempo.key, EditorBar.Tempo(video.copy(rate = 2.0)).key)
        assertNotEquals(tempo.key, EditorBar.Tempo(video.copy(id = "p2")).key)
        assertEquals(EditorBar.Trashed(true).key, EditorBar.Trashed(false).key)
        assertEquals(EditorBar.Tools(null).key, EditorBar.Tools(photo).key)
        assertNotEquals(EditorBar.Tools(null).key, EditorBar.Trashed(true).key)
    }
}
