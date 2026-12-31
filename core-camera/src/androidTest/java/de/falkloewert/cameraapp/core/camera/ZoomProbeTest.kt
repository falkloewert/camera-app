package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.TotalCaptureResult
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime as now
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.falkloewert.cameraapp.core.camera.capability.CameraXCapabilityScanner
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS

private const val TAG = "Zoom380"
private const val WIDE = 12f
private const val TELE = 30f
private const val SCALE = TELE / WIDE

// Standalone test APK only. The thumbnail reads the same texture as the large view.
class ZoomProbeActivity : Activity() {
    lateinit var live: TextureView
    lateinit var inset: ImageView
    @Volatile var updates = 0
    @Volatile var frames = 0
    val frameTimes = java.util.Collections.synchronizedList(mutableListOf<Long>())
    var wide = false
    private var last = 0L
    private val stroke = Paint().apply {
        color = Color.YELLOW
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val width = resources.displayMetrics.widthPixels
        live = TextureView(this)
        inset = ImageView(this)
        val frame = FrameLayout(this)
        frame.addView(live, FrameLayout.LayoutParams(width, width * 4 / 3))
        frame.addView(inset, FrameLayout.LayoutParams(width / 4, width / 3))
        setContentView(FrameLayout(this).apply {
            keepScreenOn = true
            addView(frame, FrameLayout.LayoutParams(width, width * 4 / 3, Gravity.CENTER))
        })
        window.attributes = window.attributes.apply { screenBrightness = 0.5f }
        live.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {
                frames++
                frameTimes.add(now())
                if (!wide || now() - last < 80) return
                last = now()
                val bitmap = live.getBitmap(240, 320) ?: return
                Canvas(bitmap).drawRect(72f, 96f, 168f, 224f, stroke)
                inset.setImageBitmap(bitmap)
                updates++
            }
        }
    }

    fun showWide(enabled: Boolean) {
        wide = enabled
        live.scaleX = if (enabled) SCALE else 1f
        live.scaleY = live.scaleX
        if (!enabled) inset.setImageDrawable(null)
    }

    fun mainTimes(): List<Long> = synchronized(frameTimes) { frameTimes.toList() }
}

