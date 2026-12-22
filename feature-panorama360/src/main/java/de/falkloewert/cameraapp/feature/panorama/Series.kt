package de.falkloewert.cameraapp.feature.panorama

import android.content.Context
import androidx.compose.runtime.*
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import java.io.File
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** One series, owned by the visible screen. Ends as a [PanoramaJob] on disk, [PanoramaQueue] does the rest. */
internal class Series(val plan: Sweep, val front: Boolean) {
    private var from by mutableIntStateOf(plan.start)
    var count by mutableIntStateOf(0)
        private set
    var capturing by mutableStateOf(false)
        private set
    private var finishing by mutableStateOf(false)
    val canFinish get() = !finishing && !capturing && plan.canFinish(from, count)
    val targets get() = plan.next(from, count).map(plan::target)

    fun finish() { if (canFinish) finishing = true }

    /** [north] is the compass direction at yaw 0 of [attitude]. */
    suspend fun record(
        context: Context,
        camera: PanoramaCamera,
        media: MediaConfig,
        north: Double,
        attitude: () -> Attitude?,
        confirm: () -> Unit,
    ): PanoramaJob {
        val taken = Instant.now()
        val frames = sortedMapOf<Int, Frame>()
        val dir = withContext(Dispatchers.IO) { PanoramaJob.newDir(context) }
        var job: PanoramaJob? = null
        try {
            while (true) {
                val dwells = plan.next(from, count).map { it to Dwell() }
                if (dwells.isEmpty()) break
                var held: Int? = null
                val (locked, stop) = snapshotFlow { attitude() to finishing }.first { (reading, finish) ->
                    if (reading != null) {
                        val now = reading.pose(plan.rotation, front)
                        // No early exit: a dwell that misses readings starts over.
                        held = dwells.filter { (index, dwell) -> dwell.ready(reading.nanos, now.errorTo(plan.target(index))) }
                            .firstOrNull()?.first
                    }
                    finish || held != null
                }
                if (stop) break
                val goal = checkNotNull(held)
                val file = File(dir, "$count.jpg")
                capturing = true
                // One exposure and white balance for all photos, otherwise the seams show.
                if (count == 0) camera.lockExposure(true)
                var exposure = checkNotNull(locked)
                withTimeout(20_000) {
                    camera.take(file, plan.rotation) { exposure = attitude() ?: exposure }
                }
                // A long AF delay may have let the user leave the target. Retake the same slot.
                val pose = exposure.pose(plan.rotation, front)
                if (pose.errorTo(plan.target(goal)).centered) {
                    // Neighbors in the picture stay neighbors in the list, whatever end grew last.
                    frames[goal] = Frame(file, pose)
                    from = frames.firstKey()
                    count++
                    confirm()
                }
                capturing = false
            }
            val origin = plan.target(plan.start).yaw
            return withContext(Dispatchers.IO + NonCancellable) {
                PanoramaJob(
                    dir, plan.projection, plan.hfov, origin, (origin + north).mod(360.0), taken, media, frames.values.toList(),
                ).also { it.save() }
            }.also { job = it }
        } finally {
            camera.lockExposure(false)
            if (job == null) withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }
}
