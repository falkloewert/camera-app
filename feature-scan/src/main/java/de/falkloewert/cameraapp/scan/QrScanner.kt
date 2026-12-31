package de.falkloewert.cameraapp.scan

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Observer
import kotlinx.coroutines.*
import java.util.concurrent.Executors
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors

/**
 * Minimal CameraX + ZXing QR code scanner for pairing with `room-companion`,
 * paired with a full-URI paste fallback (`roomscan://pair?...`).
 */
@Composable
internal fun PairComputerScreen(
    hasCameraPermission: Boolean,
    busy: Boolean,
    errorText: String?,
    onPair: (PairingUri) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(enabled = !busy) { onClose() }
    var pasteMode by remember { mutableStateOf(!hasCameraPermission) }
    var linkText by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val invalidCode = stringResource(R.string.invalid_code)
    val shownError = errorText ?: localError

    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.scan_cancel)) }
            Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.titleMedium)
            TextButton(
                onClick = { pasteMode = !pasteMode; localError = null },
                enabled = !busy && hasCameraPermission,
            ) {
                Text(stringResource(if (pasteMode) R.string.pair_scan_qr else R.string.pair_paste_link))
            }
        }

        if (!pasteMode && hasCameraPermission) {
            Text(
                stringResource(R.string.pair_hint_qr),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Box(
                Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                QrCameraPreview(
                    enabled = !busy,
                    onCode = { raw ->
                        val parsed = PairingUri.parse(raw)
                        if (parsed != null) {
                            localError = null
                            onPair(parsed)
                        } else {
                            localError = invalidCode
                        }
                    },
                )
                Box(
                    Modifier.size(240.dp).border(2.dp, CameraChromeColors.levelerFocusSignal, RoundedCornerShape(16.dp)),
                )
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.pair_hint_paste),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = { linkText = it; localError = null },
                label = { Text(stringResource(R.string.pair_link_label)) },
                placeholder = { Text("roomscan://pair?...") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                enabled = !busy,
            )
            Button(
                onClick = {
                    val parsed = PairingUri.parse(linkText)
                    if (parsed != null) {
                        localError = null
                        onPair(parsed)
                    } else {
                        localError = invalidCode
                    }
                },
                enabled = !busy && linkText.isNotBlank(),
            ) {
                Text(stringResource(R.string.pair_connect))
            }
            Spacer(Modifier.weight(1f))
        }

        if (busy) {
            CircularProgressIndicator(Modifier.size(28.dp))
        }
        if (shownError != null) {
            Text(shownError, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun QrCameraPreview(enabled: Boolean, onCode: (String) -> Unit) {
    val currentOnCode by rememberUpdatedState(onCode)
    val currentEnabled by rememberUpdatedState(enabled)
    var failed by remember { mutableStateOf(false) }
    ScanPreview(onFailure = { failed = true }, onCode = { if (currentEnabled) currentOnCode(it) })
    if (failed) Text(stringResource(R.string.failed))
}

/** The QR reader shares the preview binding and has no independent Camera2 device. */
@Composable
internal fun ScanPreview(onReady: (Boolean) -> Unit = {}, onFailure: () -> Unit, onCode: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val ready by rememberUpdatedState(onReady)
    val code by rememberUpdatedState(onCode)
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
    DisposableEffect(view, owner) {
        val observer = Observer<PreviewView.StreamState> { ready(it == PreviewView.StreamState.STREAMING) }
        view.previewStreamState.observe(owner, observer)
        onDispose {
            view.previewStreamState.removeObserver(observer)
            ready(false)
        }
    }
    LaunchedEffect(view, owner) {
        val executor = if (code != null) Executors.newSingleThreadExecutor() else null
        try {
            val provider = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
            val analysis = executor?.let {
                val reader = QrReader()
                ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().apply {
                    setAnalyzer(it) { image ->
                        try {
                            reader.decodeQr(image)?.let { text -> launch(Dispatchers.Main) { code?.invoke(text) } }
                        } finally {
                            image.close()
                        }
                    }
                }
            }
            val cases = listOfNotNull(preview, analysis).toTypedArray()
            try {
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, *cases)
                awaitCancellation()
            } finally {
                provider.unbind(*cases)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure()
        } finally {
            executor?.shutdown()
        }
    }
}

private class QrReader {
    private var yScratch = ByteArray(0)
    private val zxing = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true,
            ),
        )
    }

    fun decodeQr(img: ImageProxy): String? {
        val plane = img.planes[0]
        val w = img.width
        val h = img.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buf = plane.buffer
        val needed = w * h
        if (yScratch.size < needed) yScratch = ByteArray(needed)
        if (pixelStride == 1 && rowStride == w) {
            buf.duplicate().apply { rewind() }.get(yScratch, 0, needed)
        } else {
            var dst = 0
            for (y in 0 until h) {
                val base = y * rowStride
                for (x in 0 until w) yScratch[dst++] = buf.get(base + x * pixelStride)
            }
        }
        // Try center square crop first (ignores surrounding monitor glare/clutter), then full frame.
        val side = (minOf(w, h) * 0.78f).toInt().coerceAtLeast(1)
        val left = (w - side) / 2
        val top = (h - side) / 2
        val center = PlanarYUVLuminanceSource(yScratch, w, h, left, top, side, side, false)
        runCatching { return zxing.decodeWithState(BinaryBitmap(HybridBinarizer(center))).text }
        val full = PlanarYUVLuminanceSource(yScratch, w, h, 0, 0, w, h, false)
        return runCatching { zxing.decodeWithState(BinaryBitmap(HybridBinarizer(full))).text }.getOrNull()
    }

}
