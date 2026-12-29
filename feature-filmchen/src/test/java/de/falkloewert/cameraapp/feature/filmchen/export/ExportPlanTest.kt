package de.falkloewert.cameraapp.feature.filmchen.export

import androidx.media3.common.C
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import de.falkloewert.cameraapp.feature.filmchen.editor.ClipInfo
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoDraft
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPlanTest {
    private fun piece(id: String, uri: String = "content://media/$id", dur: Long = 10_000, start: Long = 0, end: Long? = null) =
        FilmchenClip(uri, addedAt = 1, durationMs = dur, id = id, startMs = start, endMs = end)

    private val portrait = ClipInfo(10_000, portrait = true)
    private val landscape = ClipInfo(10_000, portrait = false)

    private fun film(vararg pieces: FilmchenClip, name: String? = null, folder: String = "2026-12-07") =
        Filmchen(folder = folder, createdAt = 1, customName = name, clips = pieces.toList(), updatedAt = 5)

    @Test fun onlyMarkedVideoRangesAreAnalyzedAndOnlyTheFilmIsLimitedTo1080p() {
        val original = piece("p1", start = 1000, end = 3000).copy(imported = true, rate = 2.0, fit = true)
        val f = film(original.copy(stabilize = true), original.copy(id = "p2", muted = true))
        val infos = mapOf(original.uri to portrait.copy(shortSide = 2160))
        assertNull(ExportPlan.bestShortSide(f, infos))
        val plan = ExportPlan.of(f, false, infos, emptyList(), shortSide = 2160)
        assertEquals(1080, plan.shortSide)
        assertEquals(listOf(true, false), plan.pieces.map { it.stabilize })
        assertEquals(listOf(false, true), plan.pieces.map { it.muted })
        assertTrue(plan.pieces.all { it.fit && it.lengthMs == 1000L })
        assertEquals(2000L, plan.analysisMs)
        val cuts = ExportPlan.of(f, true, infos, emptyList())
        assertTrue(cuts.pieces.none { it.stabilize })
        assertEquals(0L, cuts.analysisMs)
        assertEquals(2160, ExportPlan.bestShortSide(FilmchenEdit.setStabilize(f, "p1", false), infos))
    }

    @Test fun tempoLengthensOrShortensTheFilmPieceButNotTheCutsForEditingApps() {
        // Old speed 2 is 0.5x: twice as long in the film, original length for editing apps.
        val f = film(piece("p1", end = 4_000).copy(speed = 2), piece("p2"))
        val infos = mapOf("content://media/p1" to landscape, "content://media/p2" to landscape)
        val filmPlan = ExportPlan.of(f, cuts = false, infos, listOf(f))
        assertEquals(listOf(8_000L, 10_000L), filmPlan.pieces.map { it.lengthMs })
        assertEquals(listOf(0.5, 1.0), filmPlan.pieces.map { it.rate })
        assertEquals(f.totalDurationMs, filmPlan.totalMs)
        val cutsPlan = ExportPlan.of(f, cuts = true, infos, listOf(f))
        assertEquals(listOf(4_000L, 10_000L), cutsPlan.pieces.map { it.lengthMs })
        assertEquals(listOf(1.0, 1.0), cutsPlan.pieces.map { it.rate })
    }

    @Test fun fractionalAndFastRatesCountTheFilmLengthWithTheSameRoundingAsTheEditor() {
        val p1 = piece("p1", dur = 10_000)
        val f = listOf(0.75, 2.0, 20.0).fold(film(p1)) { acc, rate -> FilmchenEdit.setRate(acc, "p1", rate) }
        val infos = mapOf("content://media/p1" to landscape)
        val plan = ExportPlan.of(f, cuts = false, infos, listOf(f))
        assertEquals(500L, plan.totalMs) // 10 s at 20x
        assertEquals(20.0, plan.pieces.single().rate, 0.0)
        val slower = FilmchenEdit.setRate(film(p1), "p1", 0.75)
        assertEquals(13_333L, ExportPlan.of(slower, false, infos, listOf(slower)).totalMs)
        assertEquals(13_333L, slower.totalDurationMs)
        assertEquals(10_000L, ExportPlan.of(slower, true, infos, listOf(slower)).totalMs)
        val faster = FilmchenEdit.setRate(film(p1), "p1", 2.0)
        assertEquals(5_000L, ExportPlan.of(faster, false, infos, listOf(faster)).totalMs)
        assertEquals(10_000L, ExportPlan.of(faster, true, infos, listOf(faster)).totalMs)
    }

    @Test fun theFilmFollowsThePiecesAndSkipsMissingClips() {
        val f = film(
            piece("p1", start = 2_000, end = 9_000),
            piece("p2", uri = "content://media/gone"),
            piece("p3").copy(muted = true, fit = true),
        )
        val infos = mapOf("content://media/p1" to landscape, "content://media/gone" to null, "content://media/p3" to portrait)
        val plan = ExportPlan.of(f, cuts = false, infos, listOf(f))
        assertEquals(listOf("content://media/p1", "content://media/p3"), plan.pieces.map { it.uri })
        assertEquals(1, plan.skipped)
        assertEquals(2_000L to 9_000L, plan.pieces[0].startMs to plan.pieces[0].endMs)
        assertNull(plan.pieces[1].endMs)
        assertTrue(plan.pieces[1].muted && plan.pieces[1].fit)
        assertEquals(17_000L, plan.totalMs)
        // Automatic: the first piece that is there decides, here a landscape clip.
        assertEquals(FilmFormat.LANDSCAPE, plan.format)
        assertEquals(1920 to 1080, plan.width to plan.height)
        assertEquals(listOf("Project 2026-12-07.mp4"), plan.names)
        assertNull(plan.subfolder)
        assertEquals(f.exportKey(), plan.content)
    }

    @Test fun formatsIn1080p() {
        fun size(format: FilmFormat?): Pair<Int, Int> {
            val f = film(piece("p1")).copy(format = format?.key)
            return ExportPlan.of(f, false, mapOf("content://media/p1" to landscape), emptyList()).let { it.width to it.height }
        }
        assertEquals(1080 to 1920, size(FilmFormat.PORTRAIT))
        assertEquals(1920 to 1080, size(FilmFormat.LANDSCAPE))
        assertEquals(1080 to 1080, size(FilmFormat.SQUARE))
    }

    @Test fun bestFollowsTheSharpestVideoAndOnlyAbove1080p() {
        val f = film(piece("p1"), piece("p2"), piece("p3", uri = "content://media/gone"))
        val uhd = ClipInfo(10_000, portrait = true, shortSide = 2160)
        val fhd = ClipInfo(10_000, portrait = true, shortSide = 1080)
        // All 1080p (or a missing clip): no choice, 1080p is the best.
        assertNull(ExportPlan.bestShortSide(f, mapOf("content://media/p1" to fhd, "content://media/p2" to fhd, "content://media/gone" to null)))
        val mixed = mapOf("content://media/p1" to uhd, "content://media/p2" to fhd, "content://media/gone" to null)
        val best = ExportPlan.bestShortSide(f, mixed)
        assertEquals(2160, best)
        val plan = ExportPlan.of(f, false, mixed, emptyList(), shortSide = best!!)
        assertEquals(2160 to 3840, plan.width to plan.height)
        // The 1080p piece is upscaled; the missing one does not count.
        assertEquals(1, ExportPlan.softPieces(plan, mixed))
        // The default stays 1080p, a sharper clip than 4K is capped, an odd size stays even.
        assertEquals(1080 to 1920, ExportPlan.of(f, false, mixed, emptyList()).let { it.width to it.height })
        assertEquals(2160, ExportPlan.bestShortSide(f, mapOf("content://media/p1" to uhd.copy(shortSide = 3000))))
        assertEquals(1200 to 2132, ExportPlan.of(f, false, mixed, emptyList(), shortSide = 1200).let { it.width to it.height })
    }

    @Test fun aLengthTheManifestDoesNotKnowYetComesFromTheClip() {
        val f = film(piece("p1", dur = 0))
        val plan = ExportPlan.of(f, false, mapOf("content://media/p1" to ClipInfo(4_000, true)), emptyList())
        assertEquals(4_000L, plan.totalMs)
        // Without any length the piece is skipped, as in the editor.
        assertEquals(1, ExportPlan.of(f, false, mapOf("content://media/p1" to ClipInfo(0, true)), emptyList()).skipped)
    }

    @Test fun pieceNumberFollowsTheProgress() {
        val f = film(piece("p1", end = 2_000), piece("p2", end = 6_000), piece("p3", end = 2_000))
        val plan = ExportPlan.of(f, false, f.clips.associate { it.uri to portrait }, emptyList())
        assertEquals(listOf(1, 1, 2, 2, 3, 3), listOf(0f, 0.19f, 0.2f, 0.79f, 0.8f, 1f).map(plan::pieceAt))
    }

    @Test fun clipsForEditingAppsGetNumbersAndAFolderOfTheirOwn() {
        val f = film(piece("p1"), piece("p2"), name = "Urlaub")
        val other = film(name = "urlaub", folder = "2026-11-02")
        val infos = f.clips.associate { it.uri to portrait }
        val plan = ExportPlan.of(f, cuts = true, infos, listOf(f, other))
        assertEquals(listOf("01.mp4", "02.mp4"), plan.names)
        assertEquals("Schnitt-Apps/Urlaub (2026-12-07)", plan.subfolder)
        assertEquals("Schnitt-Apps/Urlaub", ExportPlan.of(f, true, infos, listOf(f)).subfolder)
        // The film too: two "Urlaub" never replace each other's film.
        assertEquals(listOf("Urlaub (2026-12-07).mp4"), ExportPlan.of(f, false, infos, listOf(f, other)).names)
        assertEquals("100.mp4", ExportPlan.cutFile(99, 100))
        assertEquals("007.mp4", ExportPlan.cutFile(6, 120))
    }

    @Test fun namesAreNeverPathsOrHidden() {
        assertEquals("Project 2026-12-07", ExportPlan.baseName(film(name = "..")))
        assertEquals("Urlaub", ExportPlan.baseName(film(name = ".Urlaub")))
        assertEquals("a_b_c", ExportPlan.baseName(film(name = "a/b:c")))
        assertEquals("Project 2026-12-07", ExportPlan.baseName(film(name = "  ")))
    }

    @Test fun aNewExportReplacesOnlyTheLastOneOfItsKind() {
        val f = film(piece("p1")).copy(
            film = ExportRecord(1, "k", listOf("content://media/film")),
            cuts = ExportRecord(2, "k", listOf("content://media/c1", "content://media/c2")),
        )
        val infos = mapOf("content://media/p1" to portrait)
        assertEquals(listOf("content://media/film"), ExportPlan.of(f, false, infos, emptyList()).replaces)
        assertEquals(listOf("content://media/c1", "content://media/c2"), ExportPlan.of(f, true, infos, emptyList()).replaces)
    }

    @Test fun aPhotoStandsItsHoldTimeAndDoesNotRaiseBest() {
        val photo = FilmchenEdit.setZoom(film(FilmchenEdit.photoPiece("content://media/i1", 1).copy(id = "p2")), "p2", true).clips.single()
        val f = film(piece("p1"), FilmchenEdit.setHold(film(photo), "p2", 2_500).clips.single())
        val infos = mapOf(
            "content://media/p1" to ClipInfo(10_000, portrait = false, shortSide = 1080),
            "content://media/i1" to ClipInfo(0, portrait = true, shortSide = 3072, photo = true),
        )
        val plan = ExportPlan.of(f, cuts = true, infos, listOf(f))
        val still = plan.pieces[1]
        assertTrue(still.photo && still.zoom && still.muted)
        assertEquals(2_500L, still.lengthMs)
        assertEquals(12_500L, plan.totalMs)
        assertEquals(listOf("01.mp4", "02.mp4"), plan.names)
        // A 12 MP photo is no reason for a 4K film.
        assertNull(ExportPlan.bestShortSide(f, infos))
    }

    @Test fun clipEndIgnoresInvalidOrShorterThanStartTrackEnds() {
        assertEquals(9_000L, clipEndMs(startMs = 2_000, pieceEndMs = 9_000, videoTrackEndMs = 10_000))
        assertEquals(8_500L, clipEndMs(startMs = 2_000, pieceEndMs = 9_000, videoTrackEndMs = 8_500))
        // Corrupt/short video track end before startMs must not cause end <= startMs crash.
        assertEquals(9_000L, clipEndMs(startMs = 4_000, pieceEndMs = 9_000, videoTrackEndMs = 3_000))
        assertNull(clipEndMs(startMs = 4_000, pieceEndMs = null, videoTrackEndMs = 4_000))
        assertNull(clipEndMs(startMs = 4_000, pieceEndMs = 3_000, videoTrackEndMs = null))
        assertNull(clipEndMs(startMs = 0, pieceEndMs = null, videoTrackEndMs = null))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun stereoDownmixCoversMonoThrough7Point1WithoutClipping() {
        for (channels in 1..8) {
            val m = stereoDownmixMatrix(channels)
            assertEquals("inChannels=$channels", channels, m.inputChannelCount)
            assertEquals("outChannels=$channels", 2, m.outputChannelCount)
            var sumL = 0f
            var sumR = 0f
            for (c in 0 until channels) {
                val l = m.getMixingCoefficient(c, 0)
                val r = m.getMixingCoefficient(c, 1)
                assertTrue("non-negative L for $channels ch[$c]", l >= 0f)
                assertTrue("non-negative R for $channels ch[$c]", r >= 0f)
                sumL += l
                sumR += r
            }
            assertTrue("no clipping L for $channels ch ($sumL)", sumL <= 1.001f)
            assertTrue("no clipping R for $channels ch ($sumR)", sumR <= 1.001f)
            assertTrue("audible L for $channels ch", sumL > 0.5f)
            assertTrue("audible R for $channels ch", sumR > 0.5f)
            if (channels >= 2) {
                assertTrue("L->L > 0 for $channels", m.getMixingCoefficient(0, 0) > 0f)
                assertEquals("L->R == 0 for $channels", 0f, m.getMixingCoefficient(0, 1), 1e-6f)
                assertEquals("R->L == 0 for $channels", 0f, m.getMixingCoefficient(1, 0), 1e-6f)
                assertTrue("R->R > 0 for $channels", m.getMixingCoefficient(1, 1) > 0f)
            }
            if (channels == 6 || channels == 8) {
                // Center feeds both L and R equally; LFE is silent in stereo downmix.
                assertEquals(m.getMixingCoefficient(2, 0), m.getMixingCoefficient(2, 1), 1e-6f)
                assertTrue(m.getMixingCoefficient(2, 0) > 0f)
                assertEquals(0f, m.getMixingCoefficient(3, 0), 1e-6f)
                assertEquals(0f, m.getMixingCoefficient(3, 1), 1e-6f)
            }
        }
    }

    // One gallery video (#389).

    private val source = VideoSource("content://media/external/video/media/7", "FK_VID_20261228_101500.mp4", takenMs = 1_000)

    private fun video(width: Int, height: Int) =
        mapOf<String, ClipInfo?>(source.uri to ClipInfo(10_000, portrait = height > width, shortSide = minOf(width, height), width = width, height = height))

    private fun saved(
        width: Int = 1080,
        height: Int = 1920,
        supports: (Int, Int) -> Boolean = { _, _ -> true },
        change: (Filmchen) -> Filmchen = { it },
    ) = checkNotNull(ExportPlan.ofVideo(change(VideoDraft.of(source, 10_000).original), video(width, height), source, false, supports))

    private fun size(plan: ExportPlan) = plan.width to plan.height

    @Test fun aVideoOnlyCutOrMutedIsWrittenWithoutReEncoding() {
        assertTrue(saved().direct)
        assertTrue(saved { FilmchenEdit.setMuted(FilmchenEdit.trim(it, "p1", 1_000, 5_000), "p1", true) }.direct)
        assertFalse(saved { FilmchenEdit.setRate(it, "p1", 2.0) }.direct)
        assertFalse(saved { FilmchenEdit.setStabilize(it, "p1", true) }.direct)
        assertFalse(saved { FilmchenEdit.setFormat(it, FilmFormat.PORTRAIT) }.direct)
        assertFalse(saved { checkNotNull(FilmchenEdit.split(it, "p1", 5_000)) }.direct)
        // A project's film never takes that way.
        val f = film(piece("p1"))
        assertFalse(ExportPlan.of(f, false, mapOf("content://media/p1" to portrait), listOf(f)).direct)
    }

    @Test fun onlyAnUnchangedSpeedKeepsTheCaptureRate() {
        assertTrue(saved().asRecorded)
        assertTrue(saved { FilmchenEdit.setStabilize(it, "p1", true) }.asRecorded)
        assertFalse(saved { FilmchenEdit.setRate(checkNotNull(FilmchenEdit.split(it, "p1", 5_000)), "p1", 2.0) }.asRecorded)
        val f = film(piece("p1"))
        val infos = mapOf<String, ClipInfo?>("content://media/p1" to portrait)
        assertFalse(ExportPlan.of(f, false, infos, listOf(f)).asRecorded)
        assertTrue(ExportPlan.of(f, true, infos, listOf(f)).asRecorded)
    }

    @Test fun aSpeedRangeIsWrittenAsTheEditorPlaysIt() {
        val range = SpeedRange(2_000, 6_000, 4.0)
        fun ranged(f: Filmchen) = FilmchenEdit.setSpeedRange(f, "p1", range.startMs, range.endMs, range.realTimeRate)
        val plan = saved(change = ::ranged)
        assertFalse(plan.direct)
        assertFalse(plan.asRecorded)
        assertEquals(5_500L, plan.totalMs)
        val f = ranged(film(piece("p1")))
        val infos = mapOf<String, ClipInfo?>("content://media/p1" to portrait)
        assertEquals(f.totalDurationMs, ExportPlan.of(f, false, infos, listOf(f)).totalMs)
        assertEquals("editing apps get the clip itself", null, ExportPlan.of(f, true, infos, listOf(f)).pieces.single().speedRange)
    }

    @Test fun theExporterChangesTheTempoAtTheEndsOfTheRange() {
        val piece = ExportPiece("u", 1_000, 9_000, 5_000, false, false, rate = 1.0, sourceLengthMs = 8_000, speedRange = SpeedRange(3_000, 7_000, 4.0))
        val provider = PieceSpeedProvider(piece.speeds)
        // Counted from where the piece begins, not the clip.
        assertEquals(listOf(4f, 1f, 1f, 4f), listOf(0L, 2_000_000L, 5_999_999L, 6_000_000L).map(provider::getSpeed))
        assertEquals(listOf(2_000_000L, 6_000_000L, C.TIME_UNSET), listOf(0L, 2_000_000L, 6_000_000L).map(provider::getNextSpeedChangeTimeUs))
        // And back, for the stabilizing correction of a frame.
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L, 4_000_000L, 6_000_000L, 8_000_000L), listOf(0L, 250_000L, 500_000L, 2_500_000L, 4_500_000L, 5_000_000L).map(piece::sourceUs))
        val fast = ExportPiece("u", 1_000, 9_000, 4_000, false, false, rate = 2.0, sourceLengthMs = 8_000)
        assertEquals(80_000L, fast.sourceUs(40_000))
    }

    @Test fun onlyAFinishedSlowMotionGetsItsNoiseSmoothed() {
        val slow = video(1080, 1920).mapValues { it.value?.copy(realTimeRate = 4.0) }
        fun grainy(own: Boolean = true, change: (Filmchen) -> Filmchen) =
            ExportPlan.ofVideo(change(VideoDraft.of(source, 10_000).original), slow, source.copy(slowMotion = own), false) { _, _ -> true }?.video?.grainy
        assertEquals(true, grainy { FilmchenEdit.setRate(it, "p1", 0.5, 4.0) })
        // The gallery still smooths it while playing.
        assertEquals(false, grainy { FilmchenEdit.setMuted(it, "p1", true) })
        assertEquals(false, grainy(own = false) { FilmchenEdit.setRate(it, "p1", 0.5, 4.0) })
    }

    @Test fun theSavedVideoKeepsItsShapeAndIsNeverScaledUp() {
        assertEquals(720 to 1280, size(saved(720, 1280)))
        assertEquals(1080 to 1080, size(saved(1080, 1080)))
        assertEquals(1440 to 1080, size(saved(1440, 1080)))
        assertEquals(2160 to 3840, size(saved(2160, 3840)))
        assertEquals(2160 to 3840, size(saved(4320, 7680)))
        assertEquals(1080 to 1920, size(saved(2160, 3840) { FilmchenEdit.setStabilize(it, "p1", true) }))
        // Another format crops: the frame is what is left of the picture.
        assertEquals(1080 to 1080, size(saved(1080, 1920) { FilmchenEdit.setFormat(it, FilmFormat.SQUARE) }))
        assertEquals(1080 to 608, size(saved(1080, 1920) { FilmchenEdit.setFormat(it, FilmFormat.LANDSCAPE) }))
        // "Show whole" shrinks the picture into a frame of its short side.
        assertEquals(1920 to 1080, size(saved(1080, 1920) { FilmchenEdit.setFit(FilmchenEdit.setFormat(it, FilmFormat.LANDSCAPE), "p1", true) }))
    }

    @Test fun aSizeTheEncoderCannotDoFallsBackTo1080p() {
        assertEquals(1080 to 1920, size(saved(2160, 3840, supports = { _, h -> h <= 1920 })))
        assertEquals(720 to 1280, size(saved(720, 1280, supports = { _, _ -> false })))
    }

    @Test fun theCopyIsNamedAfterTheOriginalAndEditsDoNotStack() {
        assertEquals(listOf("FK_VID_20261228_101500_edit.mp4"), saved().names)
        assertEquals("a_edit.mp4", ExportPlan.copyName("a_edit.mp4"))
        assertEquals("a_edit.mp4", ExportPlan.copyName("a_edit (1).mp4"))
        assertEquals("a (1)_edit.mp4", ExportPlan.copyName("a (1).mov"))
        assertEquals("FK_VID_20261228_101500.mp4", saved().video?.originalName)
        assertTrue(saved().replaces.isEmpty())
    }

    @Test fun anUnreadableVideoHasNoPlan() {
        assertNull(ExportPlan.ofVideo(VideoDraft.of(source, 10_000).original, mapOf(source.uri to null), source, false) { _, _ -> true })
    }
}
