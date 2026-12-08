package de.falkloewert.cameraapp.feature.filmchen.export

import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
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
}
