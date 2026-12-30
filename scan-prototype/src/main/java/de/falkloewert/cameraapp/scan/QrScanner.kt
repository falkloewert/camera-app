package de.falkloewert.cameraapp.scan

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal Camera2 + ZXing QR code scanner for pairing with `room-companion`,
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
    val shownError = errorText ?: localError

    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) }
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
                Modifier.weight(1f).fillMaxWidth(),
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
                            localError = "Not a Room scan pairing QR code"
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
                enabled = !busy,
            )
            Button(
                onClick = {
                    val parsed = PairingUri.parse(linkText)
                    if (parsed != null) {
                        localError = null
                        onPair(parsed)
                    } else {
                        localError = "Invalid pairing link"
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
    var controller by remember { mutableStateOf<QrCameraController?>(null) }

    DisposableEffect(Unit) {
        onDispose { controller?.close() }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                val ctrl = QrCameraController(
                    context = ctx,
                    textureView = this,
                    isEnabled = { currentEnabled },
                    onDecoded = { code -> post { currentOnCode(code) } },
                )
                controller = ctrl
                surfaceTextureListener = ctrl
            }
        },
    )
}

private class QrCameraController(
    private val context: Context,
    private val textureView: TextureView,
    private val isEnabled: () -> Boolean,
    private val onDecoded: (String) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("qr-scan").apply { start() }
    private val handler = Handler(thread.looper)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private val closed = AtomicBoolean(false)
    private var lastDecodeMs = 0L
    private var yScratch = ByteArray(0)
    private val zxing = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        openCamera(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        close()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(st: SurfaceTexture) {
        if (closed.get()) return
        val manager = context.getSystemService(CameraManager::class.java)
        val backId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: return

        val analysisW = 640
        val analysisH = 480
        st.setDefaultBufferSize(analysisW, analysisH)
        val imgReader = ImageReader.newInstance(analysisW, analysisH, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (!closed.get() && isEnabled() && now - lastDecodeMs >= 200) {
                        lastDecodeMs = now
                        decodeQr(img)?.let(onDecoded)
                    }
                } finally {
                    img.close()
                }
            }, handler)
        }
        reader = imgReader

        runCatching {
            manager.openCamera(backId, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    if (closed.get()) {
                        dev.close()
                        return
                    }
                    camera = dev
                    val previewSurface = Surface(st)
                    val targets = listOf(previewSurface, imgReader.surface)
                    @Suppress("DEPRECATION")
                    dev.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (closed.get()) {
                                s.close()
                                return
                            }
                            session = s
                            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(previewSurface)
                                addTarget(imgReader.surface)
                            }.build()
                            runCatching { s.setRepeatingRequest(req, null, handler) }
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) = Unit
                    }, handler)
                }

                override fun onDisconnected(dev: CameraDevice) { dev.close() }
                override fun onError(dev: CameraDevice, error: Int) { dev.close() }
            }, handler)
        }
    }

    private fun decodeQr(img: android.media.Image): String? {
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
        val source = PlanarYUVLuminanceSource(yScratch, w, h, 0, 0, w, h, false)
        return runCatching { zxing.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }.getOrNull()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { reader?.close() }
        session = null
        camera = null
        reader = null
        thread.quitSafely()
    }
}
