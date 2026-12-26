package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId

class BugReportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val berlin = ZoneId.of("Europe/Berlin")
    private val report = BugReport(
        at = Instant.parse("2026-12-15T09:30:00Z"),
        text = "Nachtfoto hängt\n\nzweite Zeile",
        version = "0.2.0 (200)",
        device = "Google Pixel 9 Pro, Android 16",
        mode = "NIGHT",
    )

    @Test
    fun theTextSaysWhatWhenAndOnWhat() {
        assertEquals(
            "Problem: Nachtfoto hängt\n\nzweite Zeile\nTime: 2026-12-15 10:30:00\nVersion: 0.2.0 (200)\n" +
                "Device: Google Pixel 9 Pro, Android 16\nMode: NIGHT\n",
            report.toText(berlin),
        )
    }

    @Test
    fun savedReportsComeBackNewestFirstAndCanBeDeleted() {
        val store = BugReportStore(tmp.root)
        val older = report.copy(at = report.at.minusSeconds(3600), text = "älter")
        store.save(older)
        store.save(report)

        assertEquals(listOf(report, older), store.list())

        store.delete(report)
        assertEquals(listOf(older), store.list())
    }

    @Test
    fun theExcerptRunsFromTenMinutesBeforeToOneAfter() {
        val dir = tmp.newFolder("protokoll")
        File(dir, "2026-12-15.log").writeText(
            listOf(
                "2026-12-15 10:19:59.999  1  2 I A: zu früh",
                "2026-12-15 10:20:00.000  1  2 I A: drin",
                "2026-12-15 10:30:00.000  1  2 I Fehlermeldung: Nachtfoto hängt",
                "2026-12-15 10:31:00.000  1  2 I A: gerade noch",
                "2026-12-15 10:31:00.001  1  2 I A: zu spät",
            ).joinToString("\n", postfix = "\n"),
        )

        assertEquals(
            "2026-12-15 10:20:00.000  1  2 I A: drin\n" +
                "2026-12-15 10:30:00.000  1  2 I Fehlermeldung: Nachtfoto hängt\n" +
                "2026-12-15 10:31:00.000  1  2 I A: gerade noch\n",
            report.excerptFrom(AppLog(dir), berlin),
        )
    }
}
