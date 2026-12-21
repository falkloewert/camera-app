package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.io.StringWriter
import java.time.LocalDate
import java.time.LocalDateTime

class AppLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun aLogcatLineCarriesItsTime() {
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 10, 30, 0, 123_000_000),
            AppLog.timeOf("2026-12-15 10:30:00.123  4711  4712 I CameraXEngine: bound"),
        )
        assertNull(AppLog.timeOf("--------- beginning of main"))
        assertNull(AppLog.timeOf("\tat de.falkloewert.Foo.bar(Foo.kt:1)"))
    }

    @Test
    fun sevenDaysStayOlderDaysAndStrangeFilesGo() {
        listOf("2026-12-08.log", "2026-12-09.log", "2026-12-15.log", "kaputt.log", "notiz.txt").forEach { File(tmp.root, it).writeText("x") }

        AppLog.prune(tmp.root, LocalDate.of(2026, 12, 15))

        assertEquals(listOf("2026-12-09.log", "2026-12-15.log", "notiz.txt"), tmp.root.list()!!.sorted())
    }

    @Test
    fun stackTraceLinesStayWithTheirLineInAnExcerptAcrossDays() {
        File(tmp.root, "2026-12-14.log").writeText("2026-12-14 23:59:59.000  1 2 E A: Absturz\n\tat Foo.bar(Foo.kt:1)\n")
        File(tmp.root, "2026-12-15.log").writeText("2026-12-15 00:00:01.000  1 2 I A: weiter\n2026-12-15 08:00:00.000  1 2 I A: später\n")

        assertEquals(
            "2026-12-14 23:59:59.000  1 2 E A: Absturz\n\tat Foo.bar(Foo.kt:1)\n2026-12-15 00:00:01.000  1 2 I A: weiter\n",
            AppLog(tmp.root).excerpt(LocalDateTime.of(2026, 12, 14, 23, 50), LocalDateTime.of(2026, 12, 15, 0, 10)),
        )
    }

    @Test
    fun theTailReachesBackIntoTheDayBefore() {
        File(tmp.root, "2026-12-14.log").writeText("a\nb\nc\n")
        File(tmp.root, "2026-12-15.log").writeText("d\ne\n")

        assertEquals(listOf("b", "c", "d", "e"), AppLog(tmp.root).tail(4))
        assertEquals(listOf("e"), AppLog(tmp.root).tail(1))
    }

    @Test
    fun onThePhoneALineShowsTimeLevelAndMessage() {
        assertEquals(
            "10:30:00.123 I CameraXEngine: bound: back",
            AppLog.short("2026-12-15 10:30:00.123  4711  4712 I CameraXEngine: bound: back"),
        )
        assertEquals("\tat Foo.bar(Foo.kt:1)", AppLog.short("\tat Foo.bar(Foo.kt:1)"))
    }

    @Test
    fun bufferedLinesFlushOnThresholdIntervalExplicitFlushAndReads() {
        var nowMs = 1_000L
        val log = AppLog(
            dir = tmp.root,
            clockMs = { nowMs },
            flushBytes = 128L,
            flushIntervalMs = 500L,
        )
        val day = LocalDate.of(2026, 12, 15)
        val file = File(tmp.root, "2026-12-15.log")

        // Below both 128 bytes and 500 ms: stays buffered in memory.
        log.appendLine("2026-12-15 10:00:00.001  1 2 I A: first", today = { day })
        assertEquals("", file.readText())

        // Explicit flush persists immediately.
        log.flush()
        assertEquals("2026-12-15 10:00:00.001  1 2 I A: first\n", file.readText())

        // Another small line stays buffered until tail() flushes before reading.
        nowMs += 100L
        log.appendLine("2026-12-15 10:00:00.100  1 2 I A: second", today = { day })
        assertEquals("2026-12-15 10:00:00.001  1 2 I A: first\n", file.readText())
        assertEquals(
            listOf(
                "2026-12-15 10:00:00.001  1 2 I A: first",
                "2026-12-15 10:00:00.100  1 2 I A: second",
            ),
            log.tail(2),
        )

        // Interval flush after >= 500 ms.
        nowMs += 500L
        log.appendLine("2026-12-15 10:00:00.600  1 2 I A: third", today = { day })
        assertEquals(3, file.readLines().size)

        // Size threshold flush after >= 128 bytes without time advancing.
        log.appendLine("2026-12-15 10:00:00.601  1 2 I A: " + "x".repeat(120), today = { day })
        assertEquals(4, file.readLines().size)

        // excerpt() flushes buffered lines before reading.
        log.appendLine("2026-12-15 10:00:00.700  1 2 I A: fourth", today = { day })
        assertEquals(4, file.readLines().size)
        val excerpt = log.excerpt(
            LocalDateTime.of(2026, 12, 15, 10, 0, 0, 650_000_000),
            LocalDateTime.of(2026, 12, 15, 10, 0, 1),
        )
        assertEquals("2026-12-15 10:00:00.700  1 2 I A: fourth\n", excerpt)
    }

    @Test
    fun aSingleLineFlushesWithoutAnotherAppendOrReader() {
        val log = AppLog(tmp.root, clockMs = { 0L }, flushBytes = 1024, flushIntervalMs = 50)
        val file = File(tmp.root, "2026-12-15.log")
        log.appendLine("2026-12-15 10:00:00.001 quiet")
        val deadline = System.nanoTime() + 2_000_000_000L
        while (file.length() == 0L && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("2026-12-15 10:00:00.001 quiet\n", file.readText())
    }

    @Test
    fun failedFlushKeepsTheBufferDirtyForRetry() {
        var attempts = 0
        val out = object : StringWriter() {
            override fun flush() {
                if (++attempts == 1) throw IOException("temporary failure")
            }
        }
        val writer = BufferedLogWriter(out, 1024, 60_000) { 0L }
        writer.append("test", 5)
        writer.flush()
        writer.flush()
        writer.flush()
        assertEquals(2, attempts)
    }

    @Test
    fun invalidTimesCannotAdvanceTheReconnectCursor() {
        val log = AppLog(tmp.root)
        val stamp = "2026-12-15 10:00:00.000"
        log.appendLine("$stamp valid")
        for (invalid in listOf("99:99:99.999", "24:00:00.000", "10:60:00.000", "10:00:60.000")) {
            val line = "2026-12-15 $invalid invalid"
            log.appendLine(line)
            assertNull(AppLog.timeOf(line))
            assertEquals(stamp, log.replay()?.since)
        }
        log.flush()
    }

    @Test
    fun dayBudgetCountsUtf8AndTheNewlineWithoutSplittingLines() {
        val file = File(tmp.root, "2026-12-15.log")
        RandomAccessFile(file, "rw").use { it.setLength(AppLog.MAX_DAY_BYTES - 5) }
        val log = AppLog(tmp.root)
        val day = LocalDate.of(2026, 12, 15)
        log.appendLine("📷x") { day }
        log.flush()
        assertEquals(AppLog.MAX_DAY_BYTES - 5, file.length())
        log.appendLine("📷") { day }
        log.flush()
        assertEquals(AppLog.MAX_DAY_BYTES, file.length())
    }

    @Test
    fun fastDateCheckHandlesSameDayDedupContinuationsAndDayRollover() {
        val log = AppLog(
            dir = tmp.root,
            clockMs = { 0L },
            flushBytes = 16L * 1024,
            flushIntervalMs = 500L,
        )
        val day = LocalDate.of(2026, 12, 14)

        log.appendLine("2026-12-14 23:59:59.000  1 2 I A: one", today = { day })
        log.appendLine("2026-12-14 23:59:59.000  1 2 I A: same ms")
        // Only the previously seen lines in the inclusive -T replay are skipped.
        val replay = log.replay()
        log.appendLine("2026-12-14 23:59:58.999  1 2 I A: older", replay)
        log.appendLine("2026-12-14 23:59:59.000  1 2 I A: one", replay)
        log.appendLine("2026-12-14 23:59:59.000  1 2 I A: same ms", replay)
        log.appendLine("2026-12-14 23:59:59.000  1 2 I A: new", replay)
        // Continuation line without timestamp stays on current day.
        log.appendLine("\tat Foo.bar(Foo.kt:1)", today = { day })
        // Same day fast path.
        log.appendLine("2026-12-14 23:59:59.500  1 2 I A: two", today = { day })
        // Day rollover flushes and closes the previous day's file automatically.
        log.appendLine("2026-12-15 00:00:00.001  1 2 I A: next day", today = { day })

        assertEquals(
            listOf(
                "2026-12-14 23:59:59.000  1 2 I A: one",
                "2026-12-14 23:59:59.000  1 2 I A: same ms",
                "2026-12-14 23:59:59.000  1 2 I A: new",
                "\tat Foo.bar(Foo.kt:1)",
                "2026-12-14 23:59:59.500  1 2 I A: two",
            ),
            File(tmp.root, "2026-12-14.log").readLines(),
        )
        assertEquals(
            listOf("2026-12-15 00:00:00.001  1 2 I A: next day"),
            log.tail(1),
        )
    }
}
