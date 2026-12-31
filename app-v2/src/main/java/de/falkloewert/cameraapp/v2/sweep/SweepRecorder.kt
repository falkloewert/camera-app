package de.falkloewert.cameraapp.v2.sweep

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import android.os.Process
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** What to record. [maxExposureNs] keeps the picture sharp while the phone turns, [maxIso] keeps the noise bearable. */
internal data class SweepSetup(
    val size: Size = Size(3264, 2448),
    /** Let the camera deliver finished JPEGs instead of compressing raw frames on the CPU. */
    val cameraJpeg: Boolean = true,
    val front: Boolean = false,
    /** The widest frame for the picture that grows on the screen. */
    val liveWidth: Int = 1024,
    /** Chosen live frame size; null lets the recorder pick the widest fitting one. */
    val liveSize: Size? = null,
    val maxExposureNs: Long = 4_000_000,
    val maxIso: Int = 3200,
    val threads: Int = 4,
    val maxMs: Long = 60_000,
    val maxPictures: Int = 600,
    /** Off for a pure speed test: frames are compressed, but not written, and a still phone counts as moving. */
    val keep: Boolean = true,
)

/**
 * Test tool for the free sweep panorama (#268), debug build only. Records every frame the camera delivers with fixed
 * exposure, white balance and focus while the view moves, next to the raw motion sensor readings on the same clock.
 * A small second stream feeds the [SweepPainter], so the sweep can be watched while it grows; the full pictures are
 * kept for the computer, so one recording can be tried in many ways.
 */
internal enum class SweepRecorderState { CLOSED, OPENING, READY, RECORDING, FINISHING }

