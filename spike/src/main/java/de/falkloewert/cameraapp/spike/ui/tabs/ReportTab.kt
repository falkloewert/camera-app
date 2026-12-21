package de.falkloewert.cameraapp.spike.ui.tabs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import de.falkloewert.cameraapp.spike.scan.ScanProbeActivity
import de.falkloewert.cameraapp.spike.model.HardwareCapabilityReport
import de.falkloewert.cameraapp.spike.model.LiveTestResults

@Composable
fun ReportTab(
    report: HardwareCapabilityReport?,
    liveResults: LiveTestResults,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    if (report == null) {
        Column(
            modifier = modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(12.dp))
            Text("Scanne Kamera-Hardware…")
        }
        return
    }

    val markdownReport = CapabilityFormatters.formatReportMarkdown(report, liveResults)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "${report.manufacturer} ${report.model}",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Android ${report.androidRelease} (API ${report.sdkInt}) · CameraX ${report.cameraxVersion}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Camera Spike Report", markdownReport))
                    Toast.makeText(context, "Report in Zwischenablage kopiert", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Report kopieren")
            }
            OutlinedButton(
                onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Camera-App Hardware-Spike Report")
                        putExtra(Intent.EXTRA_TEXT, markdownReport)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Spike-Report teilen"))
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Teilen")
            }
        }

        OutlinedButton(onClick = { context.startActivity(Intent(context, ScanProbeActivity::class.java)) }) {
            Text("3D-Scan testen")
        }

        // Summary Card 1: Extensions
        SummaryCard(title = "1. Pixel/Vendor Extensions (CameraX)") {
            report.extensions.forEach { row ->
                val b = if (row.backSupported) "JA" else "nein"
                val f = if (row.frontSupported) "JA" else "nein"
                Text(
                    text = "${row.modeName}: Rück=$b · Front=$f",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // Summary Card 2: Dual Camera
        SummaryCard(title = "2. Dual-Kamera (ConcurrentCamera)") {
            Text(
                text = "Front+Back Paar: ${if (report.concurrentCamera.hasFrontBackPair) "JA (${report.concurrentCamera.supportedPairCount} Paare)" else "NEIN"}",
                fontWeight = FontWeight.SemiBold,
            )
            Text("Live-Vorschau: ${liveResults.dualCamStatus}")
            Text("Zoom Back / Front: ${liveResults.dualCamBackZoomRange} / ${liveResults.dualCamFrontZoomRange}")
            Text("Dual-Video: ${liveResults.dualCamVideoStatus}")
        }

        // Summary Card 3: Cameras, Ultra HDR, Pro, High-Speed
        SummaryCard(title = "3. Sensoren, Ultra HDR, Pro & High-Speed") {
            report.cameras.forEach { cam ->
                Text(
                    text = "${cam.facing} (id=${cam.cameraId}, ${cam.hardwareLevel})",
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Zoom ${CapabilityFormatters.formatZoomLabel(cam.minZoomRatio)}..${CapabilityFormatters.formatZoomLabel(cam.maxZoomRatio)} · " +
                        "UltraHDR=${if (cam.supportsUltraHdr) "JA" else "nein"} · RAW=${if (cam.supportsRawDng) "JA" else "nein"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (cam.physicalLenses.isNotEmpty()) {
                    Text(
                        text = "Linsen: " + cam.physicalLenses.joinToString(" | ") {
                            "${it.label} (${CapabilityFormatters.formatZoomLabel(it.relativeZoomFactor)})"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (cam.highSpeedModes.isNotEmpty()) {
                    Text(
                        text = "High-Speed: ${cam.highSpeedModes.take(4).joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        // Summary Card 4: Live Test Status
        SummaryCard(title = "4. Live-Test-Protokoll") {
            Text("Pro-Interop: ${liveResults.proInteropStatus}", style = MaterialTheme.typography.bodySmall)
            Text("High-Speed Video: ${liveResults.highSpeedRecordStatus}", style = MaterialTheme.typography.bodySmall)
            Text("Immich 360°: ${liveResults.immich360ExportStatus}", style = MaterialTheme.typography.bodySmall)
            Text("Testfotos gespeichert: ${liveResults.photoCaptures.size}", style = MaterialTheme.typography.bodySmall)
        }

        OutlinedButton(
            onClick = onRescan,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Hardware erneut scannen")
        }
    }
}

@Composable
private fun SummaryCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            content()
        }
    }
}
