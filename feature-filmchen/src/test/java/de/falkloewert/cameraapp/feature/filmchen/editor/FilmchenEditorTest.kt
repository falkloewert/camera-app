package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmchenEditorTest {
    private fun piece(id: String, len: Long = 2_000) = FilmchenClip("u$id", addedAt = 1, durationMs = len, id = id)

    private val film = Filmchen(
        folder = "2026-12-07",
        createdAt = 1,
        updatedAt = 5,
        clips = listOf(piece("p1"), piece("p2", 3_000), piece("p3")),
    )

    @Test fun everyStepIsSavedFromTheStateItWasMadeOnAndUndoRedoWalkBack() {
        val saves = mutableListOf<Pair<Filmchen, Filmchen>>()
        val editor = FilmchenEditorState(film) { expected, next -> saves += expected to next }

        assertTrue(editor.apply { FilmchenEdit.split(it, "p2", 1_000) })
        val cut = editor.filmchen
        assertTrue(editor.apply { FilmchenEdit.setMuted(it, "p4", true) })
        val muted = editor.filmchen
        assertEquals(listOf(film to cut, cut to muted), saves)
        assertTrue(editor.canUndo)
        assertFalse(editor.canRedo)

        editor.undo()
        editor.undo()
        assertEquals(film, editor.filmchen)
        assertEquals(listOf(muted to cut, cut to film), saves.drop(2))
        assertFalse(editor.canUndo)

        editor.redo()
        assertEquals(cut, editor.filmchen)
        // A new step drops what could be redone.
        editor.apply { FilmchenEdit.move(it, "p1", 3) }
        assertFalse(editor.canRedo)
        assertEquals(6, saves.size)
    }

    @Test fun aRefusedOrEmptyChangeIsNoStep() {
        val saves = mutableListOf<Pair<Filmchen, Filmchen>>()
        val editor = FilmchenEditorState(film) { expected, next -> saves += expected to next }
        assertFalse(editor.apply { FilmchenEdit.split(it, "p1", 50) })
        assertTrue(editor.apply { FilmchenEdit.move(it, "p1", 0) })
        assertTrue(saves.isEmpty())
        assertFalse(editor.canUndo)
    }

    @Test fun theSelectionGoesWhenItsPieceGoes() {
        val editor = FilmchenEditorState(film) { _, _ -> }
        editor.selectedId = "p2"
        editor.apply { FilmchenEdit.remove(it, "p2") }
        assertNull(editor.selectedId)
        editor.undo()
        assertNull(editor.selectedId)
    }

    @Test fun reloadStartsOver() {
        val editor = FilmchenEditorState(film) { _, _ -> }
        editor.apply { FilmchenEdit.remove(it, "p1") }
        val outside = film.copy(customName = "Urlaub")
        editor.reload(outside)
        assertEquals(outside, editor.filmchen)
        assertFalse(editor.canUndo)
    }

    @Test fun timelineKeepsCutLengthOfMissingClipsSoNothingShifts() {
        // 2 s, missing (3 s), 2 s at 0.01 px/ms (10 px per second): missing keeps its 30 px and 3 s in the timeline (#113).
        val layout = TimelineLayout(film.clips, missingUris = setOf("up2"), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(listOf(0f, 20f, 50f), layout.spans.map { it.x })
        assertEquals(70f, layout.widthPx)
        assertEquals(7_000L, layout.totalMs)
        assertEquals(listOf("p1", "p2", "p3"), layout.timed.map { it.piece.id })
        assertEquals(listOf("p1", "p3"), layout.playable.map { it.piece.id })
        assertTrue(layout.spans[1].missing)
        assertEquals(2_000L to 5_000L, layout.spans[1].let { it.startMs to it.endMs })

        assertEquals(10f, layout.xOf(1_000))
        // The cut between p1 and missing p2 belongs to p2; playback walks through p2 instead of skipping it.
        assertEquals(20f, layout.xOf(2_000))
        assertEquals(35f, layout.xOf(3_500))
        assertEquals(50f, layout.xOf(5_000))
        assertEquals(70f, layout.xOf(7_000))

        assertEquals(1_000L, layout.timeAt(10f))
        assertEquals(3_500L, layout.timeAt(35f)) // middle of the missing placeholder
        assertEquals(6_000L, layout.timeAt(60f))
        assertEquals(7_000L, layout.timeAt(500f))
        assertEquals(0L, layout.timeAt(-5f))

        assertEquals("p2" to 0L, layout.timedAt(2_000)!!.let { it.first.piece.id to it.second })
        assertEquals("p2" to 1_500L, layout.timedAt(3_500)!!.let { it.first.piece.id to it.second })
        assertEquals("p3" to 0L, layout.timedAt(5_000)!!.let { it.first.piece.id to it.second })
        assertEquals("p3" to 2_000L, layout.timedAt(7_000)!!.let { it.first.piece.id to it.second })
        assertEquals(listOf(0f, 20f, 50f, 70f), layout.edges)

        // Restoring p2 keeps every x, startMs, endMs and totalMs identical: nothing shifts.
        val restored = TimelineLayout(film.clips, missingUris = emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(restored.totalMs, layout.totalMs)
        assertEquals(restored.edges, layout.edges)
        assertEquals(restored.spans.map { it.startMs to it.endMs }, layout.spans.map { it.startMs to it.endMs })
    }

    @Test fun missingSlowedPieceKeepsFilmLengthAndPlaysPlaceholderAtOneX() {
        val slowed = FilmchenEdit.setRate(film, "p2", 0.5)
        val layout = TimelineLayout(slowed.clips, missingUris = setOf("up2"), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(10_000L, layout.totalMs)
        assertEquals(6_000L, layout.spans[1].piece.filmMs)
        assertEquals(1.0, layout.spans[1].playbackRate, 0.0)
        assertEquals(1.0, layout.spans[0].playbackRate, 0.0)
    }

    @Test fun missingClipWithoutKnownDurationFallsBackToPlaceholderWidth() {
        val unknown = film.copy(clips = listOf(piece("p1"), piece("p2", 0), piece("p3")))
        val layout = TimelineLayout(unknown.clips, missingUris = setOf("up2"), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(listOf(0f, 20f, 70f), layout.spans.map { it.x })
        assertEquals(4_000L, layout.totalMs)
        assertEquals(listOf("p1", "p3"), layout.timed.map { it.piece.id })
        assertEquals(2_000L, layout.timeAt(45f))
    }

    @Test fun timelineCountsTrimmedLengths() {
        val trimmed = FilmchenEdit.trim(film, "p2", 500, 1_500)
        val layout = TimelineLayout(trimmed.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(5_000L, layout.totalMs)
        assertEquals(2_000L to 3_000L, layout.spans[1].let { it.startMs to it.endMs })
    }

    @Test fun aSlowedPieceIsLongerOnTheTimelineAndOthersStay() {
        val slow = FilmchenEdit.setRate(film, "p1", 0.5)
        val layout = TimelineLayout(slow.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        val before = TimelineLayout(film.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(before.spans[0].endMs * 2, layout.spans[0].endMs)
        assertEquals(before.totalMs + before.spans[0].endMs, layout.totalMs)
        assertEquals(before.spans[1].endMs - before.spans[1].startMs, layout.spans[1].endMs - layout.spans[1].startMs)
        assertEquals(before.spans[0].width * 2, layout.spans[0].width, 1e-3f)
        // A faster piece is shorter on the timeline.
        val fast = FilmchenEdit.setRate(film, "p1", 2.0)
        val fastLayout = TimelineLayout(fast.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(before.spans[0].endMs / 2, fastLayout.spans[0].endMs)
        assertEquals(1.0, fastLayout.spans[0].piece.playbackRate, 0.0)
    }

    @Test fun steppingBackwardAtUntrimmedPieceStartCrossesIntoPreviousPiece() {
        // Untrimmed clip (pieceStartMs = 0) starting at film time 2000 ms, playhead at exact cut (offset = 0):
        // must step to 1999 ms instead of getting stuck at 2000 ms.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, rate = 1.0, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // At film start (0 ms), clamps to 0.
        assertEquals(0L, stepFilmTime(spanStartMs = 0, pieceStartMs = 0, pieceFilmMs = 3_000, rate = 1.0, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // 10 ms into untrimmed clip steps to its first frame (2000), then next tap crosses to 1999.
        val firstFrame = stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, rate = 1.0, offsetMs = 10, frameMs = DEFAULT_FRAME_MS, step = -1)
        assertEquals(2_000L, firstFrame)
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, rate = 1.0, offsetMs = firstFrame - 2_000, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Trimmed clip (pieceStartMs = 500) at offset 0 crosses to 1999.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 500, pieceFilmMs = 3_000, rate = 1.0, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Slow-motion (0.5x) forward step advances by 2x one frame; stepping past end lands on next piece start.
        assertEquals(2_066L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 6_000, rate = 0.5, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = 1))
        assertEquals(5_000L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, rate = 1.0, offsetMs = 2_990, frameMs = DEFAULT_FRAME_MS, step = 1))
        // Faster (2x): one frame of the clip is 1/2 frame of film time, 33 ms clip = 16.5 ms film.
        assertEquals(2_017L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 1_500, rate = 2.0, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = 1))
    }
}
