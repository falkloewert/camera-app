package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.editor.ClipInfo
import org.junit.Assert.assertEquals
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

    @Test fun tempoLengthensTheFilmPieceButNotTheCutsForEditingApps() {
        val f = film(piece("p1", end = 4_000).copy(speed = 2), piece("p2"))
        val infos = mapOf("content://media/p1" to landscape, "content://media/p2" to landscape)
        val filmPlan = ExportPlan.of(f, cuts = false, infos, listOf(f))
        assertEquals(listOf(8_000L, 10_000L), filmPlan.pieces.map { it.lengthMs })
        assertEquals(listOf(2, 1), filmPlan.pieces.map { it.speed })
        assertEquals(f.totalDurationMs, filmPlan.totalMs)
        val cutsPlan = ExportPlan.of(f, cuts = true, infos, listOf(f))
        assertEquals(listOf(4_000L, 10_000L), cutsPlan.pieces.map { it.lengthMs })
        assertEquals(listOf(1, 1), cutsPlan.pieces.map { it.speed })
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
        assertEquals(listOf("Filmchen 2026-12-07.mp4"), plan.names)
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
        assertEquals("Filmchen 2026-12-07", ExportPlan.baseName(film(name = "..")))
        assertEquals("Urlaub", ExportPlan.baseName(film(name = ".Urlaub")))
        assertEquals("a_b_c", ExportPlan.baseName(film(name = "a/b:c")))
        assertEquals("Filmchen 2026-12-07", ExportPlan.baseName(film(name = "  ")))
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
}
