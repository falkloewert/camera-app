package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.model.CameraHardwareInfo
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import de.falkloewert.cameraapp.spike.model.ConcurrentCameraSummary
import de.falkloewert.cameraapp.spike.model.ExtensionSupportRow
import de.falkloewert.cameraapp.spike.model.HardwareCapabilityReport
import de.falkloewert.cameraapp.spike.model.LiveTestResults
import de.falkloewert.cameraapp.spike.model.PhysicalLensInfo
import de.falkloewert.cameraapp.spike.model.ProCapabilitiesSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityModelsTest {

    @Test
    fun classifyLensLabelWorksAcrossDevices() {
        assertEquals("WW", CapabilityFormatters.classifyLensLabel(0.5f))
        assertEquals("NO", CapabilityFormatters.classifyLensLabel(1.0f))
        assertEquals("TE", CapabilityFormatters.classifyLensLabel(5.0f))
        assertEquals("TE", CapabilityFormatters.classifyLensLabel(3.0f))
    }

    @Test
    fun computeRelativeZoomFactorHandlesInvalidValues() {
        assertEquals(0.5f, CapabilityFormatters.computeRelativeZoomFactor(3.4f, 6.8f), 0.01f)
        assertEquals(1.0f, CapabilityFormatters.computeRelativeZoomFactor(0f, 6.8f), 0.001f)
        assertEquals(1.0f, CapabilityFormatters.computeRelativeZoomFactor(6.8f, 0f), 0.001f)
    }

    @Test
    fun filterSupportedZoomStopsAdaptsToDeviceRange() {
        // Pixel-like ultrawide to tele
        val full = CapabilityFormatters.filterSupportedZoomStops(0.5f, 30.0f)
        assertEquals(listOf(0.5f, 1.0f, 2.0f, 5.0f), full)

        // Entry-level device with only 1x..4x
        val modest = CapabilityFormatters.filterSupportedZoomStops(1.0f, 4.0f)
        assertEquals(listOf(1.0f, 2.0f), modest)

        // Selfie camera with 0.7x..1.5x
        val selfie = CapabilityFormatters.filterSupportedZoomStops(0.7f, 1.5f)
        assertEquals(listOf(1.0f), selfie)
    }

    @Test
    fun formatShutterSpeedFormatsFractionsAndSeconds() {
        assertEquals("Auto", CapabilityFormatters.formatShutterSpeed(0L))
        assertEquals("1/1000 s", CapabilityFormatters.formatShutterSpeed(1_000_000L))
        assertEquals("1/60 s", CapabilityFormatters.formatShutterSpeed(16_666_666L))
        assertEquals("0.5 s", CapabilityFormatters.formatShutterSpeed(500_000_000L))
        assertEquals("2.0 s", CapabilityFormatters.formatShutterSpeed(2_000_000_000L))
    }

    @Test
    fun formatReportMarkdownIncludesAllFourSpikeSections() {
        val report = HardwareCapabilityReport(
            manufacturer = "Google",
            model = "Pixel 9 Pro",
            device = "caiman",
            androidRelease = "17",
            sdkInt = 37,
            cameraxVersion = "1.6.2",
            cameras = listOf(
                CameraHardwareInfo(
                    cameraId = "0",
                    facing = "BACK",
                    hardwareLevel = "LEVEL_3",
                    minZoomRatio = 0.5f,
                    maxZoomRatio = 30.0f,
                    isLogicalMultiCamera = true,
                    supportsRawDng = true,
                    supportsUltraHdr = true,
                    supportedVideoDynamicRanges = listOf("SDR", "HLG 10-bit"),
                    maxJpegWidth = 4080,
                    maxJpegHeight = 3072,
                    physicalLenses = listOf(
                        PhysicalLensInfo("2", 2.2f, 0.5f, "WW", 4080, 3072),
                        PhysicalLensInfo("3", 6.9f, 1.0f, "NO", 4080, 3072),
                        PhysicalLensInfo("4", 18.0f, 5.0f, "TE", 4080, 3072),
                    ),
                    proCapabilities = ProCapabilitiesSummary(
                        supportsManualSensor = true,
                        supportsManualPostProcessing = true,
                        isoMin = 50,
                        isoMax = 12800,
                        exposureTimeMinNs = 100_000L,
                        exposureTimeMaxNs = 1_000_000_000L,
                        minFocusDistanceDiopters = 10.0f,
                        supportsOpticalStabilization = true,
                    ),
                    highSpeedModes = listOf("1920x1080@240fps", "1920x1080@120fps"),
                ),
            ),
            extensions = listOf(
                ExtensionSupportRow("NIGHT", 4, backSupported = true, frontSupported = true),
                ExtensionSupportRow("HDR", 3, backSupported = true, frontSupported = false),
            ),
            concurrentCamera = ConcurrentCameraSummary(
                supportedPairCount = 1,
                hasFrontBackPair = true,
                pairDescriptions = listOf("Paar 1: BACK(id=0) + FRONT(id=1)"),
            ),
        )
        val live = LiveTestResults(
            photoCaptures = listOf("SPIKE_BACK_NIGHT.jpg (420 ms)"),
            dualCamStatus = "Aktiv",
            dualCamBackZoomRange = "1×..8×",
            dualCamFrontZoomRange = "1×..5×",
            immich360ExportStatus = "OK",
        )

        val md = CapabilityFormatters.formatReportMarkdown(report, live)
        assertTrue(md.contains("Google Pixel 9 Pro"))
        assertTrue(md.contains("| NIGHT | JA | JA |"))
        assertTrue(md.contains("Front+Back: JA"))
        assertTrue(md.contains("Ultra HDR (JPEG_R): JA"))
        assertTrue(md.contains("1920x1080@240fps"))
        assertTrue(md.contains("SPIKE_BACK_NIGHT.jpg"))
    }
}
