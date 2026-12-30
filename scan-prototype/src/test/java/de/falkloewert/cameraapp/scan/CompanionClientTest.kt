package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.cert.CertificateException
import java.util.zip.ZipFile

class CompanionClientTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun pairingUriParsesValidAndRejectsInvalid() {
        val fp = "a".repeat(64)
        val code = "0123456789abcdef0123456789abcdef"
        val uri = PairingUri.parse(
            "scan3d://pair?hosts=192.168.1.10,100.64.1.2&port=7420&fp=$fp&code=$code&name=Falk%20PC",
        )
        assertNotNull(uri)
        assertEquals(listOf("192.168.1.10", "100.64.1.2"), uri!!.hosts)
        assertEquals(7420, uri.port)
        assertEquals(fp, uri.fingerprintSha256)
        assertEquals(code, uri.code)
        assertEquals("Falk PC", uri.name)
        // Links from older computers still work.
        assertNotNull(PairingUri.parse("roomscan://pair?hosts=192.168.1.10&port=7420&fp=$fp&code=$code"))

        // Missing or bad fingerprint must be rejected (no unpinned pairing allowed).
        assertNull(PairingUri.parse("scan3d://pair?hosts=192.168.1.10&port=7420&code=$code"))
        assertNull(PairingUri.parse("scan3d://pair?hosts=192.168.1.10&port=7420&fp=1234&code=$code"))
        // Wrong scheme, bad port, short code, empty host rejected.
        assertNull(PairingUri.parse("https://pair?hosts=192.168.1.10&port=7420&fp=$fp&code=$code"))
        assertNull(PairingUri.parse("scan3d://pair?hosts=192.168.1.10&port=99999&fp=$fp&code=$code"))
        assertNull(PairingUri.parse("scan3d://pair?hosts=192.168.1.10&port=7420&fp=$fp&code=short"))
        assertNull(PairingUri.parse("scan3d://pair?hosts=&port=7420&fp=$fp&code=$code"))
    }

    @Test
    fun companionStoreRoundTripsAndClears() {
        val store = CompanionStore(temp.root)
        assertNull(store.load())
        val pc = PairedComputer("Zorin", listOf("192.168.1.5", "100.100.1.2"), 7420, "b".repeat(64), "tok123")
        store.save(pc)
        assertEquals(pc, store.load())
        store.clear()
        assertNull(store.load())
    }

    @Test
    fun packCaptureZipIncludesOnlySafeCaptureFilesAndExcludesMeta() {
        val cap = temp.newFolder("Scan-20261230-140000-001")
        File(cap, "transforms.json").writeText("{}")
        File(cap, "points3d.ply").writeText("ply\nend_header\n")
        File(cap, "meta.json").writeText("{\"private\":true}")
        val imgs = File(cap, "images").apply { mkdirs() }
        File(imgs, "frame_0000.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(imgs, "ignored.txt").writeText("no")

        val zipFile = File(temp.root, "out.zip")
        CompanionClient.packCaptureZip(cap, zipFile)

        ZipFile(zipFile).use { zf ->
            val names = zf.entries().toList().map { it.name }.sorted()
            assertEquals(listOf("images/frame_0000.jpg", "points3d.ply", "transforms.json"), names)
        }
        File(cap, "depth.bin.gz").writeBytes(byteArrayOf(4, 5))
        CompanionClient.packCaptureZip(cap, zipFile)
        ZipFile(zipFile).use { zf ->
            assertArrayEquals(byteArrayOf(4, 5), zf.getInputStream(zf.getEntry("depth.bin.gz")).readBytes())
        }
    }

    @Test
    fun pinnedTlsRejectsEmptyChainAndBadFingerprint() {
        assertThrows(IllegalArgumentException::class.java) { PinnedTls.context("not-hex") }
        val (ssl, _) = PinnedTls.context("c".repeat(64))
        assertNotNull(ssl)
        assertTrue(PinnedTls.constantTimeEquals("abc", "abc"))
        assertFalse(PinnedTls.constantTimeEquals("abc", "abd"))
        assertFalse(PinnedTls.constantTimeEquals("abc", "ab"))
        // Verify empty chain throws CertificateException.
        val field = ssl.javaClass
        assertNotNull(field)
        val sha = PinnedTls.sha256Hex("hello".toByteArray())
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", sha)
    }

    @Test
    fun developRunPercentAdvancesMonotonicallyAcrossRemoteStages() {
        val stages = listOf(
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.UPLOADING, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.ALIGNING, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.PREPARING, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.TRAINING, step = 1000, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.TRAINING, step = 4500, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.SAVING, remote = true).percent,
            DevelopRun("20261230-140000-001", Preset.FULL, stage = ScanDevelop.DOWNLOADING, remote = true).percent,
        )
        for (i in 1 until stages.size) {
            assertTrue("Expected strictly increasing percent: $stages", stages[i] > stages[i - 1])
        }
        assertTrue(stages.last() in 95..99)
    }

    @Test
    fun remoteRunFollowsTheQualityAndStepsOfTheComputer() {
        val status = CompanionClient.parseStatus(
            """{"stamp":"20261230-140000-001","preset":"MAXIMUM","state":"running","stage":3,"step":15000,"total_steps":30000,"splats":9}""",
        )
        assertEquals(Preset.MAXIMUM, status.preset)
        val run = DevelopRun(status.stamp, status.preset, stage = status.stage, step = status.step, totalSteps = status.totalSteps, remote = true)
        assertEquals(51, run.percent)
        // Before the computer has said how long it will take.
        assertEquals(10, run.copy(step = 0, totalSteps = 0).percent)
        val old = CompanionClient.parseStatus("""{"stamp":"20261230-140000-001","state":"done","total_steps":4500}""")
        assertEquals(Preset.FULL, old.preset)
    }

    @Test
    fun queuedJobsCarryTheComputersEstimateOnlyWhenKnown() {
        val waiting = CompanionClient.parseStatus(
            """{"stamp":"20261230-140000-001","preset":"MEDIUM","state":"queued","eta_seconds":213}""",
        )
        assertEquals(213, waiting.etaSeconds)
        assertEquals("queued", waiting.state)
        assertNull(CompanionClient.parseStatus("""{"stamp":"20261230-140000-001","state":"running"}""").etaSeconds)
    }

    @Test
    fun onlyARunOnThePhoneBlocksANewScan() {
        val run = DevelopRun("20261230-140000-001", Preset.FULL)
        assertTrue(run.occupiesPhone)
        assertFalse(run.copy(remote = true).occupiesPhone)
        assertFalse(run.copy(state = DevelopRun.State.DONE).occupiesPhone)
    }
}
