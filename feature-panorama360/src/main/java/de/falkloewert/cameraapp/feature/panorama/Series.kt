package de.falkloewert.cameraapp.feature.panorama

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.*
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** One series, owned by the visible screen. Ends as a [PanoramaJob] on disk, [PanoramaQueue] does the rest. */
internal class Series(val plan: Sweep, val front: Boolean) {
    var stretch by mutableStateOf<Stretch?>(null)
        private set
    val count get() = stretch?.count ?: 0
    var capturing by mutableStateOf(false)
        private set
    private var finishing by mutableStateOf(false)
    val canFinish get() = !finishing && !capturing && plan.canFinish(stretch)
    val fraction get() = stretch?.let {
        if (plan.projection == Projection.SPHERE) it.count.toFloat() / plan.sphere.size else (plan.covered(it) / plan.total).toFloat()
    } ?: 0f
    val targets get() = plan.next(stretch).map { it.pose }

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
        val frames = ArrayDeque<Frame>()
        val dir = withContext(Dispatchers.IO) { PanoramaJob.newDir(context) }
        var job: PanoramaJob? = null
        try {
            // Files are still being written while the next target is already open. The scope waits for them.
            coroutineScope {
                var shot = 0
                while (true) {
                    val dwells = plan.next(stretch).map { it to Dwell() }
                    if (dwells.isEmpty()) break
                    var held: Goal? = null
                    val (locked, stop) = snapshotFlow { attitude() to finishing }.first { (reading, finish) ->
                        if (reading != null) {
                            val now = reading.pose(plan.rotation, front)
                            // No early exit: a dwell that misses readings starts over.
                            held = dwells.filter { (goal, dwell) -> dwell.ready(reading.nanos, plan.error(now, goal.pose), camera.sharp) }
                                .firstOrNull()?.first
                        }
                        finish || held != null
                    }
                    if (stop) break
                    val goal = checkNotNull(held)
                    val file = File(dir, "${shot++}.jpg")
                    capturing = true
                    // One exposure and white balance for all photos, otherwise the seams show.
                    if (count == 0) camera.lockExposure(true)
                    var exposure = checkNotNull(locked)
                    val distance = camera.diopters
                    val began = SystemClock.elapsedRealtime()
                    val saved = withTimeoutOrNull(20_000) {
                        camera.take(file, plan.rotation) { exposure = attitude() ?: exposure }
                    } ?: throw IOException("Camera does not answer")
                    val exposed = SystemClock.elapsedRealtime()
                    // The next target follows from where the photo really looks. Retake only if the phone was already leaving.
                    val pose = exposure.pose(plan.rotation, front)
                    val keep = plan.error(pose, goal.pose).within(7.0, 10.0)
                    if (keep) {
                        // Neighbors in the picture stay neighbors in the list, whatever end grew last.
                        val frame = Frame(file, pose)
                        if (goal.before) frames.addFirst(frame) else frames.addLast(frame)
                        stretch = plan.add(stretch, goal, pose, distance)
                        confirm()
                    }
                    launch {
                        withTimeoutOrNull(20_000) { saved.await() } ?: throw IOException("Photo was not saved")
                        Log.i("Panorama", "Photo ${file.name}: exposed after ${exposed - began} ms, saved after " +
                            "${SystemClock.elapsedRealtime() - began} ms, focus $distance dpt, kept $keep")
                    }
                    capturing = false
                }
            }
            val origin = plan.start.yaw
            return withContext(Dispatchers.IO + NonCancellable) {
                PanoramaJob(
                    dir, plan.projection, plan.hfov, origin, (origin + north).mod(360.0), taken, media, frames.toList(),
                ).also { it.save() }
            }.also { job = it }
        } finally {
            camera.lockExposure(false)
            if (job == null) withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }
}
