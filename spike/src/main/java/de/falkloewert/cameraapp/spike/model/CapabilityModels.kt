package de.falkloewert.cameraapp.spike.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class PhysicalLensInfo(
    val physicalId: String,
    val focalLengthMm: Float,
    val relativeZoomFactor: Float,
    val label: String,
    val maxJpegWidth: Int,
    val maxJpegHeight: Int,
)

data class CameraHardwareInfo(
    val cameraId: String,
    val facing: String,
    val hardwareLevel: String,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val isLogicalMultiCamera: Boolean,
    val supportsRawDng: Boolean,
    val supportsUltraHdr: Boolean,
    val supportedVideoDynamicRanges: List<String>,
    val maxJpegWidth: Int,
    val maxJpegHeight: Int,
    val physicalLenses: List<PhysicalLensInfo>,
    val proCapabilities: ProCapabilitiesSummary,
    val highSpeedModes: List<String>,
)

data class ProCapabilitiesSummary(
    val supportsManualSensor: Boolean,
    val supportsManualPostProcessing: Boolean,
    val isoMin: Int?,
    val isoMax: Int?,
    val exposureTimeMinNs: Long?,
    val exposureTimeMaxNs: Long?,
    val minFocusDistanceDiopters: Float,
    val supportsOpticalStabilization: Boolean,
)

data class ExtensionSupportRow(
    val modeName: String,
    val extensionMode: Int,
    val backSupported: Boolean,
    val frontSupported: Boolean,
)

data class ConcurrentCameraSummary(
    val supportedPairCount: Int,
    val hasFrontBackPair: Boolean,
    val pairDescriptions: List<String>,
)

data class LiveTestResults(
    val photoCaptures: List<String> = emptyList(),
    val dualCamStatus: String = "Noch nicht getestet",
    val dualCamBackZoomRange: String = "-",
    val dualCamFrontZoomRange: String = "-",
    val dualCamVideoStatus: String = "Noch nicht getestet",
    val proInteropStatus: String = "Noch nicht getestet",
    val highSpeedRecordStatus: String = "Noch nicht getestet",
    val immich360ExportStatus: String = "Noch nicht getestet",
)

data class HardwareCapabilityReport(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdkInt: Int,
    val cameraxVersion: String,
    val cameras: List<CameraHardwareInfo>,
    val extensions: List<ExtensionSupportRow>,
    val concurrentCamera: ConcurrentCameraSummary,
    val scanError: String? = null,
)

object CapabilityFormatters {

    /**
     * Computes relative optical zoom factor for a physical lens compared to the primary (median/main) lens.
     */
    fun computeRelativeZoomFactor(focalLengthMm: Float, referenceMainFocalMm: Float): Float {
        if (focalLengthMm <= 0f || referenceMainFocalMm <= 0f) return 1f
        return focalLengthMm / referenceMainFocalMm
    }

    /**
     * Classifies a physical lens into a concise label based on its relative focal ratio.
     * Device-agnostic (no Pixel hardcoding).
     */
    fun classifyLensLabel(relativeZoomFactor: Float): String {
        return when {
            relativeZoomFactor < 0.75f -> "WW"
            relativeZoomFactor <= 1.6f -> "NO"
            else -> "TE"
        }
    }

    /**
     * Filters standard zoom pill stops so only stops actually supported by the device camera are offered.
     */
    fun filterSupportedZoomStops(
        minZoom: Float,
        maxZoom: Float,
        candidates: List<Float> = listOf(0.5f, 1.0f, 2.0f, 5.0f),
    ): List<Float> {
        if (maxZoom < minZoom) return listOf(1.0f)
        val filtered = candidates.filter { it >= minZoom - 0.03f && it <= maxZoom + 0.03f }
            .map { it.coerceIn(minZoom, maxZoom) }
        return filtered.ifEmpty { listOf(minZoom.coerceAtLeast(1.0f).coerceAtMost(maxZoom)) }
    }

    fun formatZoomLabel(ratio: Float): String {
        val rounded = (ratio * 10f).roundToInt() / 10f
        return if (abs(rounded - rounded.toInt()) < 0.05f) {
            "${rounded.toInt()}×"
        } else {
            String.format(Locale.US, "%.1f×", rounded)
        }
    }

    fun formatShutterSpeed(exposureNs: Long): String {
        if (exposureNs <= 0L) return "Auto"
        val seconds = exposureNs / 1_000_000_000.0
        return if (seconds >= 0.5) {
            String.format(Locale.US, "%.1f s", seconds)
        } else {
            val denom = (1_000_000_000.0 / exposureNs).roundToInt().coerceAtLeast(1)
            "1/${denom} s"
        }
    }