internal class SweepRecorder(
    private val context: Context,
    private val setup: SweepSetup,
    private val preview: Surface,
    private val onState: (String) -> Unit,
    private val onReady: () -> Unit,
    private val onStarted: (SweepPainter) -> Unit,
    private val onDone: (String, File?, Bitmap?) -> Unit,
) : AutoCloseable, SensorEventListener {
    @Volatile var state = SweepRecorderState.CLOSED
        private set
    @Volatile private var closing = false
    @Volatile private var closedLatch: java.util.concurrent.CountDownLatch? = null
    private var openRetries = 0
    private val cameraThread = HandlerThread("SweepCamera").also { it.start() }
    private val sensorThread = HandlerThread("SweepSensors").also { it.start() }
    private val liveThread = HandlerThread("SweepLive", Process.THREAD_PRIORITY_URGENT_DISPLAY).also { it.start() }
    private val handler = Handler(cameraThread.looper)
    private val workers = Executors.newFixedThreadPool(setup.threads)
    private val manager = context.getSystemService(CameraManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val id = manager.cameraIdList.first {
        val facing = manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)
        facing == if (setup.front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
    }
    private val info = manager.getCameraCharacteristics(id)
    private val format = if (setup.cameraJpeg) ImageFormat.JPEG else ImageFormat.YUV_420_888
    private val reader = ImageReader.newInstance(setup.size.width, setup.size.height, format, IMAGES)
    private val liveSize = setup.liveSize ?: checkNotNull(info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
        .getOutputSizes(ImageFormat.YUV_420_888).filter { it.width <= setup.liveWidth && abs(3 * it.width - 4 * it.height) <= 48 }
        .maxByOrNull { it.width } ?: error("No 4:3 live size")
    private val liveReader = ImageReader.newInstance(liveSize.width, liveSize.height, ImageFormat.YUV_420_888, 3)
    private val frames = SweepFrames(liveSize.width, liveSize.height, info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var latest: TotalCaptureResult? = null

    private class Recording(val dir: File, val lens: Float?, val metered: JSONObject, val painter: SweepPainter) {
        val began = SystemClock.elapsedRealtimeNanos()
        val results = ConcurrentHashMap<Long, TotalCaptureResult>()
        val saved = ConcurrentHashMap<Long, String>()
        val motion = ConcurrentLinkedQueue<String>()
        val received = AtomicInteger()
        val dropped = AtomicInteger()
        val waiting = AtomicInteger()
        val bytes = AtomicLong()
        val compressMs = AtomicLong()
        val liveFrames = AtomicInteger()
        val liveNs = AtomicLong()
        val readNs = AtomicLong()
        /** From the tap on Stop: the phone goes down now, the last pictures of the sweep are still being saved. */
        @Volatile var stopped = false
        @Volatile var ended = false
        val written = AtomicBoolean()
    }

    @Volatile private var recording: Recording? = null
    val running get() = recording?.ended == false

    @SuppressLint("MissingPermission")
    fun open() {
        if (closing) return
        state = SweepRecorderState.OPENING
        for (type in listOf(Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE)) {
            sensors.getDefaultSensor(type)?.let { sensors.registerListener(this, it, 5_000, Handler(sensorThread.looper)) }
        }
        reader.setOnImageAvailableListener({ onImage(it.acquireNextImage() ?: return@setOnImageAvailableListener) }, handler)
        liveReader.setOnImageAvailableListener({ onLive(it.acquireLatestImage() ?: return@setOnImageAvailableListener) }, Handler(liveThread.looper))
        openCamera()
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (closing) return
        manager.openCamera(id, { handler.post(it) }, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (closing) {
                    device = camera
                    camera.close()
                    state = SweepRecorderState.CLOSED
                    closedLatch?.countDown()
                    return
                }
                openRetries = 0
                device = camera
                val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(reader.surface), OutputConfiguration(liveReader.surface))
                camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(opened: CameraCaptureSession) {
                            session = opened
                            opened.setRepeatingRequest(request(null), results, handler)
                            if (!closing) state = SweepRecorderState.READY
                            onReady()
                        }
                        override fun onConfigureFailed(failed: CameraCaptureSession) = onState("This size does not work")
                    }))
            }
            override fun onClosed(camera: CameraDevice) {
                closedLatch?.countDown()
            }
            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (!closing) state = SweepRecorderState.CLOSED
                closedLatch?.countDown()
            }
            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                closedLatch?.countDown()
                if (closing) return
                // The CameraX preview may still be closing right after switching from the camera screen.
                if (error == ERROR_CAMERA_IN_USE && openRetries < 8) {
                    openRetries++
                    handler.postDelayed({ if (!closing) openCamera() }, 150)
                    return
                }
                state = SweepRecorderState.CLOSED
                onState("Camera error $error")
            }
        })
    }

    private val results = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(from: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            latest = result
            val run = recording ?: return
            if (request.tag == TAG_RECORD) result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { run.results[it] = result }
        }
    }

    /** The preview meters by itself. A recording holds what it [metered], with a shorter exposure. */
    private fun request(metered: TotalCaptureResult?): CaptureRequest {
        val builder = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        builder.addTarget(preview)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
        // Both would shift the picture against the motion sensor.
        builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        builder.set(CaptureRequest.JPEG_QUALITY, QUALITY.toByte())
        if (metered == null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            return builder.build()
        }
        builder.addTarget(reader.surface)
        builder.addTarget(liveReader.surface)
        builder.setTag(TAG_RECORD)
        val (exposure, iso) = shorter(metered)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
        builder.set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        metered.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        return builder.build()
    }

    private fun shorter(metered: TotalCaptureResult): Pair<Long, Int> {
        val exposure = metered.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L
        val iso = metered.get(CaptureResult.SENSOR_SENSITIVITY) ?: 400
        val boost = metered.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
        return shortExposure(exposure, iso * boost / 100, setup.maxExposureNs, setup.maxIso)
    }

    fun start() = handler.post {
        val session = session ?: return@post
        if (closing || state != SweepRecorderState.READY) return@post
        val metered = latest ?: return@post onState("Wait a moment")
        if (context.filesDir.usableSpace < MIN_SPACE) return@post onState("Too little storage left")
        val dir = File(context.filesDir, "sweeps/${System.currentTimeMillis()}").also { it.mkdirs() }
        val run = Recording(dir, metered.get(CaptureResult.LENS_FOCUS_DISTANCE), describe(metered), SweepPainter(frames.width, frames.height))
        recording = run
        state = SweepRecorderState.RECORDING
        onStarted(run.painter)
        session.setRepeatingRequest(request(metered), results, handler)
        handler.postDelayed({ if (recording === run) stop() }, setup.maxMs)
    }

    fun stop() = handler.post {
        val run = recording ?: return@post
        if (run.stopped || closing) return@post
        run.stopped = true
        state = SweepRecorderState.FINISHING
        session?.setRepeatingRequest(request(null), results, handler)
        onState("Saving…")
        // The last frames and their readings are still on the way.
        handler.postDelayed({
            run.ended = true
            Thread {
                while (run.waiting.get() > 0) Thread.sleep(20)
                if (run.written.getAndSet(true)) return@Thread
                if (run.saved.size < 2 || run.painter.pictures < 2) {
                    run.dir.deleteRecursively()
                    recording = null
                    if (!closing) state = SweepRecorderState.READY
                    onDone("No movement", null, null)
                    return@Thread
                }
                val (text, picture) = finish(run) to saveResult(run)
                File(run.dir, "job.json").writeText("{\"taken\":${System.currentTimeMillis()}}")
                recording = null
                if (!closing) state = SweepRecorderState.READY
                onDone(text, run.dir, picture)
            }.start()
        }, 400)
    }

    /** Drops the running sweep without saving it and returns to the preview. */
    fun cancel() = handler.post {
        val run = recording ?: return@post
        if (run.stopped || closing) return@post
        run.stopped = true
        run.ended = true
        recording = null
        state = SweepRecorderState.READY
        session?.setRepeatingRequest(request(null), results, handler)
        onState("Tap start, then move the phone")
        Thread {
            while (run.waiting.get() > 0) Thread.sleep(20)
            run.dir.deleteRecursively()
        }.start()
    }

    private fun onLive(image: Image) = image.use {
        val run = recording ?: return@use
        if (run.stopped) return@use
        val began = System.nanoTime()
        val (frame, gray) = frames.read(it)
        run.readNs.addAndGet(System.nanoTime() - began)
        run.painter.add(it.timestamp, frame, gray, leanAt(it.timestamp))
        run.liveFrames.incrementAndGet()
        run.liveNs.addAndGet(System.nanoTime() - began)
        if (!run.stopped) onState(if (run.painter.moving) "${run.saved.size} pictures" else "Waiting for a movement")
    }

    private fun onImage(image: Image) {
        val run = recording
        if (run == null || run.ended) return image.close()
        val stamp = image.timestamp
        // The small frames come first and tell whether the view moves. A little more is kept on both sides.
        val still = !run.painter.moving && stamp - run.painter.movedAt > 300_000_000L
        if (setup.keep && (still || run.stopped && stamp > run.painter.movedAt)) return image.close()
        if (run.received.get() >= setup.maxPictures) {
            stop()
            return image.close()
        }
        val number = run.received.incrementAndGet()
        // Two images stay free for the camera, otherwise it stalls.
        if (run.waiting.get() >= IMAGES - 2) {
            run.dropped.incrementAndGet()
            return image.close()
        }
        run.waiting.incrementAndGet()
        workers.execute {
            try {
                val began = SystemClock.elapsedRealtime()
                val name = "%04d.jpg".format(number)
                val file = File(run.dir, name)
                val counter = CountingStream(if (setup.keep) file.outputStream().buffered(1 shl 16) else null)
                counter.use {
                    if (setup.cameraJpeg) {
                        val buffer = image.planes[0].buffer
                        it.write(ByteArray(buffer.remaining()).also(buffer::get))
                    } else {
                        val w = image.width
                        val h = image.height
                        YuvImage(nv21(image), ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), QUALITY, it)
                    }
                }
                run.bytes.addAndGet(counter.count)
                run.compressMs.addAndGet(SystemClock.elapsedRealtime() - began)
                run.saved[stamp] = name
            } finally {
                image.close()
                run.waiting.decrementAndGet()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private val leans = ArrayDeque<Pair<Long, Lean>>()

    /** The live frames come later than the motion readings, so the right one is already there. */
    private fun leanAt(ns: Long): Lean? = synchronized(leans) { leans.minByOrNull { abs(it.first - ns) } }
        ?.takeIf { abs(it.first - ns) < 50_000_000L }?.second

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR) synchronized(leans) {
            leans += event.timestamp to event.values.let { Lean.of(it[0], it[1], it[2], it[3]) }
            // About a second, more than any frame needs.
            if (leans.size > 200) leans.removeFirst()
        }
        val run = recording ?: return
        if (run.ended) return
        val kind = when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> "game"
            Sensor.TYPE_ROTATION_VECTOR -> "north"
            else -> "gyro"
        }
        run.motion += "$kind,${event.timestamp},${event.values.take(4).joinToString(",")}"
    }

    private fun saveResult(run: Recording) = run.painter.result()?.also {
        File(run.dir, "result.jpg").outputStream().use { out -> it.compress(Bitmap.CompressFormat.JPEG, QUALITY, out) }
    }

    private fun finish(run: Recording): String {
        val stamps = run.results.keys.sorted()
        File(run.dir, "frames.csv").printWriter().use { out ->
            out.println("file,timestamp,exposure,skew,iso,boost,focus,ois,focal,crop")
            for (stamp in stamps) {
                val r = run.results.getValue(stamp)
                out.println(listOf(
                    run.saved[stamp].orEmpty(), stamp, r.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW), r.get(CaptureResult.SENSOR_SENSITIVITY),
                    r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST), r.get(CaptureResult.LENS_FOCUS_DISTANCE),
                    r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE), r.get(CaptureResult.LENS_FOCAL_LENGTH),
                    r.get(CaptureResult.SCALER_CROP_REGION)?.flattenToString()?.replace(' ', '/'),
                ).joinToString(","))
            }
        }
        File(run.dir, "motion.csv").printWriter().use { out -> run.motion.forEach(out::println) }
        File(run.dir, "way.csv").writeText(run.painter.way.toString())
        val used = stamps.map { run.results.getValue(it) }
        val span = if (stamps.size > 1) (stamps.last() - stamps.first()) / 1e9 else 0.0
        val fps = if (span > 0) (stamps.size - 1) / span else 0.0
        val savedCount = run.saved.size
        val exposure = used.lastOrNull()?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        val iso = used.lastOrNull()?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
        val stats = JSONObject()
            .put("camera_fps", fps).put("saved_fps", if (span > 0) savedCount / span else 0.0)
            .put("results", stamps.size).put("received", run.received.get()).put("dropped", run.dropped.get())
            .put("saved", savedCount).put("mb_per_frame", run.bytes.get() / 1e6 / savedCount.coerceAtLeast(1))
            .put("compress_ms", run.compressMs.get().toDouble() / savedCount.coerceAtLeast(1))
            .put("exposure_ns", exposure).put("iso", iso).put("live_size", liveSize.toString())
            .put("live_frames", run.liveFrames.get()).put("live_painted", run.painter.pictures)
            .put("live_times", run.painter.times()).put("live_read_ms", run.readNs.get() / 1e6 / run.liveFrames.get().coerceAtLeast(1))
            .put("live_ms", run.liveNs.get() / 1e6 / run.liveFrames.get().coerceAtLeast(1))
        val meta = JSONObject().put("setup", setup.toString()).put("width", setup.size.width).put("height", setup.size.height)
            .put("front", setup.front).put("sensor_orientation", info.get(CameraCharacteristics.SENSOR_ORIENTATION))
            .put("began", run.began).put("metered", run.metered).put("stats", stats).put("camera", describeCamera())
        File(run.dir, "meta.json").writeText(meta.toString(2))
        android.util.Log.i("Sweep", "${setup.size} jpeg=${setup.cameraJpeg} threads=${setup.threads} $stats")
        return "%d pictures, %.1f per second, 1/%d s, ISO %d".format(savedCount, if (span > 0) savedCount / span else 0.0,
            1_000_000_000L / exposure.coerceAtLeast(1), iso)
    }

    private fun describe(r: TotalCaptureResult) = JSONObject()
        .put("exposure_ns", r.get(CaptureResult.SENSOR_EXPOSURE_TIME)).put("iso", r.get(CaptureResult.SENSOR_SENSITIVITY))
        .put("boost", r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)).put("focus", r.get(CaptureResult.LENS_FOCUS_DISTANCE)?.toDouble())
        .put("intrinsics", r.get(CaptureResult.LENS_INTRINSIC_CALIBRATION)?.let { JSONArray(it.toList()) })
        .put("physical", r.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID))

    private fun describeCamera(): JSONObject {
        val map = checkNotNull(info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
        fun sizes(format: Int) = JSONArray(map.getOutputSizes(format).filter { abs(3 * it.width - 4 * it.height) <= 48 }.map {
            "$it frame=${map.getOutputMinFrameDuration(format, it) / 1_000_000}ms stall=${map.getOutputStallDuration(format, it) / 1_000_000}ms"
        })
        return JSONObject().put("id", id).put("yuv", sizes(ImageFormat.YUV_420_888)).put("jpeg", sizes(ImageFormat.JPEG))
            .put("active", info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.flattenToString())
            .put("physical_mm", info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.toString())
            .put("focal_mm", JSONArray(info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()))
            .put("clock", info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)) // 1 = same clock as the motion sensors
            .put("exposure", info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.toString())
            .put("iso", info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.toString())
            .put("analog_iso", info.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY))
    }

    override fun close() {
        if (closing) return
        closing = true
        val latch = java.util.concurrent.CountDownLatch(1)
        closedLatch = latch
        handler.post {
            sensors.unregisterListener(this)
            val run = recording
            if (run != null && !run.stopped) {
                run.stopped = true
                run.ended = true
                Thread {
                    while (run.waiting.get() > 0) Thread.sleep(20)
                    if (run.written.getAndSet(true)) return@Thread
                    if (run.saved.size >= 2 && run.painter.pictures >= 2) {
                        finish(run)
                        saveResult(run)
                        File(run.dir, "job.json").writeText("{\"taken\":${System.currentTimeMillis()}}")
                    } else {
                        run.dir.deleteRecursively()
                    }
                }.start()
            }
            session?.close()
            val dev = device
            if (dev != null) {
                dev.close()
            } else {
                latch.countDown()
            }
            workers.shutdown()
            reader.close()
            liveThread.quitSafely()
            liveReader.close()
            sensorThread.quitSafely()
            state = SweepRecorderState.CLOSED
            handler.postDelayed({ cameraThread.quitSafely() }, 400)
        }
        latch.await(800, TimeUnit.MILLISECONDS)
        if (latch.count > 0) {
            runCatching { cameraThread.quitSafely() }
        }
    }

    private companion object {
        const val IMAGES = 12
        const val QUALITY = 95
        const val MIN_SPACE = 4_000_000_000L
        const val TAG_RECORD = "record"
    }
}

