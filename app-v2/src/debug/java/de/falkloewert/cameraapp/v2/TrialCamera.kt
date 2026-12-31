package de.falkloewert.cameraapp.v2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as Result
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime as now
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Single owner per pair of live textures. Camera callbacks and UI commands are serialized on main. */
@RequiresApi(34)
internal class TrialCamera(private val context: Context, private val spec: TrialCameraSpec) {
    var zoom by mutableStateOf(TrialZoom())
        private set
    var live by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var operational by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableIntStateOf(R.string.zoom_trial_opening)
        private set
    var overviewError by mutableIntStateOf(0)
        private set
    var taps by mutableIntStateOf(0)
        private set
    var saves by mutableIntStateOf(0)
        private set
    var dropped by mutableIntStateOf(0)
        private set
    var errors by mutableIntStateOf(0)
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
    private val power = checkNotNull(context.getSystemService(PowerManager::class.java))
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private lateinit var big: Surface
    private lateinit var small: Surface
    private var closed = false
    private var leaving = false
    private var opening = false
    private var awaitingImage = false
    private var focusPoint: Pair<Float, Float>? = null
    private var generation = 0
    private var exposure = ExposureWindow()
    private var checkAfter = 0L
    private var lastReady = 0L
    private var lastCorner = 0L
    private var cornerPrimed = false
    private var lastMain = 0L
    private var problem = 0
    private var lastPreview: TotalCaptureResult? = null
    private var shotPressed = 0L
    private var shotStarted = 0L

    private fun guarded(block: () -> Unit) {
        if (closed) return
        try {
            block()
        } catch (e: Exception) {
            errors++
            Log.w("ZoomTrial", "Camera command failed", e)
            fail()
        }
    }

    private val thermal = PowerManager.OnThermalStatusChangedListener { status ->
        if (status >= PowerManager.THERMAL_STATUS_LIGHT) stopOverview(R.string.zoom_trial_warm)
    }

