package de.falkloewert.cameraapp.feature.panorama

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.*
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private val cleaned = AtomicBoolean()

/** One series, owned by the visible screen. Main-thread state, with processing and file IO off-main. */
internal class Series(val plan: Sweep, val front: Boolean) {
    var count by mutableIntStateOf(0)
        private set
    var capturing by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var finishing by mutableStateOf(false)
        private set
    val canFinish get() = !finishing && !capturing && progress == null && plan.canFinish(count)
    val target get() = plan.targets.getOrNull(count)

    fun finish() { if (canFinish) finishing = true }

    suspend fun record(
        context: Context,
        camera: PanoramaCamera,
        media: MediaConfig,
        attitude: () -> Attitude?,
        confirm: () -> Unit,
    ): Uri {
        val taken = Instant.now()
        val root = File(context.cacheDir, "panoramas")
        val dir = File(root, UUID.randomUUID().toString())
        val frames = mutableListOf<Frame>()
        try {
            withContext(Dispatchers.IO) {
                if (cleaned.compareAndSet(false, true)) root.listFiles()?.forEach { it.deleteRecursively() }
                check(dir.mkdirs())
            }
            while (count < plan.targets.size) {
                val goal = plan.targets[count]
                val dwell = Dwell()
                val (locked, stop) = snapshotFlow { attitude() to finishing }.first { (reading, finish) ->
                    finish || (reading != null && dwell.ready(reading.nanos, reading.pose(plan.rotation, front).errorTo(goal)))
                }
                if (stop) break
                val file = File(dir, "$count.jpg")
                capturing = true
                var exposure = checkNotNull(locked)
                withTimeout(20_000) {
                    camera.take(file, plan.rotation) { exposure = attitude() ?: exposure }
                }
                // A long AF delay may have let the user leave the target. Retake the same slot.
                val pose = exposure.pose(plan.rotation, front)
                if (pose.errorTo(goal).centered) {
                    frames += Frame(file, pose)
                    count++
                    confirm()
                }
                capturing = false
            }
            progress = 0f
            val memory = ActivityManager.MemoryInfo()
            checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
            val request = StitchRequest(plan, frames, File(dir, "result.jpg"), memory.availMem)
            val started = System.nanoTime()
            val result = NativeStitcher { progress = it }.run(request)
            Log.i("Panorama", "${plan.projection} frames=$count ms=${(System.nanoTime() - started) / 1_000_000} $result")
            saving = true
            return withContext(Dispatchers.IO) {
                publish(context, media, request.output, taken, plan.projection == Projection.SPHERE)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }
}
