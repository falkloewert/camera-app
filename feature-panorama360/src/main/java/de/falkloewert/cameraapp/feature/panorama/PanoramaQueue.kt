package de.falkloewert.cameraapp.feature.panorama

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Process
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A panorama that reached the gallery, [taken] in epoch milliseconds. */
data class FinishedPanorama(val uri: String, val sphere: Boolean, val taken: Long)

/**
 * [progress] of the panorama being stitched, null while nothing runs. [stuck] ones failed or were stopped, their
 * photos are kept until the user decides.
 */
data class PanoramaWork(val progress: Float? = null, val stuck: Int = 0, val finished: FinishedPanorama? = null)

/**
 * Stitches the waiting [PanoramaJob]s one after the other, independent of any screen. [PanoramaService] keeps the
 * process alive meanwhile. What a killed process left behind continues with the next [resume].
 */
object PanoramaQueue {
    private const val TAG = "Panorama"

    // Below the camera and the interface, but not so low that Android moves it to the slow cores.
    private val worker = Executors.newSingleThreadExecutor { work ->
        Thread({
            Process.setThreadPriority(5)
            work.run()
        }, "panorama")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val turn = Mutex()
    private var tidied = false
    private val _work = MutableStateFlow(PanoramaWork())
    val work: StateFlow<PanoramaWork> = _work.asStateFlow()

    private class Stopped(val byUser: Boolean) : CancellationException("Stopped")
    @Volatile private var running: Job? = null

    /** Continues with everything that waits. Call it while the app is visible, only then a service may start. */
    fun resume(context: Context) {
        val app = context.applicationContext
        // A new series cannot be under way yet, it needs a screen that only comes after this.
        val tidy = !tidied
        tidied = true
        scope.launch {
            if (tidy) PanoramaJob.deleteLeftovers(app)
            turn.withLock { drain(app) }
        }
    }

    /** Stops the running one and keeps its photos. */
    fun stop(byUser: Boolean = true) {
        running?.cancel(Stopped(byUser))
    }

    fun retryStuck(context: Context) = onStuck(context) { it.copy(attempts = 0).save() }

    fun discardStuck(context: Context) = onStuck(context) { it.dir.deleteRecursively() }

    private fun onStuck(context: Context, action: (PanoramaJob) -> Unit) {
        val app = context.applicationContext
        // The worker leaves stuck ones alone, so this need not wait for it.
        CoroutineScope(Dispatchers.IO).launch {
            PanoramaJob.all(app).filter { it.stuck }.forEach { job ->
                runCatching { action(job) }.onFailure { Log.w(TAG, "Cannot change job", it) }
            }
            count(app)
            resume(app)
        }
    }

    private fun count(context: Context) {
        val stuck = PanoramaJob.all(context).count { it.stuck }
        _work.update { it.copy(stuck = stuck) }
    }

    private suspend fun drain(context: Context) {
        try {
            while (true) {
                val job = PanoramaJob.all(context).firstOrNull { !it.stuck } ?: break
                if (_work.value.progress == null) {
                    _work.update { it.copy(progress = 0f) }
                    try {
                        context.startForegroundService(Intent(context, PanoramaService::class.java))
                    } catch (e: IllegalStateException) {
                        Log.w(TAG, "No foreground service: ${e.javaClass.simpleName}")
                    }
                }
                val goOn = process(context, job)
                count(context)
                if (!goOn) break
            }
        } catch (e: IOException) {
            Log.w(TAG, "Queue stopped", e)
        } finally {
            count(context)
            _work.update { it.copy(progress = null) }
        }
    }

    /** False if the queue has to pause as a whole. */
    private suspend fun process(context: Context, job: PanoramaJob): Boolean = coroutineScope {
        val sphere = job.projection == Projection.SPHERE
        fun finish(uri: String) {
            keepForDebugging(context, job)
            job.dir.deleteRecursively()
            _work.update { it.copy(finished = FinishedPanorama(uri, sphere, job.taken.toEpochMilli())) }
            PanoramaService.announce(context, _work.value.finished)
        }
        // The process may have ended between publishing and tidying up.
        job.uri?.let { uri ->
            if (published(context, Uri.parse(uri))) {
                finish(uri)
                return@coroutineScope true
            }
            runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
        }
        val attempt = job.copy(attempts = job.attempts + 1, uri = null)
        attempt.save()
        var stopped: Stopped? = null
        val task = launch(start = CoroutineStart.LAZY) {
            try {
                finish(stitch(context, attempt).toString())
            } catch (e: Exception) {
                if (!isActive) {
                    stopped = runCatching { ensureActive() }.exceptionOrNull() as? Stopped
                    return@launch
                }
                Log.w(TAG, "Attempt ${attempt.attempts} failed", e)
                if (attempt.stuck) PanoramaService.announce(context, null)
            }
        }
        running = task
        task.join()
        running = null
        when (stopped?.byUser) {
            null -> true
            true -> true.also { attempt.copy(attempts = PanoramaJob.MAX_ATTEMPTS).save() }
            // Not the fault of the photos, so it does not count.
            false -> false.also { job.copy(uri = null).save() }
        }
    }

    private suspend fun stitch(context: Context, job: PanoramaJob): Uri {
        _work.update { it.copy(progress = 0f) }
        val memory = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
        val request = StitchRequest(job, File(job.dir, "result.jpg"), memory.availMem)
        val started = System.nanoTime()
        val result = NativeStitcher { value -> _work.update { it.copy(progress = value) } }.run(request)
        Log.i(TAG, "${job.projection} frames=${job.frames.size} ms=${(System.nanoTime() - started) / 1_000_000} $result")
        return publish(context, job, request.output) { job.copy(uri = it.toString()).save() }
    }

    /** Debug builds keep the last series, to look at real photos when a seam goes wrong. */
    private fun keepForDebugging(context: Context, job: PanoramaJob) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val last = File(context.filesDir, "panorama-last")
        last.deleteRecursively()
        File(job.dir, "result.jpg").delete()
        job.dir.renameTo(last)
    }
}
