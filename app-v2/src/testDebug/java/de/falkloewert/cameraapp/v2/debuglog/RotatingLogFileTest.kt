package de.falkloewert.cameraapp.v2.debuglog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RotatingLogFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun appendsAcrossInstances() {
        val dir = File(tmp.root, "logs")
        RotatingLogFile(dir, maxBytes = 1000).append("before restart")
        RotatingLogFile(dir, maxBytes = 1000).append("after restart")
        assertEquals("before restart\nafter restart\n", File(dir, "app.log").readText())
        assertFalse(File(dir, "app.log.1").exists())
    }

    @Test
    fun keepsTwoPartsWhenFull() {
        val log = RotatingLogFile(tmp.root, maxBytes = 10)
        log.append("aaaaaaaaaa") // 11 bytes: full
        log.append("bbbbbbbbbb") // rotates, a -> .1
        log.append("cccccccccc") // rotates, b -> .1, a dropped
        assertEquals("cccccccccc\n", File(tmp.root, "app.log").readText())
        assertEquals("bbbbbbbbbb\n", File(tmp.root, "app.log.1").readText())
        assertTrue(tmp.root.list()!!.size == 2)
    }
}
