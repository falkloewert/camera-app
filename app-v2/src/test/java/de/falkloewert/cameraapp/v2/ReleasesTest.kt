package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {

    @Test
    fun theLatestReleaseIsItsTagWithoutVAndItsApk() {
        val json = """
            {"tag_name": "v0.2.0", "assets": [
              {"name": "notes.txt", "browser_download_url": "https://x/notes.txt"},
              {"name": "FalksKamera-v0.2.0.apk", "browser_download_url": "https://x/FalksKamera-v0.2.0.apk"}
            ]}
        """.trimIndent()

        assertEquals(Release("0.2.0", "https://x/FalksKamera-v0.2.0.apk"), Releases.parse(json))
    }

    @Test
    fun aReleaseWithoutApkOffersNothing() {
        assertNull(Releases.parse("""{"tag_name": "v0.2.0", "assets": []}"""))
    }

    @Test
    fun versionsCompareByNumberNotByText() {
        assertTrue(Releases.isNewer("0.10.0", "0.9.3"))
        assertTrue(Releases.isNewer("1.0", "0.9.9"))
        assertFalse(Releases.isNewer("0.2.0", "0.2.0"))
        assertFalse(Releases.isNewer("0.1.9", "0.2.0"))
        // A debug build's suffix does not count.
        assertFalse(Releases.isNewer("0.2.0", "0.2.0-debug"))
        assertFalse(Releases.isNewer("kaputt", "0.2.0"))
        // Without a version of its own the app offers nothing rather than every release.
        assertFalse(Releases.isNewer("0.2.0", ""))
    }
}
