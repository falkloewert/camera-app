package de.falkloewert.cameraapp.core.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.media.turnedClockwise
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "AstroSession"

/** Largest frame edge of the astro stack: CPU/heap friendly (1920 x 1440 = 2.8 MP), see PR #224. */
private const val ASTRO_MAX_EDGE = 1920

/** Preview image edge shown on the phone while the stack grows. */
private const val ASTRO_PREVIEW_EDGE = 480

/** Progress ticker while exposing, so timer and ring run smoothly between frames. */
private const val ASTRO_TICK_MS = 250L

/**
 * Own Camera2 session for the astro mode (#224): captures repeated YUV_420_888 frames with manual exposure
 * (AE off, fixed ISO/exposure, AF off and focus at infinity), stacks them as a running mean and reports the latest
 * downscaled stack as preview. The first auto-exposed frames measure the rest light and pick the plan; the plan's
 * total duration (at most 4 min) ends the capture automatically. A manual stop first discards the last 1.5 s
 * (phone being picked up). Saving happens off the main thread; callbacks arrive on [mainExecutor].
 */
internal class AstroCameraSession(
    private val context: Context,
    private val cameraId: String,
    private val lensFacing: LensFacing,
    private val targetRotation: Int,
    private val aspect: PhotoAspect,
    private val subfolder: String? = null,
    private val mainExecutor: Executor,
    private val save: (frame: AstroYuv, clockwiseDegrees: Int) -> String,
    private val shakeWarning: (manualStop: Boolean, elapsedMs: Long) -> Boolean,
    private val onProgress: (elapsedMs: Long, totalMs: Long, framesDone: Int, preview: Bitmap?, saving: Boolean) -> Unit,
    private val onFinished: (CameraResult) -> Unit,
) {
    private val cameraThread = HandlerThread("AstroCamera").also { it.start() }
    private val frameThread = HandlerThread("AstroFrames").also { it.start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val frameHandler = Handler(frameThread.looper)
    private val processing = Executors.newSingleThreadExecutor { r -> Thread(r, "AstroStacker") }

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val released = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val saving = AtomicBoolean(false)

    private val lock = Any()
    private var imageReader: ImageReader? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var stacker: AstroStacker? = null

    @Volatile
    private var plan: AstroPlan? = null

    @Volatile
    private var startedAtMs = 0L

    @Volatile
    private var manualRequestStartNs = 0L

    @Volatile
    private var framesDone = 0

    @Volatile
    private var autoExposureNs = 0L

    @Volatile
    private var autoIso = 0

    @Volatile
    private var autoConverged = false

    @Volatile
    private var autoResult: TotalCaptureResult? = null

    private val autoStartedAtMs = SystemClock.elapsedRealtime()
    private var autoFrames = 0

    private var sensorOrientation = 0
    private var rotationDegrees = 0
    private var maxExposureNs = 1_000_000_000L
    private var sensitivityRange = 100..3200
    private var size = Size(1280, 960)

    /** Elapsed ms of the running exposure, 0 before the plan is set. */
    fun elapsedMs(): Long = if (startedAtMs == 0L) 0L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

    fun hasFrames(): Boolean = synchronized(lock) { (stacker?.count ?: 0) > 0 }

    /** The exposure is over and its result on the way; [cancel] no longer stops it. */
    val isSaving: Boolean get() = saving.get()

    fun start() {
        cameraHandler.post {
            if (cancelled.get() || released.get()) return@post
            try {
                val chars = cameraManager.getCameraCharacteristics(cameraId)
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                rotationDegrees = astroRotationDegrees(sensorOrientation, lensFacing, targetRotation)
                maxExposureNs = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.upper ?: 1_000_000_000L
                sensitivityRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    ?.let { it.lower..it.upper } ?: (100..3200)
                size = chooseSize(chars)
                Log.i(TAG, "Astro session $cameraId ${size.width}x${size.height} maxExposure=${maxExposureNs}ns iso=$sensitivityRange")
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
                imageReader = reader
                synchronized(lock) { stacker = AstroStacker(size.width, size.height) }
                reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, frameHandler)
                openCamera()
            } catch (t: Throwable) {
                Log.w(TAG, "Astro start failed", t)
                fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (cancelled.get() || released.get()) return
        val manager = cameraManager ?: return fail(CameraErrorCode.CAPTURE_FAILED, "no camera manager")
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (cancelled.get() || released.get()) {
                        runCatching { camera.close() }
                        return
                    }
                    cameraDevice = camera
                    createSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (!cancelled.get() && !saving.get()) fail(CameraErrorCode.CAPTURE_FAILED, "astro camera disconnected")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (!cancelled.get() && !saving.get()) fail(CameraErrorCode.CAPTURE_FAILED, "astro camera error $error")
                }
            }, cameraHandler)
        } catch (t: Throwable) {
            fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
        }
    }

    private fun createSession(camera: CameraDevice) {
        val reader = imageReader ?: return fail(CameraErrorCode.CAPTURE_FAILED, "no reader")
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(reader.surface)),
            Executor { it.run() },
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cancelled.get() || released.get()) {
                        runCatching { session.close() }
                        return
                    }
                    captureSession = session
                    startAutoPreview(session, camera, reader.surface)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    fail(CameraErrorCode.CAPTURE_FAILED, "astro session config failed")
                }
            },
        )
        try {
            camera.createCaptureSession(config)
        } catch (t: Throwable) {
            fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
        }
    }

    private fun startAutoPreview(session: CameraCaptureSession, camera: CameraDevice, surface: Surface) {
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }.build()
            session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                    if (exposure > 0L && iso > 0) {
                        autoExposureNs = exposure
                        autoIso = iso
                        autoConverged = result.get(CaptureResult.CONTROL_AE_STATE) == CaptureResult.CONTROL_AE_STATE_CONVERGED
                        autoResult = result
                    }
                }
            }, cameraHandler)
        } catch (t: Throwable) {
            fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (cancelled.get() || released.get()) return
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        try {
            val currentPlan = plan
            if (currentPlan == null) {
                measureAutoFrame(image)
                return
            }
            // Frames of the auto phase still in the queue (or finishing after the switch) are not stacked.
            if (manualRequestStartNs == 0L || image.timestamp < manualRequestStartNs) return
            if (saving.get() || cancelled.get()) return
            val frame = copyYuv(image)
            val elapsed = elapsedMs()
            processing.execute { processFrame(frame, elapsed) }
        } catch (t: Throwable) {
            Log.w(TAG, "Astro frame failed", t)
        } finally {
            image.close()
        }
    }

    private fun measureAutoFrame(image: Image) {
        autoFrames++
        val result = autoResult
        val now = SystemClock.elapsedRealtime()
        if (result == null) return
        val waited = now - autoStartedAtMs
        if (autoFrames < 3 || !(autoConverged || waited >= 1_200L)) {
            if (waited < 2_000L) return
        }
        val yPlane = image.planes[0]
        val luma = meanLumaPlane(yPlane, image.width, image.height)
        val next = planAstro(luma, autoExposureNs, autoIso, maxExposureNs, sensitivityRange)
        plan = next
        startedAtMs = SystemClock.elapsedRealtime()
        Log.i(TAG, "Astro plan: luma=$luma total=${next.totalMs}ms frame=${next.frameExposureNs}ns iso=${next.iso} interval=${next.frameIntervalMs}ms frames=${next.frameCount}")
        emitProgress(0L, next.totalMs, 0, null, false)
        cameraHandler.post { startManualRepeating(next) }
    }

    private fun startManualRepeating(plan: AstroPlan) {
        val session = captureSession ?: return
        val camera = cameraDevice ?: return
        val reader = imageReader ?: return
        if (cancelled.get() || saving.get()) return
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.frameExposureNs)
                set(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
                set(CaptureRequest.SENSOR_FRAME_DURATION, max(plan.frameExposureNs, plan.frameIntervalMs * 1_000_000L))
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }.build()
            manualRequestStartNs = SystemClock.elapsedRealtimeNanos()
            session.setRepeatingRequest(request, null, cameraHandler)
            cameraHandler.postDelayed(tick, ASTRO_TICK_MS)
        } catch (t: Throwable) {
            fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (cancelled.get() || released.get() || saving.get()) return
            val current = plan ?: return
            val elapsed = elapsedMs()
            if (elapsed >= current.totalMs) {
                requestStop(manual = false)
            } else {
                emitProgress(elapsed, current.totalMs, framesDone, null, false)
                cameraHandler.postDelayed(this, ASTRO_TICK_MS)
            }
        }
    }

    private fun processFrame(frame: AstroYuv, elapsedMs: Long) {
        if (cancelled.get() || released.get() || saving.get()) return
        var preview: Bitmap? = null
        var count: Int
        synchronized(lock) {
            if (saving.get() || cancelled.get()) return
            val stack = stacker ?: return
            count = stack.add(frame, elapsedMs)
            framesDone = count
            preview = runCatching { previewBitmap(liftAstroExposure(stack.average()), ASTRO_PREVIEW_EDGE, rotationDegrees) }.getOrNull()
        }
        emitProgress(elapsedMs(), plan?.totalMs ?: 0L, count, preview, false)
    }

    /** Stops the exposure; a manual stop discards the last buffer window before saving. */
    fun stop(manual: Boolean) {
        if (cancelled.get() || released.get()) return
        requestStop(manual)
    }

    private fun requestStop(manual: Boolean) {
        val current = plan ?: return
        if (!saving.compareAndSet(false, true)) return
        val stopElapsed = if (manual) elapsedMs() else current.totalMs
        emitProgress(stopElapsed, current.totalMs, framesDone, null, true)
        cameraHandler.post { closeCamera() }
        processing.execute {
            try {
                val discarded = if (manual) synchronized(lock) { stacker?.discardRecent(stopElapsed, ASTRO_STOP_BUFFER_MS) ?: 0 } else 0
                val count = synchronized(lock) { stacker?.count ?: 0 }
                Log.i(TAG, "Astro stopping: manual=$manual elapsed=${stopElapsed}ms discarded=$discarded frames=$count")
                if (count <= 0) {
                    finish(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "no astro frames")))
                    return@execute
                }
                val average = synchronized(lock) { stacker?.average() } ?: return@execute
                val uri = save(liftAstroExposure(average), rotationDegrees)
                val warning = shakeWarning(manual, stopElapsed)
                Log.i(TAG, "Astro saved $uri shakeWarning=$warning")
                finish(CameraResult.Saved(uri, CaptureMode.PHOTO, subfolder = subfolder, shakeWarning = warning))
            } catch (t: Throwable) {
                Log.w(TAG, "Astro save failed", t)
                finish(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")))
            } finally {
                cleanup()
            }
        }
    }

    /** Discards the exposure entirely (X before the first frame, lifecycle stop); no result is reported. */
    fun cancel() {
        if (saving.get() || finished.get()) return
        if (!cancelled.compareAndSet(false, true)) return
        synchronized(lock) {
            stacker = null
        }
        cameraHandler.post { closeCamera() }
        processing.shutdownNow()
        cameraHandler.postDelayed({
            quitThreads()
        }, 150L)
    }

    private fun fail(code: CameraErrorCode, message: String) {
        if (cancelled.get() || saving.getAndSet(true)) return
        Log.w(TAG, "Astro failed: $message")
        cameraHandler.post { closeCamera() }
        finish(CameraResult.Failed(CameraError(code, message)))
        cleanup()
    }

    private fun finish(result: CameraResult) {
        if (!finished.compareAndSet(false, true)) return
        mainExecutor.execute {
            if (!cancelled.get()) onFinished(result)
        }
    }

    private fun emitProgress(elapsedMs: Long, totalMs: Long, frames: Int, preview: Bitmap?, saving: Boolean) {
        if (finished.get() || cancelled.get()) return
        mainExecutor.execute {
            if (!finished.get() && !cancelled.get()) onProgress(elapsedMs, totalMs, frames, preview, saving)
        }
    }

    private fun closeCamera() {
        val session = captureSession
        captureSession = null
        runCatching { session?.close() }
        val camera = cameraDevice
        cameraDevice = null
        runCatching { camera?.close() }
        val reader = imageReader
        imageReader = null
        runCatching { reader?.close() }
    }

    private fun cleanup() {
        released.set(true)
        closeCamera()
        processing.shutdown()
        quitThreads()
    }

    private fun quitThreads() {
        cameraThread.quitSafely()
        frameThread.quitSafely()
    }

    private fun chooseSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val targetAspect = if (aspect == PhotoAspect.RATIO_4_3) 4f / 3f else 16f / 9f
        val even = sizes.filter { it.width % 2 == 0 && it.height % 2 == 0 }
        val small = even.filter { max(it.width, it.height) <= ASTRO_MAX_EDGE }
        val matching = small.filter { abs(it.width.toFloat() / it.height - targetAspect) < 0.06f }
        val pool = matching.ifEmpty { small }.ifEmpty { even }.ifEmpty { listOf(Size(1280, 960)) }
        return pool.maxByOrNull { it.width.toLong() * it.height } ?: Size(1280, 960)
    }

    private fun copyYuv(image: Image): AstroYuv {
        val w = image.width
        val h = image.height
        val planes = image.planes
        val y = ByteArray(w * h)
        copyPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride, y, w, h)
        val cw = w / 2
        val ch = h / 2
        val u = ByteArray(cw * ch)
        val v = ByteArray(cw * ch)
        copyPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride, u, cw, ch)
        copyPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride, v, cw, ch)
        return AstroYuv(w, h, y, u, v)
    }

    private fun copyPlane(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, out: ByteArray, width: Int, height: Int) {
        val base = buffer.position()
        for (row in 0 until height) {
            val rowStart = base + row * rowStride
            if (pixelStride == 1) {
                val dup = buffer.duplicate()
                dup.position(rowStart)
                dup.get(out, row * width, width)
            } else {
                var index = rowStart
                for (col in 0 until width) {
                    out[row * width + col] = buffer.get(index)
                    index += pixelStride
                }
            }
        }
    }
}

