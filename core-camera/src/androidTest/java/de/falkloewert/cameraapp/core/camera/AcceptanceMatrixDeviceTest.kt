package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.Surface
import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors

/**
 * Hardware part of the acceptance test (scripts/acceptance/): every lens x mode x speed x zoom stop is bound,
 * captured and measured. It asserts nothing itself; it writes one JSON line of facts per combination
 * (active physical camera, file size, resolution, frame rate, brightness, sharpness) to
 * `acceptance.jsonl` in the test app's external files, and `scripts/acceptance/report.py` judges them.
 * Run only through `scripts/acceptance/run-device.sh`; it takes a few minutes on the Pixel 9 Pro.
 */
@RunWith(AndroidJUnit4::class)
class AcceptanceMatrixDeviceTest {

    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val surfaceExecutor = Executors.newSingleThreadExecutor()
    private val out = File(context.getExternalFilesDir(null), "acceptance.jsonl")

    /** `-e keep true` leaves the captures in the album "AcceptanceTest" for a look at full size. */
    private val keepFiles = InstrumentationRegistry.getArguments().getString("keep") == "true"

    private lateinit var engine: CameraXEngine
    private lateinit var owner: TestLifecycleOwner

    @Before
    fun setUp() {
        out.delete()
        onMain {
            owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
            engine = CameraXEngine(context, MediaConfig(albumName = "AcceptanceTest", fileNamePrefix = "ACC"))
        }
        waitUntil("capabilities scanned") { engine.capabilities.value.isScanned }
    }

    @After
    fun tearDown() {
        onMain {
            engine.dispatch(CameraAction.UnbindPreview)
            engine.release()
        }
        surfaceExecutor.shutdownNow()
    }

    @Test
    fun matrix() {
        val caps = engine.capabilities.value
        write(JSONObject().put("kind", "capabilities").put("value", caps.toString()))
        onMain { engine.dispatch(CameraAction.BindPreview(surfaceProvider(), owner)) }
        for (camera in caps.cameras) {
            run(camera, CaptureMode.PHOTO)
            if (camera.supportsNight) run(camera, CaptureMode.PHOTO, night = true, zooms = listOf(1f))
            run(camera, CaptureMode.VIDEO)
            camera.slowMotionRates.filter { it >= 60 }.forEach { run(camera, CaptureMode.SLOW_MOTION, fps = it) }
            if (camera.supportsTimeLapse) run(camera, CaptureMode.TIME_LAPSE, timeLapse = TIME_LAPSE_FACTOR)
        }
    }

    /** One mode on [camera], at every zoom stop the bound camera offers (or [zooms]). */
    private fun run(
        camera: CameraCapability,
        mode: CaptureMode,
        night: Boolean = false,
        fps: Int? = null,
        timeLapse: Int? = null,
        zooms: List<Float>? = null,
    ) {
        val label = JSONObject().put("lens", camera.facing.name).put("mode", mode.name).put("night", night)
            .put("fps", fps ?: JSONObject.NULL).put("timeLapse", timeLapse ?: JSONObject.NULL)
        try {
            onMain {
                engine.dispatch(CameraAction.SelectLens(camera.facing))
                engine.dispatch(CameraAction.SelectMode(mode))
                // Night only through auto night in a dark scene; the light sensor is the app's, so report it here.
                engine.dispatch(CameraAction.SetLight(if (night) LightMode.AUTO_NIGHT else LightMode.OFF))
                engine.dispatch(CameraAction.SetSceneDark(night))
                fps?.let { engine.dispatch(CameraAction.SetSlowMotionRate(it)) }
                timeLapse?.let { engine.dispatch(CameraAction.SetTimeLapseFactor(it.toDouble())) }
            }
            awaitBound(camera.facing, mode)
        } catch (t: Throwable) {
            write(JSONObject(label.toString()).put("error", "bind: ${t.message}"))
            return
        }
        val range = engine.state.value.zoomRange
        val stops = zooms ?: (listOf(range.min) + ZOOM_STOPS).filter { it in range.min..range.max }.distinct()
        for (zoom in stops) {
            val facts = JSONObject(label.toString()).put("zoom", zoom.toDouble()).put("zoomMax", range.max.toDouble())
            try {
                onMain { engine.dispatch(CameraAction.SetZoom(zoom)) }
                Thread.sleep(SETTLE_MS)
                facts.put("physicalId", engine.activePhysicalCamera.value ?: JSONObject.NULL)
                val active = camera.physicalLenses.firstOrNull { it.physicalId == engine.activePhysicalCamera.value }
                facts.put("physicalKind", active?.kind?.name ?: JSONObject.NULL)
                facts.put("physicalZoom", active?.relativeZoom?.toDouble() ?: JSONObject.NULL)
                facts.put("physicalLenses", camera.physicalLenses.joinToString { "${it.physicalId}=${it.kind}@${it.relativeZoom}" })
                // No reading at all means the session reports no capture results (high speed, extensions).
                engine.focus.value.let { af ->
                    facts.put("afMode", af?.afMode ?: JSONObject.NULL).put("afState", af?.afState ?: JSONObject.NULL)
                        .put("focusDiopters", af?.diopters?.toDouble() ?: JSONObject.NULL)
                }
                val uri = capture(mode)
                measure(uri, mode, facts)
                facts.put("uri", uri.toString())
                if (!keepFiles) runCatching { context.contentResolver.delete(uri, null, null) }
            } catch (t: Throwable) {
                facts.put("error", "${t::class.simpleName}: ${t.message}")
            }
            write(facts)
        }
    }