/** Same brightness in less time. Where [maxIso] is not enough the exposure grows again, never beyond 1/60 s. */
internal fun shortExposure(exposureNs: Long, iso: Int, maxExposureNs: Long, maxIso: Int): Pair<Long, Int> {
    val light = exposureNs.toDouble() * iso
    val exposure = (light / maxIso).toLong().coerceIn(minOf(exposureNs, maxExposureNs), maxOf(maxExposureNs, 16_666_667L))
    return exposure to (light / exposure).toInt().coerceAtMost(maxIso)
}

private class CountingStream(private val to: java.io.OutputStream?) : java.io.OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) {
        count++
        to?.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        count += len
        to?.write(b, off, len)
    }

    override fun close() { to?.close() }
}

/** Packs the planes for [YuvImage]. Most cameras already keep V and U next to each other. */
private fun nv21(image: Image): ByteArray {
    val (w, h) = image.width to image.height
    val out = ByteArray(w * h * 3 / 2)
    val (y, u, v) = image.planes
    for (row in 0 until h) {
        y.buffer.position(row * y.rowStride)
        y.buffer.get(out, row * w, w)
    }
    val interleaved = v.pixelStride == 2 && u.pixelStride == 2
    val vu = interleaved && (0 until 64).all { v.buffer.get(2 * it + 1) == u.buffer.get(2 * it) }
    val uv = interleaved && !vu && (0 until 64).all { u.buffer.get(2 * it + 1) == v.buffer.get(2 * it) }
    val line = if (uv) u else v
    for (row in 0 until h / 2) {
        val at = w * h + row * w
        if (vu || uv) {
            // The last row of a plane ends one byte early.
            line.buffer.position(row * line.rowStride)
            line.buffer.get(out, at, minOf(w, line.buffer.remaining()))
            if (uv) for (x in at until at + w step 2) out[x] = out[x + 1].also { out[x + 1] = out[x] }
        } else for (x in 0 until w / 2) {
            out[at + 2 * x] = v.buffer.get(row * v.rowStride + x * v.pixelStride)
            out[at + 2 * x + 1] = u.buffer.get(row * u.rowStride + x * u.pixelStride)
        }
    }
    return out
}