/** Mean luminance of a Y plane with row/pixel stride. */
private fun meanLumaPlane(plane: android.media.Image.Plane, width: Int, height: Int): Float {
    val buffer = plane.buffer
    val base = buffer.position()
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    var sum = 0L
    for (row in 0 until height) {
        val rowStart = base + row * rowStride
        if (pixelStride == 1) {
            for (col in 0 until width) sum += buffer.get(rowStart + col).toInt() and 0xFF
        } else {
            var index = rowStart
            for (col in 0 until width) {
                sum += buffer.get(index).toInt() and 0xFF
                index += pixelStride
            }
        }
    }
    val n = width * height
    return if (n > 0) sum.toFloat() / n else 0f
}

/** Downscaled RGB preview from a stacked YUV frame (nearest sampling), turned upright by [rotationDegrees]. */
internal fun previewBitmap(frame: AstroYuv, maxEdge: Int, rotationDegrees: Int = 0): Bitmap {
    val scale = max(frame.width, frame.height).toFloat() / maxEdge
    val pw = max(1, (frame.width / scale).roundToInt())
    val ph = max(1, (frame.height / scale).roundToInt())
    val pixels = IntArray(pw * ph)
    val cw = frame.width / 2
    for (y in 0 until ph) {
        val sy = min(frame.height - 1, y * frame.height / ph)
        val cy = min(frame.height / 2 - 1, sy / 2)
        for (x in 0 until pw) {
            val sx = min(frame.width - 1, x * frame.width / pw)
            val cx = min(frame.width / 2 - 1, sx / 2)
            val yy = (frame.y[sy * frame.width + sx].toInt() and 0xFF).toFloat()
            val uu = (frame.u[cy * cw + cx].toInt() and 0xFF) - 128f
            val vv = (frame.v[cy * cw + cx].toInt() and 0xFF) - 128f
            val r = (yy + 1.402f * vv).roundToInt().coerceIn(0, 255)
            val g = (yy - 0.344136f * uu - 0.714136f * vv).roundToInt().coerceIn(0, 255)
            val b = (yy + 1.772f * uu).roundToInt().coerceIn(0, 255)
            pixels[y * pw + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    val raw = Bitmap.createBitmap(pixels, pw, ph, Bitmap.Config.ARGB_8888)
    val turned = raw.turnedClockwise(rotationDegrees)
    if (turned !== raw) raw.recycle()
    return turned
}

/** Clockwise rotation that turns the sensor's landscape frame upright for [targetRotation]. */
internal fun astroRotationDegrees(sensorOrientation: Int, lensFacing: LensFacing, targetRotation: Int): Int {
    val device = when (targetRotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
    return if (lensFacing == LensFacing.FRONT) {
        (sensorOrientation + device) % 360
    } else {
        (sensorOrientation - device + 360) % 360
    }
}