    fun formatReportMarkdown(
        report: HardwareCapabilityReport,
        live: LiveTestResults,
    ): String = buildString {
        appendLine("# Camera-App Hardware-Spike Report")
        appendLine()
        appendLine("- **Gerät:** ${report.manufacturer} ${report.model} (`${report.device}`)")
        appendLine("- **Android:** ${report.androidRelease} (API ${report.sdkInt})")
        appendLine("- **CameraX:** ${report.cameraxVersion}")
        if (report.scanError != null) {
            appendLine("- **Scan-Fehler:** ${report.scanError}")
        }
        appendLine()
        appendLine("## 1. CameraX Vendor Extensions")
        appendLine("| Modus | Rückkamera | Frontkamera |")
        appendLine("|---|---|---|")
        for (ext in report.extensions) {
            val back = if (ext.backSupported) "JA" else "NEIN"
            val front = if (ext.frontSupported) "JA" else "NEIN"
            appendLine("| ${ext.modeName} | $back | $front |")
        }
        appendLine()
        appendLine("## 2. Dual-Kamera (ConcurrentCamera)")
        appendLine("- **Paare gefunden:** ${report.concurrentCamera.supportedPairCount} (Front+Back: ${if (report.concurrentCamera.hasFrontBackPair) "JA" else "NEIN"})")
        for (desc in report.concurrentCamera.pairDescriptions) {
            appendLine("  - $desc")
        }
        appendLine("- **Live-Test Dual-Vorschau:** ${live.dualCamStatus}")
        appendLine("- **Live-Zoom Back / Front:** ${live.dualCamBackZoomRange} / ${live.dualCamFrontZoomRange}")
        appendLine("- **Live-Test Dual-Video:** ${live.dualCamVideoStatus}")
        appendLine()
        appendLine("## 3. Kameras, Linsen, Ultra HDR, Pro & High-Speed")
        for (cam in report.cameras) {
            appendLine("### Kamera `${cam.cameraId}` (${cam.facing}, ${cam.hardwareLevel})")
            appendLine("- Zoom: ${formatZoomLabel(cam.minZoomRatio)} .. ${formatZoomLabel(cam.maxZoomRatio)} | Max JPEG: ${cam.maxJpegWidth}×${cam.maxJpegHeight}")
            appendLine("- Ultra HDR (JPEG_R): ${if (cam.supportsUltraHdr) "JA" else "NEIN"} | RAW DNG: ${if (cam.supportsRawDng) "JA" else "NEIN"}")
            appendLine("- Video Dynamic Ranges: ${cam.supportedVideoDynamicRanges.joinToString(", ").ifEmpty { "-" }}")
            if (cam.physicalLenses.isNotEmpty()) {
                val lensText = cam.physicalLenses.joinToString("; ") {
                    "${it.label} (id=${it.physicalId}, ${String.format(Locale.US, "%.2f", it.focalLengthMm)}mm ≈ ${formatZoomLabel(it.relativeZoomFactor)}, ${it.maxJpegWidth}×${it.maxJpegHeight})"
                }
                appendLine("- Physische Linsen: $lensText")
            }
            val pro = cam.proCapabilities
            appendLine(
                "- Pro (Camera2Interop): ManualSensor=${pro.supportsManualSensor}, ISO=${pro.isoMin}..${pro.isoMax}, " +
                    "Shutter=${pro.exposureTimeMinNs?.let(::formatShutterSpeed) ?: "-"}..${pro.exposureTimeMaxNs?.let(::formatShutterSpeed) ?: "-"}, " +
                    "MinFocus=${String.format(Locale.US, "%.2f", pro.minFocusDistanceDiopters)} dpt, OIS=${pro.supportsOpticalStabilization}"
            )
            appendLine("- High-Speed (120/240fps): ${cam.highSpeedModes.take(8).joinToString(", ").ifEmpty { "keine gemeldet" }}")
        }
        appendLine()
        appendLine("## 4. Live-Test-Protokoll")
        appendLine("- **Pro-Interop:** ${live.proInteropStatus}")
        appendLine("- **High-Speed Aufnahme:** ${live.highSpeedRecordStatus}")
        appendLine("- **Immich 360°-Testbild:** ${live.immich360ExportStatus}")
        if (live.photoCaptures.isNotEmpty()) {
            appendLine("- **Testfotos:**")
            for (shot in live.photoCaptures) {
                appendLine("  - $shot")
            }
        }
    }
}