/** #380. Manual only, on a fixed detailed target. No media store writes or fallback to JPEG. */
class ZoomProbeTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val power = context.getSystemService(PowerManager::class.java)
    private lateinit var screen: ZoomProbeActivity
    private lateinit var camera: Camera
    private lateinit var capture: ImageCapture
    @Volatile private var preview: TotalCaptureResult? = null
    @Volatile private var still: TotalCaptureResult? = null
    @Volatile private var started = 0L
    private val observer = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            if (r[R.CONTROL_CAPTURE_INTENT] == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) {
                still = r
            } else preview = r
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = now() + 5000
        while (!condition()) {
            check(now() < deadline) { "Timeout, last preview: ${preview?.describe()}" }
            Thread.sleep(5)
        }
    }

    private fun TotalCaptureResult.describe() =
        "zoom=${get(R.CONTROL_ZOOM_RATIO)} lens=${get(R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)} " +
            "mm=${get(R.LENS_FOCAL_LENGTH)} af=${get(R.CONTROL_AF_STATE)} ae=${get(R.CONTROL_AE_STATE)} " +
            "awb=${get(R.CONTROL_AWB_STATE)} focus=${get(R.LENS_FOCUS_DISTANCE)} iso=${get(R.SENSOR_SENSITIVITY)} " +
            "ns=${get(R.SENSOR_EXPOSURE_TIME)}"

    private fun zoom(to: Float) {
        val before = preview?.frameNumber ?: -1
        camera.cameraControl.setZoomRatio(to).get(5, SECONDS)
        waitFor { preview?.let { it.frameNumber > before && it[R.CONTROL_ZOOM_RATIO] == to } == true }
        inst.runOnMainSync { screen.showWide(to == WIDE) }
    }

    private fun shot(index: Int, type: Char, dir: File) {
        val name = "$index$type"
        check(power.currentThermalStatus == PowerManager.THERMAL_STATUS_NONE)
        zoom(if (type == 'A') TELE else WIDE)
        val updates = screen.updates
        val frames = screen.frames
        Thread.sleep(1200)
        if (type != 'A') check(screen.updates > updates)
        val before = checkNotNull(preview)
        val view = arrayOfNulls<Bitmap>(1)
        inst.runOnMainSync { view[0] = screen.live.getBitmap(720, 960) }
        val count = screen.frames - frames
        val thumbs = screen.updates - updates
        val out = File(dir, "$name.jpg")
        val opts = ImageCapture.OutputFileOptions.Builder(out).build()
        val saved = CompletableFuture<Long>()
        still = null
        started = 0
        val pressed = now()
        if (type != 'A') zoom(TELE)
        val switched = now()
        if (type == 'C') Thread.sleep(500)
        val ready = checkNotNull(preview)
        check(ready[R.CONTROL_ZOOM_RATIO] == TELE)
        capture.takePicture(opts, context.mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() { started = now() }
            override fun onImageSaved(result: ImageCapture.OutputFileResults) { saved.complete(now()) }
            override fun onError(error: ImageCaptureException) { saved.completeExceptionally(error) }
        })
        val end = saved.get(12, SECONDS)
        if (type != 'A') zoom(WIDE)
        val back = now()
        Log.i(TAG, "$name frames=$count thumbs=$thumbs switch=${switched-pressed} " +
            "start=${if (started > 0) started-pressed else -1} save=${end-pressed} return=${back-pressed} " +
            "thermal=${power.currentThermalStatus} before=${before.describe()} ready=${ready.describe()} still=${still?.describe()}")
        File(dir, "result.txt").appendText("${now()} $name frames=$count thumbs=$thumbs switch=${switched-pressed} " +
            "start=${if (started > 0) started-pressed else -1} save=${end-pressed} return=${back-pressed} " +
            "thermal=${power.currentThermalStatus} before=${before.describe()} ready=${ready.describe()} still=${still?.describe()}\n")
        still?.let { check(it[R.CONTROL_ZOOM_RATIO] == TELE) }
        File(dir, "$name.png").outputStream().use { checkNotNull(view[0]).compress(Bitmap.CompressFormat.PNG, 100, it) }
        check(power.currentThermalStatus == PowerManager.THERMAL_STATUS_NONE)
    }

    @Test fun compare() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("zoomProbe") == "yes")
        val scan = runBlocking { CameraXCapabilityScanner.scanFast(context) }
        val provider = requireNotNull(scan.provider)
        val state = CameraUiState()
        val plan = bindPlan(state, scan.capabilities, 1, false)
        check(plan.ultraHdr && !plan.night && !plan.dual && plan.photoSize == null)
        val cases = BoundUseCases({ null }, { error("No video") }, { observer }, { _, _, _ -> plan })
        val dir = File(context.cacheDir, "probe-${now()}").apply { check(mkdir()) }
        Log.i(TAG, "output=${dir.name}")
        ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
            scenario.onActivity { screen = it }
            inst.waitForIdleSync()
            waitFor { screen.live.isAvailable }
            try {
                scenario.onActivity {
                    val surfaceProvider = Preview.SurfaceProvider { request ->
                        val size = request.resolution
                        Log.i(TAG, "preview=$size")
                        val texture = checkNotNull(screen.live.surfaceTexture)
                        texture.setDefaultBufferSize(size.width, size.height)
                        val surface = Surface(texture)
                        request.provideSurface(surface, context.mainExecutor) { surface.release() }
                    }
                    val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                    val target = PreviewAttachment(1, surfaceProvider, owner, null, null, null, null) { _, _ -> }
                    camera = cases.bindPhoto(provider, target, CameraSelector.DEFAULT_BACK_CAMERA, state, scan.capabilities, plan)
                    capture = checkNotNull(cases.imageCapture)
                    check(cases.ultraHdrFailed.isEmpty())
                    check(requireNotNull(camera.cameraInfo.zoomState.value).maxZoomRatio >= TELE)
                }
                zoom(WIDE)
                Thread.sleep(2000)
                Log.i(TAG, "setup=${preview?.describe()} capture=${capture.resolutionInfo?.resolution}")
                val order = args.getString("order", "ABCCBA")
                require(order.length <= 18 && order.all { it in "ABC" })
                order.forEachIndexed { index, type -> shot(index, type, dir) }
            } finally {
                inst.runOnMainSync { provider.unbindAll() }
            }
        }
    }

    private fun heatLine(deltaFrames: Int = 0): String {
        val battery = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        val headroom = runCatching { power.getThermalHeadroom(0) }.getOrNull()
        return "heat=${power.currentThermalStatus} temp=$temp headroom=$headroom frames=$deltaFrames"
    }

    @Test fun heatPreview() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("heatProbe") == "yes")
        val ms = args.getString("ms", "60000").toLong()
        val zoomRatio = args.getString("zoom", "30").toFloat()
        val dir = File(context.cacheDir, "heat-a-${now()}").apply { check(mkdir()) }
        fun logHeat(message: String) {
            File(dir, "result.txt").appendText("${now()} $message\n")
            Log.i("Heat380", message)
        }
        val scan = runBlocking { CameraXCapabilityScanner.scanFast(context) }
        val provider = requireNotNull(scan.provider)
        val state = CameraUiState()
        val plan = bindPlan(state, scan.capabilities, 1, false)
        check(plan.ultraHdr && !plan.night && !plan.dual && plan.photoSize == null)
        val cases = BoundUseCases({ null }, { error("No video") }, { observer }, { _, _, _ -> plan })
        ActivityScenario.launch(ZoomProbeActivity::class.java).use { scenario ->
            scenario.onActivity { screen = it }
            inst.waitForIdleSync()
            waitFor { screen.live.isAvailable }
            try {
                scenario.onActivity {
                    val surfaceProvider = Preview.SurfaceProvider { request ->
                        val size = request.resolution
                        val texture = checkNotNull(screen.live.surfaceTexture)
                        texture.setDefaultBufferSize(size.width, size.height)
                        val surface = Surface(texture)
                        request.provideSurface(surface, context.mainExecutor) { surface.release() }
                    }
                    val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                    val target = PreviewAttachment(1, surfaceProvider, owner, null, null, null, null) { _, _ -> }
                    camera = cases.bindPhoto(provider, target, CameraSelector.DEFAULT_BACK_CAMERA, state, scan.capabilities, plan)
                    capture = checkNotNull(cases.imageCapture)
                    check(cases.ultraHdrFailed.isEmpty())
                }
                camera.cameraControl.setZoomRatio(zoomRatio).get(5, SECONDS)
                Thread.sleep(2000)
                val begin = now()
                val frames0 = screen.frames
                logHeat("start zoom=$zoomRatio ms=$ms ${heatLine()}")
                var lastFrames = frames0
                while (now() - begin < ms) {
                    Thread.sleep(1000)
                    val delta = screen.frames - lastFrames
                    lastFrames = screen.frames
                    logHeat("t=${now() - begin} ${heatLine(delta)}")
                }
                val total = screen.frames - frames0
                logHeat("summary ms=${now() - begin} frames=$total fps=${String.format(Locale.US, "%.1f", total * 1000.0 / (now() - begin))} ${heatLine()}")
            } finally {
                inst.runOnMainSync { provider.unbindAll() }
            }
        }
        Thread.sleep(5000)
        logHeat("afterClose ${heatLine()}")
    }
}