    private val available = object : CameraManager.AvailabilityCallback() {
        @SuppressLint("MissingPermission") // Entered from the bound back camera. Revocation is handled by guarded.
        override fun onCameraAvailable(id: String) {
            if (id != spec.id || opening || closed) return
            opening = true
            guarded {
                manager.unregisterAvailabilityCallback(this)
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (closed) return camera.close()
                        device = camera
                        guarded { configure(camera) }
                    }
                    override fun onDisconnected(camera: CameraDevice) = unavailable(camera)
                    override fun onError(camera: CameraDevice, error: Int) = unavailable(camera)
                    private fun unavailable(camera: CameraDevice) {
                        camera.close()
                        fail()
                    }
                }, handler)
            }
        }
    }

    fun start(main: SurfaceTexture, corner: SurfaceTexture) = guarded {
        if (::big.isInitialized) return@guarded
        fun surface(texture: SurfaceTexture, size: Size): Surface {
            texture.setDefaultBufferSize(size.width, size.height)
            return Surface(texture)
        }
        big = surface(main, spec.main)
        small = surface(corner, spec.corner)
        power.addThermalStatusListener(context.mainExecutor, thermal)
        thermal.onThermalStatusChanged(power.currentThermalStatus)
        // CameraX may still be releasing the device after leaving the ordinary viewfinder.
        manager.registerAvailabilityCallback(available, handler)
        handler.postDelayed({ if (session == null) fail() }, 6000)
    }

    private fun configure(camera: CameraDevice) {
        val jpeg = ImageReader.newInstance(spec.photo.width, spec.photo.height, ImageFormat.JPEG_R, 2)
        reader = jpeg
        jpeg.setOnImageAvailableListener({ source ->
            guarded {
                source.acquireNextImage()?.use { image ->
                    if (awaitingImage) {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        save(bytes)
                    }
                }
                if (leaving) release()
            }
        }, handler)
        val outputs = listOf(big, small, jpeg.surface).map { OutputConfiguration(it) }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigureFailed(s: CameraCaptureSession) = fail()
            override fun onConfigured(s: CameraCaptureSession) {
                if (closed) return s.close()
                session = s
                lastMain = now()
                lastCorner = lastMain
                repeatPreview()
                operational = true
                Log.i("ZoomTrial", "session ready zoom=${zoom.ratio}")
                watch()
            }
        }
        camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, context.mainExecutor, callback))
    }

    fun cornerUpdated() {
        if (closed || !zoom.overview || leaving || !cornerPrimed) return
        lastCorner = now()
        live = true
    }

    private fun watch() {
        if (closed || leaving) return
        val time = now()
        if (time - lastMain > 3500 && !busy) return fail()
        if (time - lastReady > 300) ready = false
        if (zoom.overview && time - lastCorner > (if (live) 500 else 2000)) stopOverview(R.string.zoom_trial_stalled)
        handler.postDelayed(::watch, 100)
    }

    private fun stopOverview(reason: Int) {
        if (zoom.stopped || closed || leaving) return
        Log.i("ZoomTrial", "stop overview reason=$reason busy=$busy awaiting=$awaitingImage heat=${power.currentThermalStatus}")
        overviewError = reason
        live = false
        zoom = zoom.stopOverview()
        repeatPreview()
    }

    fun changeZoom(value: Float) {
        if (busy || closed || leaving) return
        val next = zoom.at(value)
        if (zoom == next) return
        if (!next.overview) {
            live = false
            cornerPrimed = false
        }
        if (!zoom.overview && next.overview) lastCorner = now()
        zoom = next
        focusPoint = null
        repeatPreview()
    }

    fun focus(x: Float, y: Float) {
        if (busy || closed || leaving || session == null) return
        focusPoint = sensorPoint(x, y, spec.orientation)
        problem = 0
        repeatPreview()
        guarded {
            val trigger = request(big, zoom.ratio).apply { set(Q.CONTROL_AF_TRIGGER, Q.CONTROL_AF_TRIGGER_START) }
            session?.capture(trigger.build(), null, handler)
        }
        val point = focusPoint
        handler.postDelayed({
            if (!leaving && focusPoint === point && !busy) {
                focusPoint = null
                repeatPreview()
            }
        }, 3500)
    }

    private fun request(target: Surface, ratio: Float, still: Boolean = false): Q.Builder {
        val template = if (still) CameraDevice.TEMPLATE_STILL_CAPTURE else CameraDevice.TEMPLATE_PREVIEW
        return checkNotNull(device).createCaptureRequest(template).apply {
            addTarget(target)
            set(Q.CONTROL_ZOOM_RATIO, ratio)
            val point = focusPoint
            set(Q.CONTROL_AF_MODE, if (point == null) Q.CONTROL_AF_MODE_CONTINUOUS_PICTURE else Q.CONTROL_AF_MODE_AUTO)
            if (point != null) {
                val area = spec.sensor
                val span = area.height() / 8
                fun start(length: Int, fraction: Float) =
                    (length * (.5f + (fraction - .5f) * ratio / zoom.ratio) - span / 2).toInt().coerceIn(0, length - span)
                val region = MeteringRectangle(area.left + start(area.width(), point.first),
                    area.top + start(area.height(), point.second), span, span, MeteringRectangle.METERING_WEIGHT_MAX)
                set(Q.CONTROL_AF_REGIONS, arrayOf(region))
            }
        }
    }

    private fun repeatPreview() = guarded {
        val s = session ?: return@guarded
        val token = ++generation
        exposure = ExposureWindow()
        checkAfter = now() + 1800
        ready = false
        val main = request(big, zoom.ratio).apply { setTag(token) }.build()
        if (zoom.overview) {
            val overview = request(small, OVERVIEW_RATIO).apply { setTag(-token) }.build()
            s.setRepeatingBurst(listOf(main, main, main, overview), preview, handler)
        } else {
            s.setRepeatingRequest(main, preview, handler)
        }
    }

    private fun Result.focused(): Boolean = when (get(Result.CONTROL_AF_STATE)) {
        Result.CONTROL_AF_STATE_PASSIVE_FOCUSED, Result.CONTROL_AF_STATE_FOCUSED_LOCKED -> true
        else -> false
    }

    private val preview = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: Q, result: TotalCaptureResult) {
            if (closed || leaving) return
            // A fully transparent TextureView may not draw until its parent becomes visible.
            // Only prime it from a new wide result. Subsequent heartbeats must come from the texture.
            if (request.tag == -generation && !cornerPrimed && zoom.overview) {
                cornerPrimed = true
                lastCorner = now()
                live = true
            }
            if (request.tag != generation) return
            lastMain = now()
            lastPreview = result
            val ns = result[Result.SENSOR_EXPOSURE_TIME]
            val iso = result[Result.SENSOR_SENSITIVITY]
            val settled = exposure.settled(lastMain, ns, iso)
            val ae = result[Result.CONTROL_AE_STATE]
            val exposed = when (ae) {
                Result.CONTROL_AE_STATE_CONVERGED, Result.CONTROL_AE_STATE_FLASH_REQUIRED -> true
                Result.CONTROL_AE_STATE_SEARCHING -> settled
                else -> false
            }
            ready = readyForPhoto(zoom.ratio, result[Result.CONTROL_ZOOM_RATIO], result.focused(), exposed, 0)
            if (ready) lastReady = lastMain
            if (lastMain >= checkAfter) {
                checkAfter = Long.MAX_VALUE
                Log.d("ZoomTrial", "zoom=${result[Result.CONTROL_ZOOM_RATIO]} focus=${result[Result.CONTROL_AF_STATE]} " +
                    "ae=$ae steady=$settled time=$ns iso=$iso ready=$ready")
            }
            message = if (problem != 0) problem else 0
        }
    }

    fun shoot(rotation: Int) = guarded {
        taps++
        val s = session
        if (closed || leaving || s == null || !operational) {
            dropped++
            Log.i("ZoomTrial", "shot #$taps dropped: not operational session=${s != null} operational=$operational closed=$closed leaving=$leaving")
            return@guarded
        }
        if (busy || awaitingImage) {
            dropped++
            Log.i("ZoomTrial", "shot #$taps dropped: busy busy=$busy awaiting=$awaitingImage")
            return@guarded
        }
        problem = 0
        busy = true
        awaitingImage = true
        shotPressed = now()
        shotStarted = 0
        val preview = lastPreview
        Log.i("ZoomTrial", "shot #$taps accepted zoom=${zoom.ratio} ready=$ready age=${now() - lastReady} " +
            "af=${preview?.get(Result.CONTROL_AF_STATE)} ae=${preview?.get(Result.CONTROL_AE_STATE)} " +
            "iso=${preview?.get(Result.SENSOR_SENSITIVITY)} ns=${preview?.get(Result.SENSOR_EXPOSURE_TIME)}")
        val photo = request(checkNotNull(reader).surface, zoom.ratio, still = true).apply {
            set(Q.JPEG_QUALITY, 100.toByte())
            set(Q.JPEG_ORIENTATION, (spec.orientation - rotation + 360) % 360)
        }.build()
        s.capture(photo, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, result: TotalCaptureResult) {
                Log.i("ZoomTrial", "shot #$taps completed after ${now() - shotPressed} ms " +
                    "start=${if (shotStarted > 0) shotStarted - shotPressed else -1} " +
                    "zoom=${result[Result.CONTROL_ZOOM_RATIO]} af=${result[Result.CONTROL_AF_STATE]} ae=${result[Result.CONTROL_AE_STATE]}")
                if (!result.focused()) problem = R.string.zoom_trial_focus_warning
            }
            override fun onCaptureStarted(s: CameraCaptureSession, q: Q, timestamp: Long, frameNumber: Long) {
                shotStarted = now()
                Log.i("ZoomTrial", "shot #$taps started after ${shotStarted - shotPressed} ms")
            }
            override fun onCaptureFailed(s: CameraCaptureSession, q: Q, failure: CaptureFailure) {
                if (!failure.wasImageCaptured()) {
                    errors++
                    Log.i("ZoomTrial", "shot #$taps failed reason=${failure.reason} wasImageCaptured=false")
                    fail(R.string.zoom_trial_shot_error)
                } else {
                    Log.i("ZoomTrial", "shot #$taps failed reason=${failure.reason} wasImageCaptured=true")
                }
            }
        }, handler)
        handler.postDelayed(timeout, 6000)
    }

    private val timeout = Runnable {
        if (awaitingImage) {
            errors++
            Log.i("ZoomTrial", "shot #$taps timeout taps=$taps saves=$saves drops=$dropped errors=$errors")
            fail(R.string.zoom_trial_shot_error)
        }
    }

    private fun save(bytes: ByteArray) {
        awaitingImage = false
        handler.removeCallbacks(timeout)
        val shot = taps
        val pressed = shotPressed
        // Outlive the screen when the phone is locked during a write.
        CoroutineScope(Dispatchers.Main).launch {
            val saved = withContext(Dispatchers.IO) { runCatching { context.saveTrialPhoto(bytes) } }
            if (saved.isFailure) {
                errors++
                problem = R.string.zoom_trial_save_error
                Log.i("ZoomTrial", "shot #$shot save failed: ${saved.exceptionOrNull()} taps=$taps saves=$saves drops=$dropped errors=$errors")
                android.widget.Toast.makeText(context, problem, android.widget.Toast.LENGTH_LONG).show()
            } else {
                saves++
                Log.i("ZoomTrial", "shot #$shot saved after ${now() - pressed} ms bytes=${bytes.size} taps=$taps saves=$saves drops=$dropped errors=$errors")
            }
            busy = false
            if (focusPoint != null && !leaving) {
                focusPoint = null
                repeatPreview()
            }
        }
    }

    fun close() {
        leaving = true
        if (awaitingImage && !closed) guarded { session?.stopRepeating() } else release()
    }

    private fun fail(reason: Int = R.string.zoom_trial_unavailable) {
        if (closed) return
        Log.i("ZoomTrial", "camera fail reason=$reason taps=$taps saves=$saves drops=$dropped errors=$errors")
        message = reason
        busy = false
        awaitingImage = false
        release()
    }

    private fun release() {
        if (closed) return
        closed = true
        operational = false
        ready = false
        live = false
        handler.removeCallbacks(timeout)
        runCatching { manager.unregisterAvailabilityCallback(available) }
        runCatching { power.removeThermalStatusListener(thermal) }
        session?.close()
        device?.close()
        reader?.close()
        if (::big.isInitialized) big.release()
        if (::small.isInitialized) small.release()
    }
}
