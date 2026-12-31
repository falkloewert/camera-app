package de.falkloewert.cameraapp.scan

import android.Manifest
import android.opengl.GLES20
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.google.ar.core.ArCoreApk
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Real frames in both directions. No photos, screenshots or scan packages are written. */
class ScanCameraTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test fun cameraXAndArCoreTakeTurns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(ArCoreApk.getInstance().checkAvailability(context) == ArCoreApk.Availability.SUPPORTED_INSTALLED)
        val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toInt() ?: 3
        runBlocking {
            val provider = ProcessCameraProvider.awaitInstance(context)
            val owner = TestLifecycleOwner()
            suspend fun cameraFrame() = withContext(Dispatchers.Main) {
                val frame = CompletableDeferred<Unit>()
                val analysis = ImageAnalysis.Builder().build()
                analysis.setAnalyzer(context.mainExecutor) {
                    it.close()
                    frame.complete(Unit)
                }
                try {
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                    withTimeout(8_000) { frame.await() }
                } finally {
                    provider.unbind(analysis)
                }
                provider.awaitRelease(context)
            }
            cameraFrame()
            repeat(rounds) { round ->
                val start = SystemClock.elapsedRealtime()
                withGl(16, 16) {
                    val camera = openScanCamera(context)
                    try {
                        val tex = IntArray(1)
                        GLES20.glGenTextures(1, tex, 0)
                        camera.setCameraTextureName(tex[0])
                        while (camera.update().timestamp == 0L) {
                            check(SystemClock.elapsedRealtime() - start < 8_000) { "No AR frame" }
                            Thread.sleep(16)
                        }
                    } finally {
                        camera.pause()
                        camera.close()
                    }
                }
                val closed = SystemClock.elapsedRealtime()
                cameraFrame()
                Log.i("ScanSwitch", "Round ${round + 1}: AR ${closed - start} ms, CameraX ${SystemClock.elapsedRealtime() - closed} ms")
            }
        }
    }
}
