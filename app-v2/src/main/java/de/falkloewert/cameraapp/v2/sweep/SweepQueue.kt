package de.falkloewert.cameraapp.v2.sweep

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Process
import de.falkloewert.cameraapp.feature.panorama.publishImage
import de.falkloewert.cameraapp.v2.cameraMedia
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** A sweep that reached the gallery, [taken] in epoch milliseconds. */
data class FinishedSweep(val uri: String, val taken: Long)

/** [progress] of the full picture being built, null while idle. [error] says the last one failed; its raw photos stay. */
data class SweepWork(val progress: Float? = null, val label: String? = null, val finished: FinishedSweep? = null, val error: Boolean = false)

/** Builds finished sweeps from their saved 8 MP photos and saves them to the album, also after the screen was left. */
object SweepQueue {
    private val worker = Executors.newSingleThreadExecutor { work ->
        Thread({
            Process.setThreadPriority(5)
            work.run()
        }, "sweep-save")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val turn = Mutex()
    private val _work = MutableStateFlow(SweepWork())
    val work: StateFlow<SweepWork> = _work.asStateFlow()

    private fun root(context: Context) = File(context.filesDir, "sweeps")

    /** Called while the app is visible; continues with every finished sweep still waiting. */
    fun resume(context: Context) {
        val app = context.applicationContext
        scope.launch { turn.withLock { drain(app) } }
    }

    private suspend fun drain(context: Context) {
        val dirs = root(context).listFiles().orEmpty()
            .filter { File(it, "job.json").isFile }
            .sortedBy { it.name }
        for (dir in dirs) {
            val job = runCatching { JSONObject(File(dir, "job.json").readText()) }.getOrNull() ?: continue
            val taken = job.optLong("taken", System.currentTimeMillis())
            val attempts = job.optInt("attempts", 0) + 1
            job.put("attempts", attempts)
            File(dir, "job.json").writeText(job.toString())
            _work.update { it.copy(progress = 0f, label = dir.name, error = false) }
            try {
                val full = SweepFull.rebuild(dir) { done, total ->
                    _work.update { it.copy(progress = done.toFloat() / total.coerceAtLeast(1), label = dir.name) }
                }
                val output = File(dir, "full.jpg")
                output.outputStream().use { out -> full.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                full.recycle()
                val uri = publishImage(context, context.cameraMedia, Instant.ofEpochMilli(taken), "SWEEP", output)
                output.delete()
                File(dir, "job.json").delete()
                File(dir, "done").writeText(taken.toString())
                _work.update { it.copy(progress = null, label = null, finished = FinishedSweep(uri.toString(), taken)) }
                clean(context, dir)
            } catch (e: Exception) {
                android.util.Log.w("Sweep", "Sweep save failed", e)
                _work.update { it.copy(progress = null, label = null, error = true) }
                if (attempts >= 2) File(dir, "job.json").delete()
            } catch (e: OutOfMemoryError) {
                android.util.Log.w("Sweep", "Sweep save ran out of memory", e)
                _work.update { it.copy(progress = null, label = null, error = true) }
                if (attempts >= 2) File(dir, "job.json").delete()
            }
        }
        _work.update { it.copy(progress = null, label = null) }
    }

    /** Raw photos stay for the last few debug captures; release builds free the space at once. */
    private fun clean(context: Context, current: File) {
        val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!debug) {
            current.deleteRecursively()
            return
        }
        val done = root(context).listFiles().orEmpty().filter { File(it, "done").isFile }.sortedByDescending { it.name }
        done.drop(KEEP_DEBUG).forEach { it.deleteRecursively() }
    }

    private const val KEEP_DEBUG = 3
}
