package de.falkloewert.cameraapp.spike.ui.tabs

import android.content.ContentValues
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.spike.camera.await
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val EXTENSION_OPTIONS = listOf(
    "Normal" to ExtensionMode.NONE,
    "Auto" to ExtensionMode.AUTO,
    "HDR" to ExtensionMode.HDR,
    "Night" to ExtensionMode.NIGHT,
    "Bokeh" to ExtensionMode.BOKEH,
)

@Composable
fun PhotoExtensionsTab(
    onPhotoLogged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var useFront by remember { mutableStateOf(false) }
    var selectedExtension by remember { mutableIntStateOf(ExtensionMode.NONE) }
    var ultraHdrEnabled by remember { mutableStateOf(false) }
    var ultraHdrSupported by remember { mutableStateOf(false) }
    var availableModes by remember { mutableStateOf(setOf(ExtensionMode.NONE)) }
    var zoomStops by remember { mutableStateOf(listOf(1.0f)) }
    var currentZoom by remember { mutableFloatStateOf(1.0f) }
    var statusText by remember { mutableStateOf("Initialisiere Kamera…") }
    var capturing by remember { mutableStateOf(false) }

    var activeCamera by remember { mutableStateOf<Camera?>(null) }
    var activeImageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { cameraProviderRef?.unbindAll() }
        }
    }

    LaunchedEffect(useFront, selectedExtension, ultraHdrEnabled) {
        val baseSelector = if (useFront) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        try {
            val provider = ProcessCameraProvider.getInstance(context).await(context.mainExecutor)
            cameraProviderRef = provider
            val extManager = ExtensionsManager.getInstanceAsync(context, provider).await(context.mainExecutor)

            val supported = mutableSetOf(ExtensionMode.NONE)
            for ((_, mode) in EXTENSION_OPTIONS) {
                if (mode != ExtensionMode.NONE &&
                    runCatching { extManager.isExtensionAvailable(baseSelector, mode) }.getOrDefault(false)
                ) {
                    supported.add(mode)
                }
            }
            availableModes = supported

            val effectiveMode = if (selectedExtension in supported) selectedExtension else ExtensionMode.NONE
            if (effectiveMode != selectedExtension) {
                selectedExtension = effectiveMode
            }

            val finalSelector = if (effectiveMode == ExtensionMode.NONE) {
                baseSelector
            } else {
                extManager.getExtensionEnabledCameraSelector(baseSelector, effectiveMode)
            }

            provider.unbindAll()

            val cameraInfo = provider.getCameraInfo(finalSelector)
            val imageCaps = ImageCapture.getImageCaptureCapabilities(cameraInfo)
            val canUltraHdr = effectiveMode == ExtensionMode.NONE &&
                imageCaps.supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
            ultraHdrSupported = canUltraHdr

            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }

            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            if (canUltraHdr && ultraHdrEnabled) {
                captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
            }
            val imageCapture = captureBuilder.build()

            val camera = provider.bindToLifecycle(lifecycleOwner, finalSelector, preview, imageCapture)
            activeCamera = camera
            activeImageCapture = imageCapture

            val z = camera.cameraInfo.zoomState.value
            val minZ = z?.minZoomRatio ?: 1.0f
            val maxZ = z?.maxZoomRatio ?: 1.0f
            zoomStops = CapabilityFormatters.filterSupportedZoomStops(minZ, maxZ)
            currentZoom = z?.zoomRatio ?: 1.0f

            val modeLabel = EXTENSION_OPTIONS.firstOrNull { it.second == effectiveMode }?.first ?: "Normal"
            val hdrTag = if (canUltraHdr && ultraHdrEnabled) " + Ultra HDR" else ""
            statusText = "${if (useFront) "Front" else "Rück"} · $modeLabel$hdrTag · Zoom ${CapabilityFormatters.formatZoomLabel(minZ)}..${CapabilityFormatters.formatZoomLabel(maxZ)}"
        } catch (t: Throwable) {
            statusText = "Bind-Fehler: ${t.message}"
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background),
        ) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )

            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(10.dp)
                    .background(
                        MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                        shape = MaterialTheme.shapes.small,
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )

            // Dynamic Zoom Pill
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                zoomStops.forEach { stop ->
                    FilterChip(
                        selected = kotlin.math.abs(currentZoom - stop) < 0.15f,
                        onClick = {
                            activeCamera?.cameraControl?.setZoomRatio(stop)
                            currentZoom = stop
                        },
                        label = { Text(CapabilityFormatters.formatZoomLabel(stop)) },
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Extension chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EXTENSION_OPTIONS.forEach { (label, mode) ->
                    val enabled = mode in availableModes
                    FilterChip(
                        selected = selectedExtension == mode,
                        enabled = enabled,
                        onClick = { selectedExtension = mode },
                        label = { Text(if (enabled) label else "$label (n/a)") },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (ultraHdrSupported) "Ultra HDR (JPEG_R)" else "Ultra HDR (nur Normal / falls unterstützt)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Switch(
                    checked = ultraHdrEnabled && ultraHdrSupported,
                    enabled = ultraHdrSupported,
                    onCheckedChange = { ultraHdrEnabled = it },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { useFront = !useFront },
                    modifier = Modifier.weight(0.4f),
                ) {
                    Text(if (useFront) "Rück" else "Selfie")
                }
                Button(
                    enabled = !capturing && activeImageCapture != null,
                    onClick = {
                        val capture = activeImageCapture ?: return@Button
                        capturing = true
                        val modeName = EXTENSION_OPTIONS.firstOrNull { it.second == selectedExtension }?.first ?: "Normal"
                        val hdrSuffix = if (ultraHdrSupported && ultraHdrEnabled) "_ULTRAHDR" else ""
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val fileName = "SPIKE_${if (useFront) "FRONT" else "BACK"}_${modeName.uppercase(Locale.US)}${hdrSuffix}_$stamp.jpg"
                        val contentValues = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/CameraSpike")
                        }
                        val outputOptions = ImageCapture.OutputFileOptions.Builder(
                            context.contentResolver,
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            contentValues,
                        ).build()
                        val startMs = SystemClock.elapsedRealtime()
                        capture.takePicture(
                            outputOptions,
                            context.mainExecutor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    val elapsed = SystemClock.elapsedRealtime() - startMs
                                    capturing = false
                                    val entry = "$fileName (${elapsed} ms, Zoom ${CapabilityFormatters.formatZoomLabel(currentZoom)})"
                                    statusText = "Gespeichert: $entry"
                                    onPhotoLogged(entry)
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    capturing = false
                                    val entry = "FEHLER $modeName$hdrSuffix: ${exception.message}"
                                    statusText = entry
                                    onPhotoLogged(entry)
                                }
                            },
                        )
                    },
                    modifier = Modifier.weight(0.6f),
                ) {
                    Text(if (capturing) "Speichere…" else "Testfoto speichern")
                }
            }
        }
    }
}
