package de.falkloewert.cameraapp.feature.panorama

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise the packaged ABI, JNI callback, Rust encoder and cancellation on a real Android runtime. */
class NativeStitcherTest {
    @Test fun diskToSphereAndCancellation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "sphere").toFile()
        try {
            val plan = planSweeps(true, 0, false, Pose(123.0, 0.0), .85, 1f).single()
            val bitmap = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff4382cc.toInt())
            val frames = plan.targets.mapIndexed { i, pose ->
                val file = File(dir, "$i.jpg")
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                Frame(file, pose)
            }
            val output = File(dir, "sphere.jpg")
            val request = StitchRequest(plan, frames, output, 0)
            var progress = 0f
            val result = NativeStitcher { progress = it }.run(request)
            assertEquals(1f, progress, .01f)
            assertEquals(result.height * 2, result.width)
            val decoded = BitmapFactory.decodeFile(output.path)
            assertEquals(result.width, decoded.width.toLong())
            val header = output.readText(Charsets.ISO_8859_1)
            assertTrue(header.contains("GPano:UsePanoramaViewer=\"True\""))
            assertTrue(header.contains("GPano:ProjectionType=\"equirectangular\""))
            assertTrue(header.contains("GPano:FullPanoWidthPixels=\"${result.width}\""))
            assertTrue(header.contains("GPano:CroppedAreaImageHeightPixels=\"${result.height}\""))
            assertTrue(output.delete())
            val job = launch {
                val worker = coroutineContext.job
                NativeStitcher { if (it > .2f) worker.cancel() }.run(request)
            }
            job.join()
            assertTrue(job.isCancelled)
            assertFalse(output.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
