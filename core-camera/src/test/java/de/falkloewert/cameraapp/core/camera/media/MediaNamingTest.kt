package de.falkloewert.cameraapp.core.camera.media

import de.falkloewert.cameraapp.core.camera.CaptureMode
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaNamingTest {

    private val at = Instant.parse("2026-11-23T10:15:00Z")
    private val config = MediaConfig("Falks Kamera", "FK")

    @Test
    fun fileNamePerMode() {
        assertEquals("FK_IMG_20261123_101500.jpg", MediaNaming.fileName(config, CaptureMode.PHOTO, at, ZoneOffset.UTC))
        assertEquals("FK_VID_20261123_101500.mp4", MediaNaming.fileName(config, CaptureMode.VIDEO, at, ZoneOffset.UTC))
        assertEquals("FK_SLO_20261123_101500.mp4", MediaNaming.fileName(config, CaptureMode.SLOW_MOTION, at, ZoneOffset.UTC))
        assertEquals("FK_TLP_20261123_101500.mp4", MediaNaming.fileName(config, CaptureMode.TIME_LAPSE, at, ZoneOffset.UTC))
    }

    @Test
    fun fileNameWithoutPrefixHasNoLeadingUnderscore() {
        val name = MediaNaming.fileName(MediaConfig("Album"), CaptureMode.PHOTO, at, ZoneOffset.UTC)
        assertEquals("IMG_20261123_101500.jpg", name)
    }

    @Test
    fun fileNameUsesGivenZone() {
        val name = MediaNaming.fileName(config, CaptureMode.PHOTO, at, ZoneOffset.ofHours(1))
        assertEquals("FK_IMG_20261123_111500.jpg", name)
    }

    @Test
    fun forbiddenCharactersAreReplaced() {
        assertEquals("a_b_c", MediaNaming.sanitize(" a/b:c "))
        assertEquals("Pictures/Foo_Bar", MediaNaming.relativePath("Pictures", MediaConfig("Foo/Bar")))
    }

    @Test
    fun relativePathPerRoot() {
        assertEquals("Pictures/Falks Kamera", MediaNaming.relativePath("Pictures", config))
        assertEquals("Movies/Falks Kamera", MediaNaming.relativePath("Movies", config))
    }

    @Test
    fun mimeTypes() {
        assertEquals("image/jpeg", MediaNaming.mimeType(CaptureMode.PHOTO))
        assertEquals("video/mp4", MediaNaming.mimeType(CaptureMode.SLOW_MOTION))
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankAlbumIsRejected() {
        MediaConfig("  ")
    }

    @Test
    fun relativePathWithSubfolderSanitizesEachPart() {
        assertEquals("Movies/Falks Kamera/Filmchen/2026-12-07 (2)", MediaNaming.relativePath("Movies", config, "Filmchen/2026-12-07 (2)"))
        assertEquals("Movies/Falks Kamera/Filmchen/a_b", MediaNaming.relativePath("Movies", config, "/Filmchen//a:b/"))
        assertEquals("Movies/Falks Kamera", MediaNaming.relativePath("Movies", config, null))
    }
}