    private fun capture(mode: CaptureMode): Uri {
        val before = engine.state.value.resultSeq
        if (mode == CaptureMode.PHOTO) {
            onMain { engine.dispatch(CameraAction.CapturePhoto) }
        } else {
            onMain { engine.dispatch(CameraAction.StartRecording) }
            waitUntil("recording") { engine.state.value.isRecording }
            Thread.sleep(if (mode == CaptureMode.TIME_LAPSE) TIME_LAPSE_RECORD_MS else RECORD_MS)
            onMain { engine.dispatch(CameraAction.StopRecording) }
        }
        waitUntil("result", timeoutMs = 30_000) { engine.state.value.resultSeq != before && !engine.state.value.isRecording }
        val result = engine.state.value.lastResult
        check(result is CameraResult.Saved) { "not saved: $result" }
        return Uri.parse(result.uri)
    }

    private fun measure(uri: Uri, mode: CaptureMode, facts: JSONObject) {
        facts.put("bytes", context.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length })
        val frame: Bitmap?
        if (mode == CaptureMode.PHOTO) {
            context.contentResolver.openInputStream(uri)!!.use { stream ->
                val exif = ExifInterface(stream)
                facts.put("width", exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0))
                facts.put("height", exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0))
                facts.put("focalLength", exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0))
            }
            frame = context.contentResolver.openInputStream(uri)!!.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 })
            }
        } else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                fun meta(key: Int) = retriever.extractMetadata(key)
                facts.put("width", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0)
                facts.put("height", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0)
                facts.put("durationMs", meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0)
                facts.put("frames", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toInt() ?: 0)
                facts.put("captureFps", meta(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE) ?: JSONObject.NULL)
                facts.put("hasAudio", meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                val duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
                frame = retriever.getScaledFrameAtTime(duration * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)
            } finally {
                retriever.release()
            }
        }
        frame?.let {
            val (luma, sharpness) = lumaAndSharpness(it)
            facts.put("luma", luma).put("sharpness", sharpness)
        }
    }

    /** Mean luminance 0..255 and variance of the Laplacian (higher = more fine detail) of [bitmap]. */
    private fun lumaAndSharpness(bitmap: Bitmap): Pair<Double, Double> {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        val y = DoubleArray(px.size) {
            val c = px[it]
            0.299 * (c shr 16 and 0xff) + 0.587 * (c shr 8 and 0xff) + 0.114 * (c and 0xff)
        }
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (row in 1 until h - 1) for (col in 1 until w - 1) {
            val i = row * w + col
            val lap = y[i - 1] + y[i + 1] + y[i - w] + y[i + w] - 4 * y[i]
            sum += lap
            sumSq += lap * lap
            n++
        }
        val mean = sum / n
        return y.average() to (sumSq / n - mean * mean)
    }

    private fun awaitBound(facing: LensFacing, mode: CaptureMode) =
        waitUntil("bound $facing $mode", timeoutMs = 20_000) {
            val s = engine.state.value
            check(s.binding != BindingStatus.FAILED) { "bind failed: ${s.lastResult}" }
            s.binding == BindingStatus.BOUND && s.lens == facing && s.mode == mode
        }

    private fun write(json: JSONObject) = out.appendText(json.toString() + "\n")

    /** Preview target without a view: a detached SurfaceTexture swallows the frames. */
    private fun surfaceProvider() = Preview.SurfaceProvider { request ->
        val texture = SurfaceTexture(0)
        texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
        texture.detachFromGLContext()
        val surface = Surface(texture)
        request.provideSurface(surface, surfaceExecutor) {
            surface.release()
            texture.release()
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun waitUntil(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timeout waiting for $what, state=${engine.state.value}")
            Thread.sleep(50)
        }
    }

    private companion object {
        /** The stops of the zoom pill (ZoomStops in :app-v2) besides the widest, plus 10x, which only the wheel reaches. */
        val ZOOM_STOPS = listOf(1f, 2f, 5f, 10f)
        const val SETTLE_MS = 3_000L
        const val RECORD_MS = 2_000L
        const val TIME_LAPSE_FACTOR = 5
        const val TIME_LAPSE_RECORD_MS = 6_000L
    }
}
