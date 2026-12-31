package de.falkloewert.cameraapp.core.media.gallery

import de.falkloewert.cameraapp.core.media.filmchen.takenMsOfName
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturesTest {
    private val album = "Movies/Falks Kamera/"

    private fun row(path: String?, name: String = "FK_VID_20261224_101500.mp4", taken: Long? = 5_000, added: Long = 9, id: Int = 1) =
        captureOfRow(album, path, "content://media/external/video/media/$id", name, taken, added, 1_000, photo = false)

    @Test
    fun theAlbumAndFilmchenFoldersCount() {
        assertNull(row(album)!!.filmchen)
        assertEquals("2026-12-24", row("${album}Filmchen/2026-12-24/")!!.filmchen)
    }

    @Test
    fun clipsForEditingAppsAndOtherFoldersDoNot() {
        assertNull(row("${album}Schnitt-Apps/Urlaub/"))
        assertNull(row("${album}Schnitt-Apps/"))
        assertNull(row("${album}Filmchen/"))
        assertNull(row("${album}Filmchen/2026-12-24/mehr/"))
        assertNull(row("${album}Eigenes/"))
        // The debug build's album next to the release app's.
        assertNull(row("Movies/Falks Kamera Dev/"))
        assertNull(row("Movies/Falks Kamera Dev/Filmchen/2026-12-24/"))
        // "_" in an album name is a wildcard for LIKE, the row of another album must still not slip in.
        assertNull(row("Movies/FalksXKamera/"))
        assertNull(row(null))
    }

    @Test
    fun theNameSaysWhenItWasTaken() {
        assertEquals(takenMsOfName("FK_VID_20261224_101500.mp4"), row(album)!!.takenMs)
        assertEquals(takenMsOfName("FK_IMG_20261224_101500.jpg"), row(album, name = "FK_SPHERE_20261224_101500.jpg")!!.takenMs)
        assertEquals(takenMsOfName("FK_IMG_20261224_101500.jpg"), row(album, name = "FK_PANO_20261224_101500.jpg")!!.takenMs)
        assertEquals(5_000, row(album, name = "Winterurlaub.mp4")!!.takenMs)
        assertEquals(9_000, row(album, name = "Winterurlaub.mp4", taken = null)!!.takenMs)
        assertEquals(9_000, row(album, name = "Winterurlaub.mp4", taken = 0)!!.takenMs)
    }

    @Test
    fun anExportedFilmIsNotFromTheCamera() {
        assertTrue(row(album)!!.fromCamera)
        assertFalse(row(album, name = "Winterurlaub.mp4")!!.fromCamera)
    }

    @Test
    fun newestFirstAndTheLaterRowWithinOneSecond() {
        val older = row(album, name = "FK_VID_20261224_101500.mp4", id = 9)!!
        val first = row(album, name = "FK_VID_20261224_101501.mp4", id = 10)!!
        val second = row(album, name = "FK_VID_20261224_101501 (1).mp4", id = 11)!!
        assertEquals(listOf(second, first, older), listOf(first, older, second).newestFirst())
    }

    @Test
    fun spheresAndPanoramasByTheirName() {
        fun photo(name: String) = Capture("u", photo = true, takenMs = 0, durationMs = 0, name = name)
        assertTrue(photo("FK_SPHERE_20261224_101500.jpg").sphere)
        assertTrue(photo("FK_PANO_20261224_101500.jpg").panorama)
        assertTrue(photo("FK_SWEEP_20261224_101500.jpg").fromCamera)
        assertFalse(photo("FK_SWEEP_20261224_101500.jpg").run { sphere || panorama })
        assertTrue(photo("FK_PANO_20261224_101500.jpg").fromCamera)
        assertFalse(photo("FK_IMG_20261224_101500.jpg").run { sphere || panorama })
    }

    @Test
    fun slowMotionsAndTimeLapsesByTheirNameAlsoOnceEdited() {
        fun video(name: String) = Capture("u", photo = false, takenMs = 0, durationMs = 0, name = name)
        for (name in listOf("FK_SLO_20261224_101500.mp4", "SLO_20261224_101500.mp4", "FK_SLO_20261224_101500_edit.mp4")) {
            assertTrue(name, video(name).run { slowMotion && !timeLapse })
        }
        assertTrue(video("FK_TLP_20261224_101500.mp4").run { timeLapse && !slowMotion })
        for (name in listOf("FK_VID_20261224_101500.mp4", "Slo-mo-1798546413878.mp4", "Winterurlaub SLO_.mp4")) {
            assertFalse(name, video(name).run { slowMotion || timeLapse })
        }
    }

    @Test
    fun theTrashGoesByTheDayItIsEmptied() {
        val berlin = ZoneId.of("Europe/Berlin")
        fun deleted(id: Int, until: String) = row(album, id = id, name = "$id.mp4", taken = id * 1000L)!!
            .copy(expiresMs = LocalDateTime.parse(until).atZone(berlin).toInstant().toEpochMilli())
        val old = deleted(9, "2027-01-23T23:50")
        // Deleted together, the seconds between them mean nothing.
        val first = deleted(1, "2027-01-24T00:10:01")
        val second = deleted(2, "2027-01-24T00:10:00")

        assertEquals(listOf(second, first, old), listOf(old, first, second).lastDeletedFirst(berlin))
        assertEquals(LocalDate.of(2027, 1, 24), first.lastDay(berlin))
    }
}
