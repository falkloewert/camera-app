package de.falkloewert.cameraapp.core.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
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
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "AstroSession"

/** Measured values only. Exposure time describes a single contributing frame, not elapsed wall time. */
internal data class StackMetadata(
    val started: Instant,
    val frames: Int,
    val elapsedMs: Long,
    val exposureNs: Long?,
    val iso: Int?,
)

/** Preview image edge shown on the phone while the stack grows. */
private const val ASTRO_PREVIEW_EDGE = 480

/** Shortest time between two previews of a long exposure: smooth to the eye, yet cheap in daylight. */
private const val TRAIL_PREVIEW_MS = 100L

/** Copied frames that may wait for the worker, so a preview or a busy core costs no part of a trail. */
private const val TRAIL_QUEUE = 4

/** Progress ticker while exposing, so timer and ring run smoothly between frames. */
private const val ASTRO_TICK_MS = 250L

/**
 * Shared Camera2 session. Night long exposure (#135) uses a registered stack with no deadline.
 * For the timed astro mode (#224): captures repeated YUV_420_888 frames with manual exposure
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
    private val longExposure: Boolean = false,
    private val trailKind: TrailKind = TrailKind.LIGHT,
    private val zoom: Float = 1f,
    private val compensation: Int = 0,
    private val previewEnabled: () -> Boolean,
    private val mainExecutor: Executor,
    private val save: (frame: AstroYuv, clockwiseDegrees: Int, metadata: StackMetadata?) -> String,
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

    // A slow CPU can drop frames, but cannot accumulate an unbounded queue of full-sized images.
    private val queued = AtomicInteger()
    private val maxQueued = if (longExposure) TRAIL_QUEUE else 1

    /** Buffers of stacked trail frames for reuse; the garbage of 30 full frames a second would cost some of them. */
    private val spare = ConcurrentLinkedQueue<AstroYuv>()
    private val dropped = AtomicInteger()
    private val gaps = TrailGaps()
    private var longStack: LongExposureStack? = null
    private var lastPreviewMs = -1_000L
    private var started = Instant.now()
    @Volatile private var measured: TotalCaptureResult? = null
    @Volatile private var lastFrameAt = 0L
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
    private var autoResult: TotalCaptureResult? = null

    private val autoStartedAtMs = SystemClock.elapsedRealtime()
    private var autoFrames = 0

    private var sensorOrientation = 0
    private var rotationDegrees = 0
    private var maxExposureNs = 1_000_000_000L
    private var minExposureNs = 1L
    private var maxFrameNs = Long.MAX_VALUE
    private var focusAuto = false
    private var lockWhiteBalance = false
    private var zoomRatio: Float? = null
    private var sensitivityRange = 100..3200
    private var size = Size(1280, 960)

    /** Elapsed ms of the running exposure, 0 before the plan is set. */
    fun elapsedMs(): Long = if (startedAtMs == 0L) 0L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

    fun hasFrames(): Boolean = framesDone > 0

    fun start() {
        cameraHandler.post {
            if (cancelled.get() || released.get()) return@post
            try {
                val chars = cameraManager.getCameraCharacteristics(cameraId)
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                rotationDegrees = astroRotationDegrees(sensorOrientation, lensFacing, targetRotation)
                val times = requireNotNull(chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE))
                minExposureNs = times.lower
                maxFrameNs = requireNotNull(chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION))
                maxExposureNs = min(times.upper, maxFrameNs)
                sensitivityRange = requireNotNull(chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE))
                    .let { it.lower..it.upper }
                focusAuto = longExposure && trailKind == TrailKind.LIGHT && chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
                lockWhiteBalance = longExposure && chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
                if (longExposure) zoomRatio = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.clamp(zoom)
                size = chooseSize(chars)
                Log.i(TAG, "Astro session $cameraId ${size.width}x${size.height} maxExposure=${maxExposureNs}ns iso=$sensitivityRange")
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
                imageReader = reader
                if (!longExposure) stacker = AstroStacker(size.width, size.height)
                else longStack = LongExposureStack(size.width, size.height, align = trailKind == TrailKind.LIGHT)
                reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, frameHandler)
                openCamera()
                cameraHandler.postDelayed({
                    if (plan == null && !cancelled.get() && !released.get()) fail(CameraErrorCode.CAPTURE_FAILED, "no metering frames")
                }, 12_000L)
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
                    streamLost("camera disconnected")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    streamLost("camera error $error")
                }
            }, cameraHandler)
        } catch (t: Throwable) {
            fail(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(camera: CameraDevice) {
        val reader = imageReader ?: return fail(CameraErrorCode.CAPTURE_FAILED, "no reader")
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(reader.surface)),
            Executor { cameraHandler.post(it) },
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
                if (longExposure) set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, compensation)
                zoomRatio?.let { set(CaptureRequest.CONTROL_ZOOM_RATIO, it) }
                if (focusAuto) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                } else {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                }
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }.build()
            session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                    if (exposure > 0L && iso > 0) {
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
            if (queued.get() >= maxQueued) {
                dropped.incrementAndGet()
                return
            }
            val frame = copyYuv(image, spare.poll())
            val timestamp = image.timestamp
            val elapsed = elapsedMs()
            queued.incrementAndGet()
            processing.execute {
                try {
                    processFrame(frame, elapsed, timestamp)
                    if (longExposure) spare.offer(frame)
                } catch (t: Throwable) {
                    if (!cancelled.get()) fail(CameraErrorCode.CAPTURE_FAILED, "stack failed: ${t.message}")
                } finally {
                    queued.decrementAndGet()
                }
            }
        } catch (t: Throwable) {
            if (!released.get()) fail(CameraErrorCode.CAPTURE_FAILED, "frame failed: ${t.message}")
        } finally {
            image.close()
        }
    }

    private fun measureAutoFrame(image: Image) {
        autoFrames++
        val result = autoResult
        val now = SystemClock.elapsedRealtime()
        // Keep exposure, sensitivity and AE state from one result even if the next callback is concurrent.
        val autoExposureNs = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
        val autoIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
        val autoConverged = result.get(CaptureResult.CONTROL_AE_STATE) == CaptureResult.CONTROL_AE_STATE_CONVERGED
        val waited = now - autoStartedAtMs
        // AE can settle while continuous AF is still sweeping. Give both the same bounded wait.
        val focused = result.get(CaptureResult.CONTROL_AF_STATE) == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
        if (autoFrames < 3 && waited < 2_000L) return
        if (waited < 1_200L && (!autoConverged || (focusAuto && !focused))) return
        val yPlane = image.planes[0]
        val luma = meanLumaPlane(yPlane, image.width, image.height)
        val next = if (!longExposure) {
            planAstro(luma, autoExposureNs, autoIso, maxExposureNs, sensitivityRange)
        } else {
            longExposurePlan(trailKind, autoExposureNs, autoIso, minExposureNs..maxExposureNs, sensitivityRange)
        }
        started = Instant.now()
        startedAtMs = SystemClock.elapsedRealtime()
        plan = next
        Log.i(TAG, "Astro plan: luma=$luma total=${next.totalMs}ms frame=${next.frameExposureNs}ns iso=${next.iso} interval=${next.frameIntervalMs}ms frames=${next.frameCount}")
        emitProgress(0L, next.totalMs, 0, null, false)
        val focus = trailFocusDistance(focusAuto && focused, result.get(CaptureResult.LENS_FOCUS_DISTANCE))
        cameraHandler.post { startManualRepeating(next, focus) }
    }

    private fun startManualRepeating(plan: AstroPlan, focus: Float) {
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
                set(CaptureRequest.SENSOR_FRAME_DURATION, max(plan.frameExposureNs, plan.frameIntervalMs * 1_000_000L).coerceAtMost(maxFrameNs))
                zoomRatio?.let { set(CaptureRequest.CONTROL_ZOOM_RATIO, it) }
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                // A lamp in view would shift the white balance and leave patches of different colour in the stack.
                if (lockWhiteBalance) set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }.build()
            session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(s: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    // Image timestamps need not use the elapsedRealtime timebase. Use the same sensor clock.
                    if (manualRequestStartNs == 0L) manualRequestStartNs = timestamp
                }

                override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    if (measured != null) return
                    measured = result
                    Log.i(TAG, "Manual longExposure=$longExposure trails=$trailKind duration=${result.get(CaptureResult.SENSOR_FRAME_DURATION)}ns " +
                        "focus=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)} exposure=${result.get(CaptureResult.SENSOR_EXPOSURE_TIME)}ns " +
                        "iso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} zoom=${result.get(CaptureResult.CONTROL_ZOOM_RATIO)}")
                }
            }, cameraHandler)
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
            if (longExposure && elapsed - lastFrameAt > 15_000L) {
                streamLost("manual stream stalled")
            } else if (current.expired(elapsed)) {
                requestStop(manual = false)
            } else {
                emitProgress(elapsed, current.totalMs, framesDone, null, false)
                cameraHandler.postDelayed(this, ASTRO_TICK_MS)
            }
        }
    }

    private fun processFrame(frame: AstroYuv, elapsedMs: Long, timestampNs: Long) {
        // Trail frames still queued at the stop belong to the picture; the save waits behind them on this worker.
        if (cancelled.get() || released.get() || (saving.get() && (!longExposure || finished.get()))) return
        val count = longStack?.add(frame) ?: checkNotNull(stacker).add(frame, elapsedMs)
        gaps.add(timestampNs)
        framesDone = count
        lastFrameAt = elapsedMs
        val interval = if (longExposure) TRAIL_PREVIEW_MS else 500L
        val preview = if (elapsedMs - lastPreviewMs >= interval && previewEnabled() && !saving.get() && !cancelled.get()) {
            lastPreviewMs = elapsedMs
            longStack?.let(::trailPreview) ?: previewBitmap(render(), ASTRO_PREVIEW_EDGE, rotationDegrees)
        } else null
        emitProgress(elapsedMs(), plan?.totalMs ?: 0L, count, preview, false)
    }

    private fun trailPreview(stack: LongExposureStack): Bitmap {
        val turned = rotationDegrees % 180 != 0
        val w = if (turned) size.height / 2 else size.width / 2
        val h = if (turned) size.width / 2 else size.height / 2
        return Bitmap.createBitmap(stack.previewPixels(rotationDegrees), w, h, Bitmap.Config.ARGB_8888)
    }

    private fun render(): AstroYuv {
        val frame = longStack?.result() ?: checkNotNull(stacker).average()
        // Don't lift the background and clip highlights as a trail grows.
        return if (!longExposure) liftAstroExposure(frame) else frame
    }

    /** Stops the exposure; a manual stop discards the last buffer window before saving. */
    fun stop(manual: Boolean) {
        if (cancelled.get() || released.get()) return
        requestStop(manual)
    }

    /** Salvage a long stack if the device disappears. A processing failure could have left a partial row
     * and must go through fail() instead. Both rendering and saving stay serialized on the worker. */
    private fun streamLost(reason: String) {
        if (cancelled.get() || released.get() || saving.get()) return
        if (longExposure && hasFrames()) {
            Log.w(TAG, "Saving interrupted stack: $reason")
            requestStop(manual = true, interrupted = CameraError(CameraErrorCode.CAMERA_ERROR, reason))
        } else {
            fail(CameraErrorCode.CAPTURE_FAILED, reason)
        }
    }

    private fun requestStop(manual: Boolean, interrupted: CameraError? = null) {
        val current = plan ?: return
        if (!saving.compareAndSet(false, true)) return
        val stopElapsed = if (manual) elapsedMs() else current.totalMs
        emitProgress(stopElapsed, current.totalMs, framesDone, null, true)
        cameraHandler.post { closeCamera() }
        processing.execute {
            try {
                val discarded = if (manual) stacker?.discardRecent(stopElapsed, ASTRO_STOP_BUFFER_MS) ?: 0 else 0
                val count = longStack?.count ?: stacker?.count ?: 0
                Log.i(TAG, "Astro stopping: manual=$manual elapsed=${stopElapsed}ms discarded=$discarded frames=$count")
                if (longExposure) {
                    val exposure = measured?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: current.frameExposureNs
                    Log.i(TAG, "Trail gaps: mean=${gaps.meanMs(exposure)}ms max=${gaps.maxMs(exposure)}ms " +
                        "exposure=${exposure / 1_000_000}ms dropped=${dropped.get()}")
                }
                if (count <= 0) {
                    finish(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "no astro frames")))
                    return@execute
                }
                val metadata = if (longExposure) {
                    StackMetadata(started, count, stopElapsed, measured?.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                        measured?.get(CaptureResult.SENSOR_SENSITIVITY))
                } else null
                val uri = save(render(), rotationDegrees, metadata)
                val warning = shakeWarning(manual && !longExposure, stopElapsed)
                Log.i(TAG, "Astro saved $uri shakeWarning=$warning")
                finish(CameraResult.Saved(uri, CaptureMode.PHOTO, endReason = interrupted, subfolder = subfolder, shakeWarning = warning))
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
        // The frame handler may still be reading a plane. Close after its callback, never under it.
        if (reader != null) frameHandler.post { reader.close() }
    }

    private fun cleanup() {
        released.set(true)
        processing.shutdown()
        cameraHandler.post {
            closeCamera()
            quitThreads()
        }
    }

    private fun quitThreads() {
        cameraThread.quitSafely()
        frameThread.quitSafely()
    }

    private fun chooseSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val targetAspect = if (aspect == PhotoAspect.RATIO_4_3) 4f / 3f else 16f / 9f
        val small = sizes.filter { isStackSize(it.width, it.height) }
        val matching = small.filter { abs(it.width.toFloat() / it.height - targetAspect) < 0.06f }
        return matching.ifEmpty { small }.maxByOrNull { it.width * it.height } ?: error("No bounded YUV size")
    }

    private fun copyYuv(image: Image, reuse: AstroYuv?): AstroYuv {
        val w = image.width
        val h = image.height
        val planes = image.planes
        val cw = w / 2
        val ch = h / 2
        val frame = reuse ?: AstroYuv(w, h, ByteArray(w * h), ByteArray(cw * ch), ByteArray(cw * ch))
        copyPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride, frame.y, w, h)
        copyPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride, frame.u, cw, ch)
        copyPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride, frame.v, cw, ch)
        return frame
    }

    private fun copyPlane(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, out: ByteArray, width: Int, height: Int) {
        val base = buffer.position()
        val source = buffer.duplicate()
        // Interleaved chroma: one bulk read per row is far cheaper than a buffer access per sample.
        val line = if (pixelStride == 1) null else ByteArray((width - 1) * pixelStride + 1)
        for (row in 0 until height) {
            source.position(base + row * rowStride)
            if (line == null) {
                source.get(out, row * width, width)
            } else {
                source.get(line)
                for (col in 0 until width) out[row * width + col] = line[col * pixelStride]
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
    if (rotationDegrees % 360 == 0) return raw
    val turned = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotationDegrees.toFloat()) }, true)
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
