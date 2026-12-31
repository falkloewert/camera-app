package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime as now
import android.util.Range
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.Locale
import kotlin.math.abs
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Isolated follow-up probes for #380/#382. Test APK only, no photo app integration. */
class ZoomFollowupTest {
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
    private val cornerTicks = java.util.Collections.synchronizedList(mutableListOf<Long>())
    private val battery = context.getSystemService(BatteryManager::class.java)

    @Synchronized private fun log(message: String) {
        File(output, "result.txt").appendText("${now()} $message\n")
        android.util.Log.i("FollowUp380", message)
    }

    private fun batteryTemp(): Int? = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
    }.getOrNull()

    private fun thermalText(): String {
        val headroom = runCatching { power.getThermalHeadroom(0) }.getOrNull()
        val capacity = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull()
        val current = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull()
        return "heat=${power.currentThermalStatus} temp=${batteryTemp()} headroom=$headroom " +
            "battery=$capacity uA=$current"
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
        .minBy { abs(it.width - goal) }

    private fun hdrSize(c: C): Size = requireNotNull(c[C.SCALER_STREAM_CONFIGURATION_MAP])
        .getOutputSizes(ImageFormat.JPEG_R)?.filter { it.width * 3 / 4 in it.height - 32..it.height + 32 }
        ?.maxByOrNull { it.width } ?: error("JPEG_R unavailable")

    private fun describe(r: R) = "z=${r[R.CONTROL_ZOOM_RATIO]} crop=${r[R.SCALER_CROP_REGION]} " +
        "mm=${r[R.LENS_FOCAL_LENGTH]} iso=${r[R.SENSOR_SENSITIVITY]} ns=${r[R.SENSOR_EXPOSURE_TIME]} " +
        "af=${r[R.CONTROL_AF_STATE]} ae=${r[R.CONTROL_AE_STATE]} awb=${r[R.CONTROL_AWB_STATE]} " +
        "focus=${r[R.LENS_FOCUS_DISTANCE]} active=${r[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]}"

    private fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val deadline = now() + timeoutMs
        while (!condition()) {
            check(now() < deadline) { "Timeout: $what" }
            Thread.sleep(10)
        }
    }

    private fun prepareActivity(scenario: ActivityScenario<ZoomProbeActivity>) {
        scenario.onActivity { activity ->
            screen = activity
            inset = TextureView(activity)
            val parent = activity.inset.parent as FrameLayout
            parent.addView(inset, activity.inset.layoutParams)
            inset.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(t: SurfaceTexture) { cornerTicks.add(now()) }
            }
        }
        inst.waitForIdleSync()
        waitFor(3000, "textures") { screen.live.isAvailable && inset.isAvailable }
    }

    private fun cornerTimes(): List<Long> = synchronized(cornerTicks) { cornerTicks.toList() }

    private data class Setup(val logical: String, val main: String, val tele: String, val c: C)

    private fun setup(): Setup {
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
        log("logical=$logical main=$main tele=$tele " +
            "fpsRanges=${c[C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.joinToString { "${it.lower}-${it.upper}" }} " +
            "zoomRange=${c[C.CONTROL_ZOOM_RATIO_RANGE]}")
        for ((id, lens) in lenses) log("id=$id mm=${lens[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList()} " +
            "sensor=${lens[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE]} range=${lens[C.CONTROL_ZOOM_RATIO_RANGE]}")
        return Setup(logical, main, tele, c)
    }

    private fun previewRequest(device: CameraDevice, surface: Surface, zoom: Float, tag: Any? = null): Q {
        return device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            set(Q.CONTROL_ZOOM_RATIO, zoom)
            if (tag != null) setTag(tag)
        }.build()
    }

    private fun stillRequest(device: CameraDevice, surface: Surface, orientation: Int): Q {
        return device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(surface)
            set(Q.CONTROL_ZOOM_RATIO, 30f)
            set(Q.JPEG_QUALITY, 100.toByte())
            set(Q.JPEG_ORIENTATION, orientation)
        }.build()
    }

    private fun installImageListener(reader: ImageReader, pending: AtomicReference<CompletableFuture<ByteArray>?>) {
        reader.setOnImageAvailableListener({ source ->
            source.acquireNextImage()?.use { image ->
                val data = image.planes[0].buffer
                val bytes = ByteArray(data.remaining()).also { data.get(it) }
                pending.get()?.complete(bytes)
            }
        }, worker)
    }

    private data class Shot(val bytes: ByteArray, val started: Long, val completed: Long, val received: Long,
                            val result: TotalCaptureResult)

    private fun shoot(device: CameraDevice, s: CameraCaptureSession, reader: ImageReader,
                      pending: AtomicReference<CompletableFuture<ByteArray>?>, orientation: Int,
                      onStarted: (() -> Unit)? = null): Shot {
        val bytesFuture = CompletableFuture<ByteArray>()
        pending.set(bytesFuture)
        val resultFuture = CompletableFuture<TotalCaptureResult>()
        val q = stillRequest(device, reader.surface, orientation)
        val pressed = now()
        var started = 0L
        var completed = 0L
        s.capture(q, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureStarted(s: CameraCaptureSession, q: Q, t: Long, n: Long) {
                started = now()
                onStarted?.invoke()
            }
            override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                completed = now()
                resultFuture.complete(r)
            }
            override fun onCaptureFailed(s: CameraCaptureSession, q: Q, f: CaptureFailure) {
                resultFuture.completeExceptionally(IllegalStateException(
                    "still failed reason=${f.reason} wasImageCaptured=${f.wasImageCaptured()}"))
            }
        }, worker)
        return try {
            val r = resultFuture.get(8, SECONDS)
            val jpeg = bytesFuture.get(8, SECONDS)
            Shot(jpeg, started - pressed, completed - pressed, now() - pressed, r)
        } finally {
            pending.set(null)
        }
    }

    @Test fun quality() {
        assumeTrue(args.getString("followup") == "quality")
        output = File(context.cacheDir, "followup-quality-${now()}").apply { check(mkdir()) }
        val order = args.getString("order", "DLLD")
        require(order.isNotEmpty() && order.all { it in "DL" })
        val settle = args.getString("settleMs", "900").toLong()
        val warmup = args.getString("warmupMs", "1500").toLong()
        val thread = HandlerThread("FollowUp").apply { start() }
        worker = Handler(thread.looper)
        try {
            ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
                prepareActivity(scenario)
                val info = setup()
                val lenses = info.c.physicalCameraIds.associateWith { manager.getCameraCharacteristics(it) }
                val hdr = hdrSize(info.c)
                val large = previewSize(info.c, args.getString("width", "1600").toInt())
                val small = previewSize(lenses[info.tele] ?: info.c, args.getString("small", "640").toInt())
                log("quality order=$order settle=$settle hdr=$hdr preview=$large corner=$small ${thermalText()}")
                val photo = ImageReader.newInstance(hdr.width, hdr.height, ImageFormat.JPEG_R, 3)
                val pending = AtomicReference<CompletableFuture<ByteArray>?>(null)
                installImageListener(photo, pending)
                val big = viewSurface(screen.live, large)
                val corner = viewSurface(inset, small)
                try {
                    open(info.logical).use { device ->
                        val configs = listOf(OutputConfiguration(big), OutputConfiguration(corner),
                            OutputConfiguration(photo.surface))
                        val s = session(device, configs)
                        try {
                            val mainReq = previewRequest(device, big, 30f)
                            val overReq = previewRequest(device, corner, 12f, "overview")
                            val lastMain = AtomicReference<TotalCaptureResult?>(null)
                            val lastOver = AtomicReference<TotalCaptureResult?>(null)
                            val previewCb = object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                                    if (q.tag == "overview") lastOver.set(r) else lastMain.set(r)
                                }
                                override fun onCaptureFailed(s: CameraCaptureSession, q: Q, f: CaptureFailure) {
                                    log("preview failed reason=${f.reason}")
                                }
                            }
                            fun setVariant(variant: Char) {
                                if (variant == 'D') s.setRepeatingRequest(mainReq, previewCb, worker)
                                else s.setRepeatingBurst(listOf(mainReq, mainReq, mainReq, overReq), previewCb, worker)
                            }
                            val orientation = requireNotNull(
                                manager.getCameraCharacteristics(info.logical)[C.SENSOR_ORIENTATION])
                            setVariant('D')
                            waitFor(5000, "first preview") { lastMain.get() != null }
                            Thread.sleep(warmup)
                            var completed = 0
                            var failed = 0
                            for ((index, variant) in order.withIndex()) {
                                if (power.currentThermalStatus != PowerManager.THERMAL_STATUS_NONE) {
                                    log("quality stop thermal=${power.currentThermalStatus} after=$completed")
                                    break
                                }
                                val thermalBefore = power.currentThermalStatus
                                setVariant(variant)
                                val mainBefore = screen.mainTimes().size
                                val cornerBefore = cornerTimes().size
                                val overBefore = lastOver.get()?.frameNumber ?: -1
                                Thread.sleep(settle)
                                if (variant == 'L') {
                                    val deadline = now() + 1000
                                    while ((lastOver.get()?.frameNumber ?: -1) == overBefore && now() < deadline) Thread.sleep(10)
                                }
                                val mainUpdates = screen.mainTimes().size - mainBefore
                                val cornerUpdates = cornerTimes().size - cornerBefore
                                val name = "$index$variant"
                                try {
                                    val shot = shoot(device, s, photo, pending, orientation)
                                    File(output, "$name.jpg").writeBytes(shot.bytes)
                                    val r = shot.result
                                    log("quality shot=$index variant=$variant file=$name.jpg bytes=${shot.bytes.size} " +
                                        "start=${shot.started} completed=${shot.completed} received=${shot.received} " +
                                        "thermalBefore=$thermalBefore ${thermalText()} mainUpdates=$mainUpdates cornerUpdates=$cornerUpdates " +
                                        "result=[${describe(r)}] preview=[${lastMain.get()?.let(::describe)}] " +
                                        "overview=[${lastOver.get()?.let(::describe)}]")
                                    completed++
                                } catch (e: Exception) {
                                    failed++
                                    log("quality shot=$index variant=$variant FAILED ${e.cause ?: e} thermalBefore=$thermalBefore ${thermalText()}")
                                }
                            }
                            log("quality summary completed=$completed failed=$failed order=$order ${thermalText()}")
                            check(completed > 0) { "No quality shots captured" }
                        } finally {
                            s.close()
                        }
                    }
                } finally {
                    big.release()
                    corner.release()
                    photo.close()
                }
            }
        } finally {
            thread.quitSafely()
            log("end ${thermalText()}")
        }
    }

    private fun writeTimes(path: String, begin: Long, times: List<Long>) {
        File(output, path).writeText(times.joinToString("\n") { (it - begin).toString() } + "\n")
    }

    private fun gapStats(begin: Long, end: Long, times: List<Long>): String {
        val sorted = times.sorted()
        val edges = listOf(begin) + sorted + listOf(end)
        val gaps = edges.zipWithNext { a, b -> b - a }.sorted()
        val intervals = sorted.zipWithNext { a, b -> b - a }.sorted()
        fun p95(list: List<Long>): Long = if (list.isEmpty()) 0 else list[minOf(list.size - 1, (list.size * 0.95).toInt())]
        return "n=${sorted.size} maxGap=${gaps.lastOrNull() ?: 0} p95Gap=${p95(gaps)} " +
            "maxInterval=${intervals.lastOrNull() ?: 0} p95Interval=${p95(intervals)}"
    }

    @Test fun splits() {
        assumeTrue(args.getString("followup") == "splits")
        output = File(context.cacheDir, "followup-splits-${now()}").apply { check(mkdir()) }
        val patterns = args.getString("patterns", "3:1,2:1,1:1,simul").split(",")
        val window = args.getString("ms", "4000").toLong()
        val exposureNs = args.getString("exposureNs", "0").toLong()
        val iso = args.getString("iso", "0").toInt()
        val warmup = args.getString("warmupMs", "1200").toLong()
        val thread = HandlerThread("FollowUp").apply { start() }
        worker = Handler(thread.looper)
        try {
            ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
                prepareActivity(scenario)
                val info = setup()
                val lenses = info.c.physicalCameraIds.associateWith { manager.getCameraCharacteristics(it) }
                val hdr = hdrSize(info.c)
                val large = previewSize(info.c, args.getString("width", "1600").toInt())
                val small = previewSize(lenses[info.tele] ?: info.c, args.getString("small", "640").toInt())
                log("splits patterns=$patterns ms=$window hdr=$hdr preview=$large corner=$small ${thermalText()}")
                val photo = ImageReader.newInstance(hdr.width, hdr.height, ImageFormat.JPEG_R, 2)
                val big = viewSurface(screen.live, large)
                val corner = viewSurface(inset, small)
                try {
                    open(info.logical).use { device ->
                        val configs = listOf(OutputConfiguration(big), OutputConfiguration(corner),
                            OutputConfiguration(photo.surface))
                        val s = session(device, configs)
                        try {
                            val lastMain = AtomicReference<TotalCaptureResult?>(null)
                            val lastOver = AtomicReference<TotalCaptureResult?>(null)
                            val failures = AtomicInteger(0)
                            val previewCb = object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                                    if (q.tag == "overview") lastOver.set(r) else lastMain.set(r)
                                }
                                override fun onCaptureFailed(s: CameraCaptureSession, q: Q, f: CaptureFailure) {
                                    failures.incrementAndGet()
                                }
                            }
                            fun request(surface: Surface, zoom: Float, tag: Any?, fps: Int?): Q {
                                return device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(surface)
                                    set(Q.CONTROL_ZOOM_RATIO, zoom)
                                    if (tag != null) setTag(tag)
                                    if (fps != null) set(Q.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
                                    if (exposureNs > 0 && iso > 0) {
                                        set(Q.CONTROL_AE_MODE, Q.CONTROL_AE_MODE_OFF)
                                        set(Q.SENSOR_EXPOSURE_TIME, exposureNs)
                                        set(Q.SENSOR_SENSITIVITY, iso)
                                    }
                                }.build()
                            }
                            for (pattern in patterns) {
                                if (power.currentThermalStatus != PowerManager.THERMAL_STATUS_NONE) {
                                    log("split stop thermal=${power.currentThermalStatus} before=$pattern")
                                    break
                                }
                                val spec = pattern.substringBefore("@")
                                val fps = pattern.substringAfter("@", "").toIntOrNull()
                                val mainReq: Q
                                val overReq: Q
                                try {
                                    mainReq = request(big, 30f, null, fps)
                                    overReq = request(corner, 12f, "overview", fps)
                                } catch (e: Exception) {
                                    log("split=$pattern request setup failed ${e.cause ?: e} ${thermalText()}")
                                    break
                                }
                                val similarBefore = screen.mainTimes().size
                                val cornerBefore = cornerTimes().size
                                val failBefore = failures.get()
                                try {
                                    when (spec) {
                                        "3:1" -> s.setRepeatingBurst(listOf(mainReq, mainReq, mainReq, overReq), previewCb, worker)
                                        "2:1" -> s.setRepeatingBurst(listOf(mainReq, mainReq, overReq), previewCb, worker)
                                        "1:1" -> s.setRepeatingBurst(listOf(mainReq, overReq), previewCb, worker)
                                        "simul" -> {
                                            val both = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(big)
                                                addTarget(corner)
                                                set(Q.CONTROL_ZOOM_RATIO, 30f)
                                                if (fps != null) set(Q.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
                                                if (exposureNs > 0 && iso > 0) {
                                                    set(Q.CONTROL_AE_MODE, Q.CONTROL_AE_MODE_OFF)
                                                    set(Q.SENSOR_EXPOSURE_TIME, exposureNs)
                                                    set(Q.SENSOR_SENSITIVITY, iso)
                                                }
                                            }.build()
                                            s.setRepeatingRequest(both, previewCb, worker)
                                        }
                                        else -> error("Unknown split $pattern")
                                    }
                                } catch (e: Exception) {
                                    log("split=$pattern request failed ${e.cause ?: e} ${thermalText()}")
                                    continue
                                }
                                val deadline = now() + 3000
                                Thread.sleep(warmup)
                                while (screen.mainTimes().size == similarBefore && now() < deadline) Thread.sleep(10)
                                if (spec != "simul") {
                                    while (cornerTimes().size == cornerBefore && now() < deadline) Thread.sleep(10)
                                }
                                val mainStart = screen.mainTimes().size
                                val cornerStart = cornerTimes().size
                                val begin = now()
                                Thread.sleep(window)
                                val end = now()
                                val mainTimes = screen.mainTimes().drop(mainStart)
                                val cornerTimes = cornerTimes().drop(cornerStart)
                                val safe = pattern.replace(Regex("[^A-Za-z0-9]+"), "_")
                                writeTimes("split-${safe}-main.txt", begin, mainTimes)
                                writeTimes("split-${safe}-corner.txt", begin, cornerTimes)
                                val mainStats = gapStats(begin, end, mainTimes)
                                val cornerStats = gapStats(begin, end, cornerTimes)
                                log("split=$pattern ms=${end - begin} main=${mainTimes.size} corner=${cornerTimes.size} " +
                                    "mainFps=${String.format(Locale.US, "%.2f", mainTimes.size * 1000.0 / (end - begin))} " +
                                    "cornerFps=${String.format(Locale.US, "%.2f", cornerTimes.size * 1000.0 / (end - begin))} " +
                                    "main[$mainStats] corner[$cornerStats] failures=${failures.get() - failBefore} " +
                                    "exposureNs=$exposureNs iso=$iso " +
                                    "${thermalText()} lastMain=[${lastMain.get()?.let(::describe)}] " +
                                    "lastOver=[${lastOver.get()?.let(::describe)}]")
                            }
                        } finally {
                            s.close()
                        }
                    }
                } finally {
                    big.release()
                    corner.release()
                    photo.close()
                }
            }
        } finally {
            thread.quitSafely()
            log("end ${thermalText()}")
        }
    }

    @Test fun align() {
        assumeTrue(args.getString("followup") == "align")
        output = File(context.cacheDir, "followup-align-${now()}").apply { check(mkdir()) }
        val pairs = args.getString("pairs", "10").toInt()
        val interval = args.getString("intervalMs", "300").toLong()
        val split = args.getString("split", "1:1")
        val thread = HandlerThread("FollowUp").apply { start() }
        worker = Handler(thread.looper)
        try {
            ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
                prepareActivity(scenario)
                val info = setup()
                val lenses = info.c.physicalCameraIds.associateWith { manager.getCameraCharacteristics(it) }
                val hdr = hdrSize(info.c)
                val large = previewSize(info.c, args.getString("width", "1600").toInt())
                val small = previewSize(lenses[info.tele] ?: info.c, args.getString("small", "640").toInt())
                log("align pairs=$pairs intervalMs=$interval split=$split hdr=$hdr preview=$large corner=$small ${thermalText()}")
                val photo = ImageReader.newInstance(hdr.width, hdr.height, ImageFormat.JPEG_R, 2)
                val big = viewSurface(screen.live, large)
                val corner = viewSurface(inset, small)
                try {
                    open(info.logical).use { device ->
                        val configs = listOf(OutputConfiguration(big), OutputConfiguration(corner),
                            OutputConfiguration(photo.surface))
                        val s = session(device, configs)
                        try {
                            val mainReq = previewRequest(device, big, 30f)
                            val overReq = previewRequest(device, corner, 12f, "overview")
                            val lastMain = AtomicReference<TotalCaptureResult?>(null)
                            val lastOver = AtomicReference<TotalCaptureResult?>(null)
                            val previewCb = object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                                    if (q.tag == "overview") lastOver.set(r) else lastMain.set(r)
                                }
                            }
                            if (split == "2:1") s.setRepeatingBurst(listOf(mainReq, mainReq, overReq), previewCb, worker)
                            else s.setRepeatingBurst(listOf(mainReq, overReq), previewCb, worker)
                            waitFor(5000, "first align frames") { lastMain.get() != null && lastOver.get() != null }
                            Thread.sleep(1000)
                            for (i in 0 until pairs) {
                                if (power.currentThermalStatus != PowerManager.THERMAL_STATUS_NONE) {
                                    log("align stop thermal=${power.currentThermalStatus} at=$i")
                                    break
                                }
                                var bigBitmap: Bitmap? = null
                                var smallBitmap: Bitmap? = null
                                val t = now()
                                inst.runOnMainSync {
                                    bigBitmap = screen.live.getBitmap(640, 480)
                                    smallBitmap = inset.getBitmap(640, 480)
                                }
                                File(output, "pair$i-main.png").outputStream().use {
                                    requireNotNull(bigBitmap).compress(Bitmap.CompressFormat.PNG, 100, it)
                                }
                                File(output, "pair$i-corner.png").outputStream().use {
                                    requireNotNull(smallBitmap).compress(Bitmap.CompressFormat.PNG, 100, it)
                                }
                                log("pair=$i sampledAt=$t mainFrames=${screen.frames} cornerFrames=${cornerTimes().size} " +
                                    "lastMain=[${lastMain.get()?.let(::describe)}] lastOver=[${lastOver.get()?.let(::describe)}]")
                                Thread.sleep(interval)
                            }
                            log("align done pairs=$pairs ${thermalText()}")
                        } finally {
                            s.close()
                        }
                    }
                } finally {
                    big.release()
                    corner.release()
                    photo.close()
                }
            }
        } finally {
            thread.quitSafely()
            log("end ${thermalText()}")
        }
    }

    @Test fun heat() {
        assumeTrue(args.getString("followup") == "heat")
        output = File(context.cacheDir, "followup-heat-${now()}").apply { check(mkdir()) }
        val mode = args.getString("mode", "L")
        val ms = args.getString("ms", "60000").toLong()
        val shotAt = args.getString("shotAt", "-1").toLong()
        val stopAfterShot = args.getString("stopAfterShot", "no") == "yes"
        val thread = HandlerThread("FollowUp").apply { start() }
        worker = Handler(thread.looper)
        try {
            ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
                prepareActivity(scenario)
                val info = setup()
                val lenses = info.c.physicalCameraIds.associateWith { manager.getCameraCharacteristics(it) }
                val hdr = hdrSize(info.c)
                val large = previewSize(info.c, args.getString("width", "1600").toInt())
                val small = previewSize(lenses[info.tele] ?: info.c, args.getString("small", "640").toInt())
                log("heat start mode=$mode ms=$ms shotAt=$shotAt stopAfterShot=$stopAfterShot " +
                    "hdr=$hdr preview=$large corner=$small ${thermalText()}")
                val photo = ImageReader.newInstance(hdr.width, hdr.height, ImageFormat.JPEG_R, 2)
                val pending = AtomicReference<CompletableFuture<ByteArray>?>(null)
                installImageListener(photo, pending)
                val big = viewSurface(screen.live, large)
                val corner = viewSurface(inset, small)
                try {
                    open(info.logical).use { device ->
                        val configs = listOf(OutputConfiguration(big), OutputConfiguration(corner),
                            OutputConfiguration(photo.surface))
                        val s = session(device, configs)
                        var closedSession = false
                        try {
                            val lastMain = AtomicReference<TotalCaptureResult?>(null)
                            val lastOver = AtomicReference<TotalCaptureResult?>(null)
                            val previewCb = object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(s: CameraCaptureSession, q: Q, r: TotalCaptureResult) {
                                    if (q.tag == "overview") lastOver.set(r) else lastMain.set(r)
                                }
                            }
                            val mainReq = previewRequest(device, big, 30f)
                            val overReq = previewRequest(device, corner, 12f, "overview")
                            fun startLoad() {
                                when (mode) {
                                    "D" -> s.setRepeatingRequest(mainReq, previewCb, worker)
                                    "L" -> s.setRepeatingBurst(listOf(mainReq, mainReq, mainReq, overReq), previewCb, worker)
                                    "2:1" -> s.setRepeatingBurst(listOf(mainReq, mainReq, overReq), previewCb, worker)
                                    "1:1" -> s.setRepeatingBurst(listOf(mainReq, overReq), previewCb, worker)
                                    "simul" -> {
                                        val both = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(big)
                                            addTarget(corner)
                                            set(Q.CONTROL_ZOOM_RATIO, 30f)
                                        }.build()
                                        s.setRepeatingRequest(both, previewCb, worker)
                                    }
                                    else -> error("Unknown heat mode $mode")
                                }
                            }
                            startLoad()
                            waitFor(5000, "first heat preview") { lastMain.get() != null }
                            Thread.sleep(700)
                            val orientation = requireNotNull(
                                manager.getCameraCharacteristics(info.logical)[C.SENSOR_ORIENTATION])
                            val begin = now()
                            var lastMainCount = screen.frames
                            var lastCornerCount = cornerTimes().size
                            var shotDone = false
                            var overviewStopped = false
                            var extraStopped = false
                            while (now() - begin < ms) {
                                Thread.sleep(1000)
                                val elapsed = now() - begin
                                val mainCount = screen.frames
                                val cornerCount = cornerTimes().size
                                log("heat t=$elapsed mainFrames=${mainCount - lastMainCount} cornerFrames=${cornerCount - lastCornerCount} " +
                                    "mainTotal=$mainCount cornerTotal=$cornerCount ${thermalText()}")
                                lastMainCount = mainCount
                                lastCornerCount = cornerCount
                                if (mode != "D" && !extraStopped &&
                                    power.currentThermalStatus >= PowerManager.THERMAL_STATUS_LIGHT) {
                                    extraStopped = true
                                    log("heat stopExtraLoad t=$elapsed ${thermalText()}")
                                    runCatching { s.setRepeatingRequest(mainReq, previewCb, worker) }
                                }
                                if (shotAt >= 0 && !shotDone && elapsed >= shotAt) {
                                    shotDone = true
                                    try {
                                        val shot = shoot(device, s, photo, pending, orientation) {
                                            if (stopAfterShot && mode != "D") {
                                                overviewStopped = true
                                                worker.post { runCatching { s.setRepeatingRequest(mainReq, previewCb, worker) } }
                                            }
                                        }
                                        File(output, "heat-0L.jpg").writeBytes(shot.bytes)
                                        log("heat shotAt=$elapsed saved=yes bytes=${shot.bytes.size} start=${shot.started} " +
                                            "completed=${shot.completed} received=${shot.received} stopAfterShot=$stopAfterShot " +
                                            "overviewStopped=$overviewStopped result=[${describe(shot.result)}] ${thermalText()}")
                                    } catch (e: Exception) {
                                        log("heat shotAt=$elapsed saved=no FAILED ${e.cause ?: e} ${thermalText()}")
                                    }
                                }
                            }
                            log("heat summary mode=$mode ms=${now() - begin} shotDone=$shotDone overviewStopped=$overviewStopped " +
                                "extraStopped=$extraStopped ${thermalText()}")
                            s.close()
                            closedSession = true
                        } finally {
                            if (!closedSession) s.close()
                        }
                    }
                } finally {
                    big.release()
                    corner.release()
                    photo.close()
                }
                log("heat afterClose0 ${thermalText()}")
                Thread.sleep(5000)
                log("heat afterClose5s ${thermalText()}")
            }
        } finally {
            thread.quitSafely()
            log("end ${thermalText()}")
        }
    }
}
