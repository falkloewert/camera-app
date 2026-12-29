package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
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

    @Test fun stabilizationIsSavedPerVideoAndUndoRestoresThePreviousExportKey() {
        val saves = mutableListOf<Filmchen>()
        val editor = FilmchenEditorState(film) { _, next -> saves += next }
        editor.selectedId = "p2"
        editor.apply { FilmchenEdit.setStabilize(it, "p2", true) }
        val on = saves.single()
        assertEquals(listOf(false, true, false), on.clips.map { it.stabilize })
        assertFalse(film.exportKey() == on.exportKey())
        editor.undo()
        assertEquals(film.exportKey(), saves.last().exportKey())
        editor.redo()
        assertEquals(on, saves.last())
        editor.apply { FilmchenEdit.split(it, "p2", 1500) }
        assertEquals(listOf(false, true, true, false), editor.filmchen.clips.map { it.stabilize })
        val photo = film.copy(clips = listOf(FilmchenEdit.photoPiece("img", 1).copy(id = "p1")))
        assertEquals(photo, FilmchenEdit.setStabilize(photo, "p1", true))
    }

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
        assertEquals(listOf(false, true, false), layout.spans.map { it.missing })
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
        assertEquals(1.0, layout.spans[1].rateAt(0), 0.0)
        assertEquals(1.0, layout.spans[0].rateAt(0), 0.0)
    }

    @Test fun missingClipWithoutKnownDurationFallsBackToPlaceholderWidth() {
        val unknown = film.copy(clips = listOf(piece("p1"), piece("p2", 0), piece("p3")))
        val layout = TimelineLayout(unknown.clips, missingUris = setOf("up2"), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(listOf(0f, 20f, 70f), layout.spans.map { it.x })
        assertEquals(4_000L, layout.totalMs)
        assertEquals(listOf("p1", "p3"), layout.timed.map { it.piece.id })
        assertEquals(2_000L, layout.timeAt(45f))
    }

    @Test fun theEditorBeginsAtTheClipJustTaken() {
        val again = film.copy(clips = film.clips + film.clips[1].copy(id = "p4"))
        val layout = TimelineLayout(again.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(5_000L, layout.startOf("up3"))
        assertEquals(7_000L, layout.startOf("up2")) // the last piece of it
        assertEquals(0L, layout.startOf("elsewhere"))
    }

    @Test fun timelineCountsTrimmedLengths() {
        val trimmed = FilmchenEdit.trim(film, "p2", 500, 1_500)
        val layout = TimelineLayout(trimmed.clips, emptySet(), pxPerMs = 0.01f, missingWidthPx = 50f)
        assertEquals(5_000L, layout.totalMs)
        assertEquals(2_000L to 3_000L, layout.spans[1].let { it.startMs to it.endMs })
    }

    @Test fun theTimelineFitsTheFilmWithinItsLimits() {
        val range = 0.01f..0.5f
        assertEquals(0.25f, fittingScale(2_000, 500f, range), 1e-6f) // 2 s fill the room
        assertEquals(0.5f, fittingScale(100, 500f, range), 0f)
        assertEquals(0.01f, fittingScale(600_000, 500f, range), 0f)
        assertEquals(0.01f, fittingScale(0, 500f, range), 0f) // no length known yet
        // The piece just made faster stays wide enough to see.
        assertEquals(0.4f, fittingScale(50_000, 500f, range, pieceMs = 250, minPiecePx = 100f), 1e-6f)
        assertEquals(0.25f, fittingScale(2_000, 500f, range, pieceMs = 2_000, minPiecePx = 100f), 1e-6f)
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
        assertEquals(2.0, fastLayout.spans[0].piece.playbackRate, 0.0)
    }

    private fun layout(vararg pieces: FilmchenClip) = TimelineLayout(pieces.toList(), emptySet(), pxPerMs = 1f, missingWidthPx = 50f)

    @Test fun anEditKeepsTheLineOnThePictureOfTheSelectedPiece() {
        val before = layout(piece("a"), piece("b"), piece("c"))
        val faster = layout(piece("a"), piece("b").copy(rate = 2.0), piece("c"))
        assertEquals(2_750L, faster.timeAfter(before, "b", 3_500)) // was in c, had the line kept its film time
        val trimmed = layout(piece("a"), piece("b").copy(startMs = 500, endMs = 1_000), piece("c"))
        assertEquals(2_300L, trimmed.timeAfter(before, "b", 2_800))
        assertEquals(2_499L, trimmed.timeAfter(before, "b", 3_800)) // that picture is cut off: the nearest one
        val undone = layout(piece("x"), piece("a"), piece("b"), piece("c"))
        assertEquals(5_500L, undone.timeAfter(before, "b", 3_500)) // a piece before it came back
    }

    @Test fun theLineAndThePlayerAgreeThroughASpeedRange() {
        // 4 s of a slow motion saved four times slower: real time, 2 s slow, real time.
        val p = piece("b", len = 4_000).copy(speedRange = SpeedRange(1_000, 3_000, 4.0))
        val span = layout(piece("a"), p).spans[1]
        assertEquals(2_500L, p.filmMs)
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L), listOf(0L, 250L, 1_250L, 2_250L, 2_500L).map(span::positionAt))
        assertEquals(listOf(0L, 250L, 1_250L, 2_250L, 2_500L), listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L).map(span::offsetAt))
        assertEquals(listOf(4.0, 1.0, 1.0, 4.0), listOf(999L, 1_000L, 2_999L, 3_000L).map(span::rateAt))
        // Set while the line stood on a picture in the middle: it stays there.
        assertEquals(3_250L, layout(piece("a"), p).timeAfter(layout(piece("a"), p.copy(speedRange = null)), "b", 4_000))
    }

    @Test fun withoutASelectionTheLineKeepsItsFilmTime() {
        val before = layout(piece("a"), piece("b"))
        val faster = layout(piece("a"), piece("b").copy(rate = 2.0))
        assertEquals(2_500L, faster.timeAfter(before, null, 2_500))
        assertEquals(3_000L, faster.timeAfter(before, null, 3_500))
    }

    @Test fun theSelectionGoesAlongWithTheLineButNeverStartsByItself() {
        val clips = listOf(piece("a"), piece("b"))
        val editor = FilmchenEditorState(film.copy(clips = clips)) { _, _ -> }
        val layout = layout(*clips.toTypedArray())
        editor.followLine(layout, 2_500)
        assertNull(editor.selectedId)
        editor.selectedId = "a"
        editor.followLine(layout, 1_999)
        assertEquals("a", editor.selectedId)
        editor.followLine(layout, 2_000)
        assertEquals("b", editor.selectedId)
    }

    @Test fun aPieceWithoutLengthDoesNotLoop() {
        val layout = layout(piece("a"), piece("gone", len = 0))
        assertNull(layout.timed("gone"))
        assertNull(layout.timed(null))
        assertEquals("a", layout.timed("a")?.piece?.id)
    }

    private fun steady(rate: Double, startMs: Long = 0) = PieceSpeeds.of(startMs, startMs + 10_000, rate, null)

    @Test fun steppingBackwardAtUntrimmedPieceStartCrossesIntoPreviousPiece() {
        // Untrimmed clip (pieceStartMs = 0) starting at film time 2000 ms, playhead at exact cut (offset = 0):
        // must step to 1999 ms instead of getting stuck at 2000 ms.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, speeds = steady(1.0, 0), pieceFilmMs = 3_000, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // At film start (0 ms), clamps to 0.
        assertEquals(0L, stepFilmTime(spanStartMs = 0, speeds = steady(1.0, 0), pieceFilmMs = 3_000, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // 10 ms into untrimmed clip steps to its first frame (2000), then next tap crosses to 1999.
        val firstFrame = stepFilmTime(spanStartMs = 2_000, speeds = steady(1.0, 0), pieceFilmMs = 3_000, offsetMs = 10, frameMs = DEFAULT_FRAME_MS, step = -1)
        assertEquals(2_000L, firstFrame)
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, speeds = steady(1.0, 0), pieceFilmMs = 3_000, offsetMs = firstFrame - 2_000, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Trimmed clip (pieceStartMs = 500) at offset 0 crosses to 1999.
        assertEquals(1_999L, stepFilmTime(spanStartMs = 2_000, speeds = steady(1.0, 500), pieceFilmMs = 3_000, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = -1))
        // Slow-motion (0.5x) forward step advances by 2x one frame; stepping past end lands on next piece start.
        assertEquals(2_066L, stepFilmTime(spanStartMs = 2_000, speeds = steady(0.5, 0), pieceFilmMs = 6_000, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = 1))
        assertEquals(5_000L, stepFilmTime(spanStartMs = 2_000, speeds = steady(1.0, 0), pieceFilmMs = 3_000, offsetMs = 2_990, frameMs = DEFAULT_FRAME_MS, step = 1))
        // Faster (2x): one frame of the clip is 1/2 frame of film time, 33 ms clip = 16.5 ms film.
        assertEquals(2_017L, stepFilmTime(spanStartMs = 2_000, speeds = steady(2.0, 0), pieceFilmMs = 1_500, offsetMs = 0, frameMs = DEFAULT_FRAME_MS, step = 1))
    }

    @Test fun fastRatesStepEveryFrameForwardAndBackWithoutSticking() {
        fun walk(rate: Double, filmMs: Long, frames: Int): Pair<List<Long>, List<Long>> {
            val forward = mutableListOf(0L)
            while (forward.size < frames) forward += stepFilmTime(2_000, steady(rate), filmMs, forward.last(), DEFAULT_FRAME_MS, 1) - 2_000
            val backFrom = forward[3]
            val back = mutableListOf(backFrom)
            while (back.last() > 0L) back += stepFilmTime(2_000, steady(rate), filmMs, back.last(), DEFAULT_FRAME_MS, -1) - 2_000
            return forward to back
        }
        // 30 fps clip: frame boundaries at film 0, 6.7, 13.3, 20 ... (5x), rounded to whole ms.
        val (f5, b5) = walk(5.0, 600, 6)
        assertEquals(listOf(0L, 7L, 13L, 20L, 27L, 33L), f5)
        assertEquals(listOf(20L, 13L, 7L, 0L), b5)
        val (f10, b10) = walk(10.0, 300, 6)
        assertEquals(listOf(0L, 3L, 7L, 10L, 13L, 17L), f10)
        assertEquals(listOf(10L, 7L, 3L, 0L), b10)
        val (f20, b20) = walk(20.0, 150, 6)
        assertEquals(listOf(0L, 2L, 3L, 5L, 7L, 8L), f20)
        assertEquals(listOf(5L, 3L, 2L, 0L), b20)
        // At the very start a step back still crosses into the previous piece.
        assertEquals(1_999L, stepFilmTime(2_000, steady(5.0), 600, 0L, DEFAULT_FRAME_MS, -1))
    }
}
