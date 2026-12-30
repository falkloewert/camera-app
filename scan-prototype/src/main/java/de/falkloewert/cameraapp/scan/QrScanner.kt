package de.falkloewert.cameraapp.scan

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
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
import androidx.compose.ui.draw.clipToBounds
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
import kotlin.math.abs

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
    private var bufferSize = Size(1280, 720)
    private var sensorOrientation = 90
    private val zxing = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true,
            ),
        )
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        openCamera(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        applyPreviewTransform(width, height)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        close()
        return true
    }

    private fun pickSize(sizes: Array<Size>?): Size {
        if (sizes.isNullOrEmpty()) return Size(1280, 720)
        // Prefer ~1280px wide (sharp QR modules without stalling CPU decoding).
        val good = sizes.filter { it.width in 960..1920 && it.height in 720..1200 }
        return good.minByOrNull { abs(it.width - 1280) + abs(it.height - 960) }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height }
            ?: sizes.first()
    }

    /** Undistorted center-crop transform from camera buffer into portrait/landscape TextureView. */
    private fun applyPreviewTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        val displayRot = when (textureView.display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val swapped = (sensorOrientation - displayRot + 360) % 180 == 90
        val contentW = (if (swapped) bufferSize.height else bufferSize.width).toFloat()
        val contentH = (if (swapped) bufferSize.width else bufferSize.height).toFloat()
        val vw = viewW.toFloat()
        val vh = viewH.toFloat()
        val scale = maxOf(vw / contentW, vh / contentH)
        val sx = (contentW * scale) / vw
        val sy = (contentH * scale) / vh
        val matrix = Matrix().apply {
            setScale(sx, sy, vw / 2f, vh / 2f)
            if (displayRot != 0) {
                postRotate(-displayRot.toFloat(), vw / 2f, vh / 2f)
            }
        }
        textureView.post { textureView.setTransform(matrix) }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(st: SurfaceTexture, viewW: Int, viewH: Int) {
        if (closed.get()) return
        val manager = context.getSystemService(CameraManager::class.java)
        val backId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: return

        val chars = manager.getCameraCharacteristics(backId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        bufferSize = pickSize(map?.getOutputSizes(ImageFormat.YUV_420_888))
        st.setDefaultBufferSize(bufferSize.width, bufferSize.height)
        applyPreviewTransform(viewW, viewH)

        val imgReader = ImageReader.newInstance(
            bufferSize.width, bufferSize.height, ImageFormat.YUV_420_888, 2,
        ).apply {
            setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (!closed.get() && isEnabled() && now - lastDecodeMs >= 150) {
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
                                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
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
        // Try center square crop first (ignores surrounding monitor glare/clutter), then full frame.
        val side = (minOf(w, h) * 0.78f).toInt().coerceAtLeast(1)
        val left = (w - side) / 2
        val top = (h - side) / 2
        val center = PlanarYUVLuminanceSource(yScratch, w, h, left, top, side, side, false)
        runCatching { return zxing.decodeWithState(BinaryBitmap(HybridBinarizer(center))).text }
        val full = PlanarYUVLuminanceSource(yScratch, w, h, 0, 0, w, h, false)
        return runCatching { zxing.decodeWithState(BinaryBitmap(HybridBinarizer(full))).text }.getOrNull()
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
