package de.falkloewert.cameraapp.feature.panorama

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.net.Uri
import android.provider.MediaStore.Images.Media
import android.view.Surface
import androidx.camera.core.Preview
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.capability.CameraXCapabilityScanner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

/** Two real CameraX captures. Only the device motion is synthetic, so no claim about seam quality. */
class CameraSeriesTest {
    // With install -g the permission is already set. Don't take over another UiAutomation session.
    @get:Rule val permission: TestRule = if (
        InstrumentationRegistry.getInstrumentation().targetContext.checkSelfPermission(Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    ) TestRule { base, _ -> base } else GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test fun guidedPartialSweepPublishesOneJpegAndClearsFrames() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val surface = Preview.SurfaceProvider { request ->
            val texture = SurfaceTexture(false)
            texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val target = Surface(texture)
            request.provideSurface(target, context.mainExecutor) {
                target.release()
                texture.release()
            }
        }
        val uri = withContext(Dispatchers.Main) {
            val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
            val caps = CameraXCapabilityScanner.scan(context)
            val optics = checkNotNull(caps.forFacing(LensFacing.BACK)?.shortTangent)
            val plan = planSweep(false, 0, false, Pose(0.0, 0.0), optics, 1f)
            val series = Series(plan, false)
            val sensor = mutableStateOf<Attitude?>(null)
            val camera = PanoramaCamera.open(context, owner, surface, LensFacing.BACK, 1f)
            try {
                withTimeout(120_000L) {
                    val motion = launch {
                        while (series.count < 2) {
                            val yaw = Math.toRadians(series.goals.last().pose.yaw) // to the left
                            val s = sin(yaw).toFloat()
                            val c = cos(yaw).toFloat()
                            sensor.value = Attitude(floatArrayOf(c, 0f, -s, -s, 0f, -c, 0f, 1f, 0f), System.nanoTime())
                            Snapshot.sendApplyNotifications() // no Compose frame clock in this test
                            delay(40)
                        }
                        series.finish()
                        Snapshot.sendApplyNotifications()
                    }
                    val job = series.record(context, camera, MediaConfig("PanoramaTest"), 90.0, { sensor.value }) {}
                    motion.join()
                    assertEquals(2, series.count)
                    assertEquals(90.0, job.heading, .001)
                    assertEquals(listOf("1.jpg", "0.jpg"), job.frames.map { it.file.name })
                    // From here on no screen is involved.
                    val before = PanoramaQueue.work.value.finished
                    PanoramaQueue.resume(context)
                    val done = PanoramaQueue.work.first { it.finished != before && it.progress == null }
                    assertEquals(0, done.stuck)
                    assertFalse(job.dir.exists())
                    Uri.parse(checkNotNull(done.finished).uri)
                }
            } finally {
                camera.close()
                owner.currentState = Lifecycle.State.DESTROYED
            }
        }
        try {
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, info) }
            assertTrue(info.outWidth > 0 && info.outHeight > 0)
            resolver.query(uri, arrayOf(Media.IS_PENDING, Media.MIME_TYPE), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
                assertEquals("image/jpeg", it.getString(1))
            }
            val header = resolver.openInputStream(uri)!!.buffered().use { stream ->
                val bytes = ByteArray(4096)
                String(bytes, 0, stream.read(bytes), Charsets.ISO_8859_1)
            }
            assertFalse(header.contains("GPano:")) // a partial sweep stays editable in Immich (#345)
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
