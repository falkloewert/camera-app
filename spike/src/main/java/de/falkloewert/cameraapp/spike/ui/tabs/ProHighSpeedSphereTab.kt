package de.falkloewert.cameraapp.spike.ui.tabs

import android.content.ContentValues
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.HighSpeedVideoSessionConfig
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.spike.camera.HighSpeedPlanner
import de.falkloewert.cameraapp.spike.camera.await
import de.falkloewert.cameraapp.spike.media.SphereTestImageGenerator
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import de.falkloewert.cameraapp.spike.model.HardwareCapabilityReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalCamera2Interop::class)
@Composable
fun ProHighSpeedSphereTab(
    report: HardwareCapabilityReport?,
    onProStatus: (String) -> Unit,
    onHighSpeedStatus: (String) -> Unit,
    onSphereStatus: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val backHardware = remember(report) {
        report?.cameras?.firstOrNull { it.facing == "BACK" }
    }
    val isoMin = (backHardware?.proCapabilities?.isoMin ?: 100).toFloat()
    val isoMax = (backHardware?.proCapabilities?.isoMax ?: 3200).coerceAtMost(6400).toFloat()
    val maxFocusDpt = (backHardware?.proCapabilities?.minFocusDistanceDiopters ?: 10f).coerceAtLeast(1f)

    var manualActive by remember { mutableStateOf(false) }
    var targetIso by remember { mutableFloatStateOf(400f) }
    var targetShutterIndex by remember { mutableFloatStateOf(4f) }
    var targetFocusDpt by remember { mutableFloatStateOf(0f) }
    var highSpeedMode by remember { mutableStateOf(false) }

    var liveReadout by remember { mutableStateOf("Warte auf Sensor-Daten…") }
    var highSpeedInfo by remember { mutableStateOf("Bereit (120/240 fps Test)") }
    var sphereInfo by remember { mutableStateOf("Erzeugt 2048×1024 Equirectangular JPEG mit GPano-XMP") }

    var activeCamera by remember { mutableStateOf<Camera?>(null) }
    var highSpeedCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val shutterStopsNs = remember {
        listOf(
            250_000L, // 1/4000s
            1_000_000L, // 1/1000s
            4_000_000L, // 1/250s
            16_666_666L, // 1/60s
            33_333_333L, // 1/30s
            100_000_000L, // 1/10s
            500_000_000L, // 0.5s
        )
    }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeRecording?.stop() }
            runCatching { cameraProviderRef?.unbindAll() }
        }
    }

    LaunchedEffect(highSpeedMode) {
        val wantHighSpeed = highSpeedMode
        try {
            val provider = ProcessCameraProvider.getInstance(context).await(context.mainExecutor)
            cameraProviderRef = provider
            provider.unbindAll()
            highSpeedCapture = null

            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            if (wantHighSpeed) {
                val cameraInfo = provider.getCameraInfo(selector)
                val hsCaps = Recorder.getHighSpeedVideoCapabilities(cameraInfo)
                if (hsCaps == null) {
                    highSpeedInfo = "CameraX HighSpeedVideoCapabilities == null auf diesem Gerät"
                    onHighSpeedStatus(highSpeedInfo)
                    highSpeedMode = false
                    return@LaunchedEffect
                }
                val qualities = hsCaps.getSupportedQualities(DynamicRange.SDR)
                val attempts = HighSpeedPlanner.orderAttempts(qualities, listOf(Quality.FHD, Quality.HD))
                if (attempts.isEmpty()) {
                    highSpeedInfo = "Keine High-Speed-Qualität für SDR gemeldet"
                    onHighSpeedStatus(highSpeedInfo)
                    highSpeedMode = false
                    return@LaunchedEffect
                }
                val failures = mutableListOf<String>()
                for (attempt in attempts) {
                    val label = "${attempt.quality}${if (attempt.withPreview) "" else " ohne Vorschau"}"
                    try {
                        val recorder = Recorder.Builder()
                            .setQualitySelector(QualitySelector.from(attempt.quality))
                            .build()
                        val vc = VideoCapture.withOutput(recorder)
                        val preview = if (attempt.withPreview) {
                            Preview.Builder()
                                .setResolutionSelector(
                                    ResolutionSelector.Builder()
                                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                                        .build(),
                                )
                                .build()
                                .also { it.surfaceProvider = previewView.surfaceProvider }
                        } else {
                            null
                        }
                        val probeConfig = HighSpeedVideoSessionConfig(vc, preview)
                        // Highest fps first; among equal maxima prefer the fixed range (e.g. [240, 240]).
                        val bestFps = cameraInfo.getSupportedFrameRateRanges(probeConfig)
                            .sortedWith(compareBy({ it.upper }, { it.lower }))
                            .lastOrNull()
                        val sessionConfig = if (bestFps != null) {
                            HighSpeedVideoSessionConfig(
                                videoCapture = vc,
                                preview = preview,
                                frameRateRange = bestFps,
                                isSlowMotionEnabled = true,
                            )
                        } else {
                            probeConfig
                        }
                        activeCamera = provider.bindToLifecycle(lifecycleOwner, selector, sessionConfig)
                        highSpeedCapture = vc
                        val skipped = if (failures.isEmpty()) "" else " · vorher fehlgeschlagen: ${failures.joinToString("; ")}"
                        highSpeedInfo = "High-Speed gebunden: $label @ ${bestFps ?: "default"} (SlowMo=true)$skipped"
                        onHighSpeedStatus(highSpeedInfo)
                        break
                    } catch (t: Throwable) {
                        provider.unbindAll()
                        failures += "$label: ${t::class.simpleName}: ${t.message}"
                    }
                }
                if (highSpeedCapture == null) {
                    // Rebinds the normal preview so the viewfinder is not left black.
                    highSpeedMode = false
                    error("Kein High-Speed-Versuch hat gebunden (${failures.joinToString(" | ")})")
                }
            } else {
                val previewBuilder = Preview.Builder()
                Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(
                    object : CameraCaptureSession.CaptureCallback() {
                        private var lastUpdateMs = 0L

                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult,
                        ) {
                            val now = System.currentTimeMillis()
                            if (now - lastUpdateMs < 350L) return
                            lastUpdateMs = now
                            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                            val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
                            val activePhys = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: "-"
                            val readout = "Live: ISO=${iso ?: "-"} · ${exp?.let(CapabilityFormatters::formatShutterSpeed) ?: "-"} · " +
                                "Fokus=${focus?.let { String.format(Locale.US, "%.2f", it) } ?: "-"} dpt · Linse=$activePhys"
                            liveReadout = readout
                        }
                    },
                )
                val preview = previewBuilder.build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                activeCamera = provider.bindToLifecycle(lifecycleOwner, selector, preview)
            }
        } catch (t: Throwable) {
            val err = "Fehler (${if (wantHighSpeed) "HighSpeed" else "Pro"}): ${t::class.simpleName}: ${t.message}"
            if (wantHighSpeed) {
                highSpeedInfo = err
                onHighSpeedStatus(err)
            } else {
                liveReadout = err
                onProStatus(err)
            }
        }
    }

    fun applyManualControls() {
        val cam = activeCamera ?: return
        val shutterNs = shutterStopsNs[targetShutterIndex.toInt().coerceIn(0, shutterStopsNs.lastIndex)]
        val isoInt = targetIso.toInt().coerceIn(isoMin.toInt(), isoMax.toInt())
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoInt)
            .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, targetFocusDpt)
            .build()
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options)
        manualActive = true
        onProStatus("Manuell gesetzt: ISO $isoInt, ${CapabilityFormatters.formatShutterSpeed(shutterNs)}, Fokus ${String.format(Locale.US, "%.2f", targetFocusDpt)} dpt")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(MaterialTheme.colorScheme.background),
        ) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            Text(
                text = liveReadout,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.78f))
                    .padding(6.dp),
            )
        }

        // Section A: Camera2Interop Manual Pro Controls
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "A. Camera2Interop Pro-Test (ISO, Shutter, Fokus, Linsen)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )

                val lenses = backHardware?.physicalLenses.orEmpty()
                if (lenses.isNotEmpty() && !highSpeedMode) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        lenses.forEach { lens ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    activeCamera?.cameraControl?.setZoomRatio(lens.relativeZoomFactor)
                                },
                                label = { Text("${lens.label} (${CapabilityFormatters.formatZoomLabel(lens.relativeZoomFactor)})") },
                            )
                        }
                    }
                }

                Text("ISO: ${targetIso.toInt()}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = targetIso.coerceIn(isoMin, isoMax.coerceAtLeast(isoMin + 1f)),
                    valueRange = isoMin..isoMax.coerceAtLeast(isoMin + 1f),
                    enabled = !highSpeedMode,
                    onValueChange = {
                        targetIso = it
                        if (manualActive) applyManualControls()
                    },
                )

                val chosenShutter = shutterStopsNs[targetShutterIndex.toInt().coerceIn(0, shutterStopsNs.lastIndex)]
                Text("Verschlusszeit: ${CapabilityFormatters.formatShutterSpeed(chosenShutter)}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = targetShutterIndex,
                    valueRange = 0f..(shutterStopsNs.lastIndex.toFloat()),
                    steps = shutterStopsNs.size - 2,
                    enabled = !highSpeedMode,
                    onValueChange = {
                        targetShutterIndex = it
                        if (manualActive) applyManualControls()
                    },
                )

                Text(
                    "Manueller Fokus: ${String.format(Locale.US, "%.2f", targetFocusDpt)} dpt (0 = ∞)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = targetFocusDpt.coerceIn(0f, maxFocusDpt),
                    valueRange = 0f..maxFocusDpt,
                    enabled = !highSpeedMode,
                    onValueChange = {
                        targetFocusDpt = it
                        if (manualActive) applyManualControls()
                    },
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !highSpeedMode && activeCamera != null,
                        onClick = { applyManualControls() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Manuell anwenden")
                    }
                    OutlinedButton(
                        enabled = !highSpeedMode && activeCamera != null,
                        onClick = {
                            val cam = activeCamera ?: return@OutlinedButton
                            Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
                            manualActive = false
                            onProStatus("Zurück auf Auto")
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Auto-Reset")
                    }
                }
            }
        }

        // Section B: High-Speed 120/240fps
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "B. Zeitlupe / High-Speed (CameraX 1.6)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(highSpeedInfo, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { highSpeedMode = !highSpeedMode },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (highSpeedMode) "High-Speed aus" else "High-Speed aktivieren")
                    }
                    Button(
                        enabled = highSpeedMode && highSpeedCapture != null,
                        onClick = {
                            val running = activeRecording
                            if (running != null) {
                                running.stop()
                                activeRecording = null
                                return@Button
                            }
                            val vc = highSpeedCapture ?: return@Button
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            val fileName = "SPIKE_SLOWMO_$stamp.mp4"
                            val values = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/CameraSpike")
                            }
                            val options = MediaStoreOutputOptions.Builder(
                                context.contentResolver,
                                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            ).setContentValues(values).build()

                            activeRecording = vc.output.prepareRecording(context, options)
                                .start(context.mainExecutor) { event ->
                                    when (event) {
                                        is VideoRecordEvent.Start -> {
                                            highSpeedInfo = "Zeitlupe läuft…"
                                            onHighSpeedStatus("Aufnahme gestartet")
                                        }
                                        is VideoRecordEvent.Finalize -> {
                                            activeRecording = null
                                            val msg = if (event.hasError()) {
                                                "Fehler ${event.error}: ${event.cause?.message}"
                                            } else {
                                                "OK gespeichert: $fileName"
                                            }
                                            highSpeedInfo = msg
                                            onHighSpeedStatus(msg)
                                        }
                                    }
                                }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (activeRecording != null) "Stopp" else "SlowMo aufnehmen")
                    }
                }
            }
        }

        // Section C: Immich 360° GPano XMP Test
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "C. Immich 360°-Kompatibilität (GPano XMP)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(sphereInfo, style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = {
                        sphereInfo = "Erzeuge 360°-Testbild…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { SphereTestImageGenerator.generateAndSave(context) }
                            }
                            result.onSuccess { exp ->
                                val msg = "Gespeichert: Pictures/CameraSpike/${exp.displayName} (${exp.sizeBytes / 1024} KB, GPano:UsePanoramaViewer=True)"
                                sphereInfo = msg
                                onSphereStatus(msg)
                            }.onFailure { err ->
                                val msg = "Fehler 360°-Export: ${err.message}"
                                sphereInfo = msg
                                onSphereStatus(msg)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Immich 360°-Testbild erzeugen & speichern")
                }
            }
        }
    }
}
