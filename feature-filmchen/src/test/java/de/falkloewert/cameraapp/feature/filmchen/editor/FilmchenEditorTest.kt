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

    @Test fun timelineMapsTimeAndPixelsAndSkipsMissingClips() {
        // 2 s, missing (3 s), 2 s at 0.01 px/ms (10 px per second); missing pieces are 50 px wide.
        val layout = TimelineLayout(film.clips, missingUris = setOf("up2"), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(listOf(0f, 20f, 70f), layout.spans.map { it.x })
        assertEquals(90f, layout.widthPx)
        assertEquals(4_000L, layout.totalMs)
        assertEquals(listOf("p1", "p3"), layout.playable.map { it.piece.id })

        assertEquals(10f, layout.xOf(1_000))
        // The cut between p1 and p3 belongs to p3, past the placeholder.
        assertEquals(70f, layout.xOf(2_000))
        assertEquals(90f, layout.xOf(4_000))

        assertEquals(1_000L, layout.timeAt(10f))
        assertEquals(2_000L, layout.timeAt(45f)) // on the placeholder
        assertEquals(3_000L, layout.timeAt(80f))
        assertEquals(4_000L, layout.timeAt(500f))
        assertEquals(0L, layout.timeAt(-5f))

        assertEquals("p3" to 0L, layout.playableAt(2_000)!!.let { it.first.piece.id to it.second })
        assertEquals("p3" to 2_000L, layout.playableAt(4_000)!!.let { it.first.piece.id to it.second })
        assertEquals(listOf(0f, 20f, 70f, 90f), layout.edges)
    }

    @Test fun timelineCountsTrimmedLengths() {
        val trimmed = FilmchenEdit.trim(film, "p2", 500, 1_500)
        val layout = TimelineLayout(trimmed.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(5_000L, layout.totalMs)
        assertEquals(2_000L to 3_000L, layout.spans[1].let { it.startMs to it.endMs })
    }

    @Test fun aSlowedPieceIsLongerOnTheTimelineAndOthersStay() {
        val slow = FilmchenEdit.setSpeed(film, "p1", 3)
        val layout = TimelineLayout(slow.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        val before = TimelineLayout(film.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(before.spans[0].endMs * 3, layout.spans[0].endMs)
        assertEquals(before.totalMs + 2 * before.spans[0].endMs, layout.totalMs)
        assertEquals(before.spans[1].endMs - before.spans[1].startMs, layout.spans[1].endMs - layout.spans[1].startMs)
        assertEquals(before.spans[0].width * 3, layout.spans[0].width, 1e-3f)
    }

    @Test fun steppingBackwardAtUntrimmedPieceStartCrossesIntoPreviousPiece() {
        // Untrimmed clip (pieceStartMs = 0) starting at film time 2000 ms, playhead at exact cut (offset = 0):
        // must step to 1999 ms instead of getting stuck at 2000 ms.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, speed = 1, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // At film start (0 ms), clamps to 0.
        assertEquals(0L, stepFilmTime(spanStartMs = 0, pieceStartMs = 0, pieceFilmMs = 3_000, speed = 1, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // 10 ms into untrimmed clip steps to its first frame (2000), then next tap crosses to 1999.
        val firstFrame = stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, speed = 1, offsetMs = 10, frameMs = DEFAULT_FRAME_MS, step = -1)
        assertEquals(2_000L, firstFrame)
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, speed = 1, offsetMs = firstFrame - 2_000, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Trimmed clip (pieceStartMs = 500) at offset 0 crosses to 1999.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 500, pieceFilmMs = 3_000, speed = 1, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Slow-motion (2x) forward step advances by 2x one frame; stepping past end lands on next piece start.
        assertEquals(2_066L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 6_000, speed = 2, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = 1))
        assertEquals(5_000L, stepFilmTime(spanStartMs = 2_000, pieceStartMs = 0, pieceFilmMs = 3_000, speed = 1, offsetMs = 2_990, frameMs = DEFAULT_FRAME_MS, step = 1))
    }
}
