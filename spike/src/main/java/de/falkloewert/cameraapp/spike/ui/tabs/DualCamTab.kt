package de.falkloewert.cameraapp.spike.ui.tabs

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.spike.camera.await
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DualCamTab(
    onDualTelemetry: (status: String, backRange: String, frontRange: String) -> Unit,
    onDualVideoStatus: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var statusText by remember { mutableStateOf("Starte ConcurrentCamera (Back + Front)…") }
    var backCamera by remember { mutableStateOf<Camera?>(null) }
    var frontCamera by remember { mutableStateOf<Camera?>(null) }
    var backMinZoom by remember { mutableFloatStateOf(1f) }
    var backMaxZoom by remember { mutableFloatStateOf(1f) }
    var backZoom by remember { mutableFloatStateOf(1f) }

    var frontMinZoom by remember { mutableFloatStateOf(1f) }
    var frontMaxZoom by remember { mutableFloatStateOf(1f) }
    var frontZoom by remember { mutableFloatStateOf(1f) }

    var backVideoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var videoStatus by remember { mutableStateOf("Bereit") }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val backPreviewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val frontPreviewView = remember {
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

    LaunchedEffect(Unit) {
        try {
            val provider = ProcessCameraProvider.getInstance(context).await(context.mainExecutor)
            cameraProviderRef = provider
            val pair = provider.availableConcurrentCameraInfos.firstOrNull { infos ->
                val facings = infos.map { it.lensFacing }.toSet()
                facings.contains(CameraSelector.LENS_FACING_BACK) &&
                    facings.contains(CameraSelector.LENS_FACING_FRONT)
            }
            if (pair == null) {
                statusText = "Gerät meldet KEIN Front+Back ConcurrentCamera-Paar."
                onDualTelemetry(statusText, "-", "-")
                return@LaunchedEffect
            }

            val backInfo = pair.first { it.lensFacing == CameraSelector.LENS_FACING_BACK }
            val frontInfo = pair.first { it.lensFacing == CameraSelector.LENS_FACING_FRONT }

            val backPreview = Preview.Builder().build().also {
                it.surfaceProvider = backPreviewView.surfaceProvider
            }
            val frontPreview = Preview.Builder().build().also {
                it.surfaceProvider = frontPreviewView.surfaceProvider
            }

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD))
                .build()
            val videoCapture = VideoCapture.withOutput(recorder)
            backVideoCapture = videoCapture

            val backConfig = ConcurrentCamera.SingleCameraConfig(
                backInfo.cameraSelector,
                UseCaseGroup.Builder()
                    .addUseCase(backPreview)
                    .addUseCase(videoCapture)
                    .build(),
                lifecycleOwner,
            )
            val frontConfig = ConcurrentCamera.SingleCameraConfig(
                frontInfo.cameraSelector,
                UseCaseGroup.Builder()
                    .addUseCase(frontPreview)
                    .build(),
                lifecycleOwner,
            )

            provider.unbindAll()
            val concurrent = provider.bindToLifecycle(listOf(backConfig, frontConfig))
            val cams = concurrent.cameras
            val bCam = cams.firstOrNull { it.cameraInfo.lensFacing == CameraSelector.LENS_FACING_BACK }
            val fCam = cams.firstOrNull { it.cameraInfo.lensFacing == CameraSelector.LENS_FACING_FRONT }
            backCamera = bCam
            frontCamera = fCam

            val bz = bCam?.cameraInfo?.zoomState?.value
            val fz = fCam?.cameraInfo?.zoomState?.value
            backMinZoom = bz?.minZoomRatio ?: 1f
            backMaxZoom = bz?.maxZoomRatio ?: 1f
            backZoom = bz?.zoomRatio ?: 1f

            frontMinZoom = fz?.minZoomRatio ?: 1f
            frontMaxZoom = fz?.maxZoomRatio ?: 1f
            frontZoom = fz?.zoomRatio ?: 1f

            val backRangeText = "${CapabilityFormatters.formatZoomLabel(backMinZoom)}..${CapabilityFormatters.formatZoomLabel(backMaxZoom)}"
            val frontRangeText = "${CapabilityFormatters.formatZoomLabel(frontMinZoom)}..${CapabilityFormatters.formatZoomLabel(frontMaxZoom)}"
            statusText = "Dual-Cam AKTIV! Back $backRangeText · Selfie $frontRangeText"
            onDualTelemetry("Aktiv (Front+Back parallel)", backRangeText, frontRangeText)
        } catch (t: Throwable) {
            statusText = "Dual-Cam Fehler: ${t::class.simpleName}: ${t.message}"
            onDualTelemetry(statusText, "-", "-")
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background),
        ) {
            // Main back camera stream
            AndroidView(
                factory = { backPreviewView },
                modifier = Modifier.fillMaxSize(),
            )

            // Floating Snapchat-style circular Selfie Bubble
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 56.dp, end = 16.dp)
                    .size(136.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
            ) {
                AndroidView(
                    factory = { frontPreviewView },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .background(
                        MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                        shape = MaterialTheme.shapes.small,
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Rückkamera Zoom: ${CapabilityFormatters.formatZoomLabel(backZoom)} " +
                    "(${CapabilityFormatters.formatZoomLabel(backMinZoom)}..${CapabilityFormatters.formatZoomLabel(backMaxZoom)})",
                style = MaterialTheme.typography.labelLarge,
            )
            Slider(
                value = backZoom.coerceIn(backMinZoom, backMaxZoom.coerceAtLeast(backMinZoom)),
                valueRange = backMinZoom..backMaxZoom.coerceAtLeast(backMinZoom + 0.01f),
                enabled = backCamera != null && backMaxZoom > backMinZoom,
                onValueChange = { ratio ->
                    backZoom = ratio
                    backCamera?.cameraControl?.setZoomRatio(ratio)
                },
            )

            Text(
                text = "Selfie-Bubble Zoom: ${CapabilityFormatters.formatZoomLabel(frontZoom)} " +
                    "(${CapabilityFormatters.formatZoomLabel(frontMinZoom)}..${CapabilityFormatters.formatZoomLabel(frontMaxZoom)})",
                style = MaterialTheme.typography.labelLarge,
            )
            Slider(
                value = frontZoom.coerceIn(frontMinZoom, frontMaxZoom.coerceAtLeast(frontMinZoom)),
                valueRange = frontMinZoom..frontMaxZoom.coerceAtLeast(frontMinZoom + 0.01f),
                enabled = frontCamera != null && frontMaxZoom > frontMinZoom,
                onValueChange = { ratio ->
                    frontZoom = ratio
                    frontCamera?.cameraControl?.setZoomRatio(ratio)
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Video: $videoStatus",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = backVideoCapture != null,
                    onClick = {
                        val running = activeRecording
                        if (running != null) {
                            running.stop()
                            activeRecording = null
                            return@Button
                        }
                        val vc = backVideoCapture ?: return@Button
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val fileName = "SPIKE_DUAL_$stamp.mp4"
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/CameraSpike")
                        }
                        val options = MediaStoreOutputOptions.Builder(
                            context.contentResolver,
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        ).setContentValues(values).build()

                        var pending = vc.output.prepareRecording(context, options)
                        val hasAudio = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasAudio) {
                            pending = pending.withAudioEnabled()
                        }
                        activeRecording = pending.start(context.mainExecutor) { event ->
                            when (event) {
                                is VideoRecordEvent.Start -> {
                                    videoStatus = "Aufnahme läuft…"
                                    onDualVideoStatus("Aufnahme gestartet")
                                }
                                is VideoRecordEvent.Finalize -> {
                                    activeRecording = null
                                    val msg = if (event.hasError()) {
                                        "Fehler ${event.error}: ${event.cause?.message}"
                                    } else {
                                        "OK ($fileName)"
                                    }
                                    videoStatus = msg
                                    onDualVideoStatus(msg)
                                }
                            }
                        }
                    },
                ) {
                    Text(if (activeRecording != null) "Stopp" else "Dual-Video Test")
                }
            }
        }
    }
}
