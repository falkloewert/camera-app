package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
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
}
