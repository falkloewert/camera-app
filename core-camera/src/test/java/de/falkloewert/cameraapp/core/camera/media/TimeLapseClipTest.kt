package de.falkloewert.cameraapp.core.camera.media

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TimeLapseClipTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aKeptRecordingLeavesTheCacheAndIsFoundAgain() {
        val cache = folder.newFolder("cache")
        val files = folder.newFolder("files")
        val recorded = cache.resolve("time-lapse-1.mp4").apply { writeText("frames") }

        val kept = TimeLapseClip.keep(recorded, files)

        assertEquals(emptyList<String>(), cache.list()!!.toList())
        assertEquals(listOf(kept), TimeLapseClip.unsaved(files))
        assertEquals("frames", kept.readText())
    }
}
