package de.falkloewert.cameraapp.core.camera

import android.Manifest
import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.falkloewert.cameraapp.core.camera.capability.CameraXCapabilityScanner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors

/**
 * Smoke test on a real device (run by hand on the Pixel): scan, photo, video, slow motion.
 * Files land in Pictures/Movies under `CoreCameraTest` and are deleted again afterwards.
 */
@RunWith(AndroidJUnit4::class)
class CameraXEngineDeviceTest {

    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val surfaceExecutor = Executors.newSingleThreadExecutor()
    private val savedUris = mutableListOf<Uri>()

    private lateinit var engine: CameraXEngine
    private lateinit var owner: TestLifecycleOwner

    @Before
    fun setUp() {
        onMain {
            owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
            engine = CameraXEngine(context, MediaConfig(albumName = "CoreCameraTest", fileNamePrefix = "TEST"))
        }
        waitUntil("capabilities scanned") { engine.capabilities.value.isScanned }
    }

    @After
    fun tearDown() {
        onMain {
            engine.dispatch(CameraAction.UnbindPreview)
            engine.release()
        }
        savedUris.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
        surfaceExecutor.shutdownNow()
    }

    @Test
    fun scanFindsCamerasWithoutError() {
        val caps = runBlocking { CameraXCapabilityScanner.scan(context) }
        assertNull(caps.scanError, caps.scanError)
        assertTrue(caps.isScanned)
        val back = caps.forFacing(LensFacing.BACK)
        assertNotNull("no back camera", back)
        assertTrue(back!!.zoomRange.min <= back.zoomRange.max)
    }

    @Test
    fun capturesPhoto() {
        bind(CaptureMode.PHOTO)
        onMain { engine.dispatch(CameraAction.CapturePhoto) }
        assertTrue(sizeOf(awaitSaved(CaptureMode.PHOTO)) > 0)
    }

    @Test
    fun recordsTwoSecondVideo() {
        bind(CaptureMode.VIDEO)
        onMain { engine.dispatch(CameraAction.StartRecording) }
        waitUntil("recording flag") { engine.state.value.isRecording }
        Thread.sleep(2_000)
        onMain { engine.dispatch(CameraAction.StopRecording) }
        assertTrue(sizeOf(awaitSaved(CaptureMode.VIDEO)) > 0)
    }

    @Test
    fun lifecycleStopDuringRecordingKeepsTheFile() {
        bind(CaptureMode.VIDEO)
        onMain { engine.dispatch(CameraAction.StartRecording) }
        waitUntil("recording flag") { engine.state.value.isRecording }
        Thread.sleep(2_000)
        // Home button / screen off: CameraX ends the recording with ERROR_SOURCE_INACTIVE, the clip must survive.
        onMain { owner.currentState = Lifecycle.State.CREATED }
        assertTrue(sizeOf(awaitSaved(CaptureMode.VIDEO)) > 0)
        assertFalse(engine.state.value.isRecording)
    }

    @Test
    fun explicitUnbindDuringRecordingKeepsTheFile() {
        bind(CaptureMode.VIDEO)
        onMain { engine.dispatch(CameraAction.StartRecording) }
        waitUntil("recording flag") { engine.state.value.isRecording }
        Thread.sleep(2_000)
        // The engine stops the recording before it unbinds; the clip must survive either way.
        onMain { engine.dispatch(CameraAction.UnbindPreview) }
        val saved = awaitSaved(CaptureMode.VIDEO)
        assertTrue(sizeOf(saved) > 0)
        assertEquals(BindingStatus.UNBOUND, engine.state.value.binding)
    }

    @Test
    fun recordsThreeSecondSlowMotion() {
        val back = engine.capabilities.value.forFacing(LensFacing.BACK)
        assumeTrue("no high-speed reported on the back camera", back?.supportsSlowMotion == true)
        bind(CaptureMode.SLOW_MOTION)
        onMain { engine.dispatch(CameraAction.StartRecording) }
        waitUntil("recording flag") { engine.state.value.isRecording }
        Thread.sleep(3_000)
        onMain { engine.dispatch(CameraAction.StopRecording) }
        assertTrue(sizeOf(awaitSaved(CaptureMode.SLOW_MOTION)) > 0)
    }

    private fun bind(mode: CaptureMode) {
        onMain {
            engine.dispatch(CameraAction.BindPreview(surfaceProvider(), owner))
            engine.dispatch(CameraAction.SelectMode(mode))
        }
        waitUntil("bound in $mode", timeoutMs = 20_000) {
            val s = engine.state.value
            check(s.binding != BindingStatus.FAILED) { "bind failed: ${s.lastResult}" }
            s.binding == BindingStatus.BOUND && s.mode == mode
        }
    }

    private fun awaitSaved(mode: CaptureMode): Uri {
        waitUntil("capture result", timeoutMs = 20_000) { engine.state.value.lastResult != null }
        val result = engine.state.value.lastResult
        assertTrue("expected Saved but was $result", result is CameraResult.Saved)
        result as CameraResult.Saved
        assertEquals(mode, result.mode)
        return Uri.parse(result.uri).also { savedUris += it }
    }

    private fun sizeOf(uri: Uri): Long =
        context.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length }

    /** Preview target without a view: a detached SurfaceTexture swallows the frames (CameraX' own test approach). */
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
}
