package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime as now
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Manual test #380, isolated test APK. No CameraX bindings, MediaStore access or photo processing. */
class DirectZoomProbeTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = inst.targetContext
    private val power = context.getSystemService(PowerManager::class.java)
    private val manager = context.getSystemService(CameraManager::class.java)
    private lateinit var worker: Handler
    private lateinit var output: File
    private lateinit var screen: ZoomProbeActivity
    private lateinit var inset: TextureView
    private val ticks = mutableListOf<Long>()

    @Synchronized private fun log(message: String) {
        File(output, "result.txt").appendText("${now()} $message\n")
        android.util.Log.i("Direct380", message)
    }

    private fun cool() = check(power.currentThermalStatus == PowerManager.THERMAL_STATUS_NONE) { "Warm" }

    private fun open(id: String): CameraDevice {
        val f = CompletableFuture<CameraDevice>()
        @SuppressLint("MissingPermission")
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (!f.complete(device)) device.close()
            }
            override fun onDisconnected(device: CameraDevice) = onError(device, -1)
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                log("device error=$error")
                f.completeExceptionally(IllegalStateException("camera error $error"))
            }
        }, worker)
        return try { f.get(5, SECONDS) } finally { f.cancel(false) }
    }

    private fun session(device: CameraDevice, outputs: List<OutputConfiguration>): CameraCaptureSession {
        val f = CompletableFuture<CameraCaptureSession>()
        val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, context.mainExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (!f.complete(s)) s.close()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    f.completeExceptionally(IllegalStateException("configuration rejected"))
                }
            })
        log("supported=${runCatching { device.isSessionConfigurationSupported(config) }}")
        device.createCaptureSession(config)
        return try { f.get(6, SECONDS) } finally { f.cancel(false) }
    }

    private fun viewSurface(view: TextureView, size: Size): Surface {
        val texture = requireNotNull(view.surfaceTexture)
        texture.setDefaultBufferSize(size.width, size.height)
        return Surface(texture)
    }

    private fun previewSize(c: C, goal: Int): Size = requireNotNull(c[C.SCALER_STREAM_CONFIGURATION_MAP])
        .getOutputSizes(SurfaceTexture::class.java).filter { it.width * 3 == it.height * 4 }
        .minBy { kotlin.math.abs(it.width - goal) }

    private fun describe(r: R) = "z=${r[R.CONTROL_ZOOM_RATIO]} crop=${r[R.SCALER_CROP_REGION]} " +
        "mm=${r[R.LENS_FOCAL_LENGTH]} iso=${r[R.SENSOR_SENSITIVITY]} ns=${r[R.SENSOR_EXPOSURE_TIME]} " +
        "af=${r[R.CONTROL_AF_STATE]} ae=${r[R.CONTROL_AE_STATE]}"

    private fun snapshot(name: String, dual: Boolean) {
        var big: Bitmap? = null
        var small: Bitmap? = null
        inst.runOnMainSync {
            big = screen.live.getBitmap(480, 640)
            if (dual) small = inset.getBitmap(480, 640)
        }
        fun save(img: Bitmap?, tag: String) {
            File(output, "$name-$tag.png").outputStream().use { requireNotNull(img).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        save(big, "main")
        if (dual) save(small, "corner")
    }

    private fun measure(device: CameraDevice, id: String?, name: String, big: Surface, small: Surface,
                        photo: ImageReader?, independent: Boolean) {
        val burst = name.startsWith("burst-")
        val dual = id != null || burst
        val configs = mutableListOf(OutputConfiguration(big))
        if (burst) configs += OutputConfiguration(small)
        if (id != null) configs += OutputConfiguration(small).apply { setPhysicalCameraId(id) }
        if (photo != null) configs += OutputConfiguration(photo.surface)
        log("case=$name id=$id format=${photo?.imageFormat} separate=$independent")
        val s = session(device, configs)
        try {
            val wide = args.getString("physicalZoom", "1").toFloat()
            val request = if (id != null && independent) {
                device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW, setOf(id))
            } else device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            request.addTarget(big)
            if (id != null) request.addTarget(small)
            request.set(Q.CONTROL_ZOOM_RATIO, 30f)
            if (id != null && independent) {
                request.setPhysicalCameraKey(Q.CONTROL_ZOOM_RATIO, wide, id)
                if (args.getString("crop") == "full") {
                    val full = requireNotNull(manager.getCameraCharacteristics(id)[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE])
                    request.setPhysicalCameraKey(Q.SCALER_CROP_REGION, full, id)
                }
                log("physical setting=${request.getPhysicalCameraKey(Q.CONTROL_ZOOM_RATIO, id)}")
            }
            val first = CompletableFuture<Unit>()
            val last = java.util.concurrent.atomic.AtomicReference<TotalCaptureResult>()
            val other = java.util.concurrent.atomic.AtomicReference<TotalCaptureResult>()
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(s: CameraCaptureSession, q: Q, failure: CaptureFailure) {
                    first.completeExceptionally(IllegalStateException("preview failed ${failure.reason}"))
                }
                override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                    if (q.tag == "overview") other.set(r) else last.set(r)
                    first.complete(Unit)
                }
            }
            if (burst) {
                val overview = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(small)
                    set(Q.CONTROL_ZOOM_RATIO, 12f)
                    setTag("overview")
                }.build()
                val normal = request.build()
                s.setRepeatingBurst(listOf(normal, normal, normal, overview), callback, worker)
            } else {
                s.setRepeatingRequest(request.build(), callback, worker)
            }
            first.get(5, SECONDS)
            Thread.sleep(1000)
            cool()
            val begin = now()
            val frames = screen.frames
            val start = synchronized(ticks) { ticks.size }
            val duration = args.getString("ms", "1600").toLong().also { require(it in 1000..60000) }
            val shots = if (photo == null) 0 else args.getString("shots", "0").toInt().also { require(it in 0..5) }
            snapshot("$name-0", dual)
            var count = 0
            while (now() - begin < duration) {
                cool()
                if (count < shots && now() - begin >= duration * (count + 1) / (shots + 1)) {
                    shoot(s, requireNotNull(photo), "$name-${count++}")
                }
                Thread.sleep(50)
            }
            val end = now()
            val changes = synchronized(ticks) { ticks.drop(start) }
            val gap = (listOf(begin) + changes + end).zipWithNext { a, b -> b - a }.max()
            val result = checkNotNull(last.get())
            log("$name ms=${end-begin} main=${screen.frames-frames} corner=${changes.size} gapMs=$gap " +
                "active=${result[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]} ${describe(result)} " +
                "physical=${result.physicalCameraTotalResults.mapValues { describe(it.value) }} heat=${power.currentThermalStatus}")
            if (burst) log("overview=${describe(requireNotNull(other.get()))}")
            snapshot("$name-1", dual)
            check(screen.frames - frames > 5 && (!dual || changes.size > 5)) { "missing live frames" }
            check(count == shots)
        } finally {
            s.close()
        }
    }

    private fun shoot(s: CameraCaptureSession, reader: ImageReader, name: String) {
        val bytes = CompletableFuture<ByteArray>()
        val result = CompletableFuture<TotalCaptureResult>()
        reader.setOnImageAvailableListener({ source ->
            source.acquireNextImage()?.use { image ->
                val data = image.planes[0].buffer
                bytes.complete(ByteArray(data.remaining()).also { data.get(it) })
            }
        }, worker)
        val q = s.device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            set(Q.CONTROL_ZOOM_RATIO, 30f)
            set(Q.JPEG_QUALITY, 100.toByte())
            set(Q.JPEG_ORIENTATION, manager.getCameraCharacteristics(s.device.id)[C.SENSOR_ORIENTATION])
        }.build()
        val pressed = now()
        var started = 0L
        s.capture(q, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureStarted(s: CameraCaptureSession, q: Q, t: Long, n: Long) { started = now() }
            override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) { result.complete(r) }
            override fun onCaptureFailed(s: CameraCaptureSession, q: Q, f: CaptureFailure) {
                result.completeExceptionally(IllegalStateException("still failed ${f.reason}"))
            }
        }, worker)
        val r = result.get(6, SECONDS)
        val jpeg = bytes.get(6, SECONDS)
        log("shot=$name start=${started-pressed} received=${now()-pressed} active=${r[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]} ${describe(r)}")
        File(output, "$name.jpg").writeBytes(jpeg)
    }

    @Test fun direct() {
        assumeTrue(args.getString("liveProbe") == "yes" && Build.VERSION.SDK_INT >= 34)
        output = File(context.cacheDir, "live-${now()}").apply { check(mkdir()) }
        val thread = HandlerThread("DirectZoom").apply { start() }
        worker = Handler(thread.looper)
        try {
            cool()
            val logical = manager.cameraIdList.first {
                val c = manager.getCameraCharacteristics(it)
                c[C.LENS_FACING] == C.LENS_FACING_BACK && c.physicalCameraIds.isNotEmpty() &&
                    (c[C.CONTROL_ZOOM_RATIO_RANGE]?.upper ?: 0f) >= 30f
            }
            val c = manager.getCameraCharacteristics(logical)
            val lenses = c.physicalCameraIds.associateWith { manager.getCameraCharacteristics(it) }
            val main = args.getString("mainId") ?: lenses.maxBy { it.value[C.SENSOR_INFO_PHYSICAL_SIZE]!!.width }.key
            val tele = args.getString("teleId") ?: lenses.maxBy {
                it.value[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]!!.max() / it.value[C.SENSOR_INFO_PHYSICAL_SIZE]!!.width
            }.key
            require(tele in lenses)
            log("logical=$logical main=$main tele=$tele zoomKey=${c.availablePhysicalCameraRequestKeys?.contains(Q.CONTROL_ZOOM_RATIO)}")
            for ((id, lens) in lenses) log("id=$id mm=${lens[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList()} " +
                "sensor=${lens[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE]} range=${lens[C.CONTROL_ZOOM_RATIO_RANGE]}")
            val map = requireNotNull(c[C.SCALER_STREAM_CONFIGURATION_MAP])
            val hdr = map.getOutputSizes(ImageFormat.JPEG_R)?.filter { it.width * 3 / 4 in it.height-32..it.height+32 }
                ?.maxByOrNull { it.width }
            log("hdr=$hdr")
            ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    screen = activity
                    inset = TextureView(activity)
                    val parent = activity.inset.parent as FrameLayout
                    parent.addView(inset, activity.inset.layoutParams)
                    inset.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
                        override fun onSurfaceTextureUpdated(t: SurfaceTexture) { synchronized(ticks) { ticks.add(now()) } }
                    }
                }
                inst.waitForIdleSync()
                val deadline = now() + 3000
                while (!screen.live.isAvailable || !inset.isAvailable) {
                    check(now() < deadline)
                    Thread.sleep(20)
                }
                val results = mutableListOf<Boolean>()
                for (name in args.getString("cases", "tele-hdr,main-hdr").split(",")) {
                    cool()
                    require(name.matches(Regex("(tele|main|single|burst)-(hdr|none|jpeg)")))
                    val id = when (name.substringBefore('-')) {
                        "tele" -> tele
                        "main" -> main
                        else -> null
                    }
                    val large = previewSize(c, args.getString("width", "1600").toInt())
                    val small = previewSize(lenses[id] ?: c, args.getString("small", "640").toInt())
                    log("begin=$name preview=$large corner=$small")
                    results += runCatching {
                        val photo = when (name.substringAfter('-')) {
                            "hdr" -> ImageReader.newInstance(requireNotNull(hdr).width, hdr.height, ImageFormat.JPEG_R, 2)
                            "jpeg" -> ImageReader.newInstance(requireNotNull(hdr).width, hdr.height, ImageFormat.JPEG, 2)
                            else -> null
                        }
                        val big = viewSurface(screen.live, large)
                        val corner = viewSurface(inset, small)
                        try {
                            open(logical).use { device ->
                                measure(device, id, name, big, corner, photo, args.getString("override", "yes") == "yes")
                            }
                        } finally {
                            big.release()
                            corner.release()
                            photo?.close()
                        }
                    }.onFailure { log("error $name ${it.cause ?: it}") }.isSuccess
                    Thread.sleep(350)
                }
                cool()
                check(results.all { it }) { "One or more configurations failed, see result.txt" }
            }
        } finally {
            thread.quitSafely()
            log("end heat=${power.currentThermalStatus}")
        }
    }
}
