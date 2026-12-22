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
        RotatingLogFile(dir, maxBytes = 1000).apply {
            append("before restart")
            flush()
        }
        RotatingLogFile(dir, maxBytes = 1000).apply {
            append("after restart")
            flush()
        }
        assertEquals("before restart\nafter restart\n", File(dir, "app.log").readText())
        assertFalse(File(dir, "app.log.1").exists())
    }

    @Test
    fun keepsTwoPartsWhenFull() {
        val log = RotatingLogFile(tmp.root, maxBytes = 10)
        log.append("aaaaaaaaaa") // 11 bytes: full
        log.append("bbbbbbbbbb") // rotates, a -> .1
        log.append("cccccccccc") // rotates, b -> .1, a dropped
        log.flush()
        assertEquals("cccccccccc\n", File(tmp.root, "app.log").readText())
        assertEquals("bbbbbbbbbb\n", File(tmp.root, "app.log.1").readText())
        assertTrue(tmp.root.list()!!.size == 2)
    }

    @Test
    fun buffersUntilThresholdIntervalOrExplicitFlush() {
        var nowMs = 1_000L
        val log = RotatingLogFile(
            dir = tmp.root,
            maxBytes = 10_000,
            flushBytes = 64,
            flushIntervalMs = 500,
            clockMs = { nowMs },
        )

        // Small line stays buffered.
        log.append("hello")
        assertEquals("", log.file.readText())

        // Explicit flush persists immediately (e.g. crash handler).
        log.flush()
        assertEquals("hello\n", log.file.readText())

        // Buffered until 500 ms elapse.
        nowMs += 200L
        log.append("within interval")
        assertEquals("hello\n", log.file.readText())

        nowMs += 300L
        log.append("after interval")
        assertEquals("hello\nwithin interval\nafter interval\n", log.file.readText())

        // Buffered until >= 64 bytes accumulate without time advancing.
        log.append("a".repeat(30))
        assertEquals("hello\nwithin interval\nafter interval\n", log.file.readText())
        log.append("b".repeat(40))
        assertEquals(
            "hello\nwithin interval\nafter interval\n${"a".repeat(30)}\n${"b".repeat(40)}\n",
            log.file.readText(),
        )
    }

    @Test
    fun aSingleLineFlushesEvenWhenLogcatFallsSilent() {
        val log = RotatingLogFile(tmp.root, maxBytes = 1000, flushIntervalMs = 50, clockMs = { 0L })
        log.append("quiet")
        val deadline = System.nanoTime() + 2_000_000_000L
        while (log.file.length() == 0L && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("quiet\n", log.file.readText())
    }

    @Test
    fun failedRotationPreservesTheFullFileAndRetriesOnTheNextLine() {
        val log = RotatingLogFile(tmp.root, maxBytes = 5)
        val blocked = File(tmp.root, "app.log.1").apply { mkdir() }
        File(blocked, "child").writeText("occupied")
        log.append("full")
        log.append("blocked")
        assertEquals("full\n", log.file.readText())
        blocked.deleteRecursively()
        log.append("back")
        log.flush()
        assertEquals("full\n", blocked.readText())
        assertEquals("back\n", log.file.readText())
    }

    @Test
    fun utf8LengthMatchesEncodedByteCount() {
        for (sample in listOf("", "ascii 123", "äöüß", "€✓→", "📷🌟", "mix ä € 📷", "\uD800", "\uDC00", "x\uD800y\uDFFF")) {
            assertEquals(sample, sample.toByteArray(Charsets.UTF_8).size.toLong(), RotatingLogFile.utf8Length(sample))
        }
    }
}
