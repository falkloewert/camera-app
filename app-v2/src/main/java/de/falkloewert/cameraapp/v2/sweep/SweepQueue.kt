package de.falkloewert.cameraapp.v2.sweep

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import de.falkloewert.cameraapp.feature.gallery.SweepFull
import de.falkloewert.cameraapp.feature.panorama.publishImage
import de.falkloewert.cameraapp.feature.panorama.replaceImage
import de.falkloewert.cameraapp.v2.cameraMedia
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.hypot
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

/** [pending]: gallery entries showing their fast preview while the full picture is built. */
data class SweepWork(val finished: FinishedSweep? = null, val pending: Map<String, Float> = emptyMap())

/**
 * Saves a finished sweep in the gallery at once (the live preview) and upgrades the same entry to the full picture from
 * the kept 8 MP photos in the background, also after the screen was left.
 */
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

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    private fun sweepAngle(dir: File): Float {
        val pts = File(dir, "way.csv").takeIf { it.isFile }?.readLines().orEmpty().drop(1).mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 3) return@mapNotNull null
            val x = p[1].trim().toFloatOrNull() ?: return@mapNotNull null
            val y = p[2].trim().toFloatOrNull() ?: return@mapNotNull null
            x to y
        }
        if (pts.size < 2) return 0f
        val dx = pts.last().first - pts.first().first
        val dy = pts.last().second - pts.first().second
        if (hypot(dx, dy) < 1e-4f) return 0f
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    }

    private fun writeSidecar(context: Context, displayName: String?, angle: Float, dir: File) {
        if (displayName == null) return
        runCatching {
            val meta = File(context.filesDir, "sweep-meta").also { it.mkdirs() }
            File(meta, displayName).writeText(JSONObject().put("angle", angle).put("dir", dir.absolutePath).toString())
        }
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
            var uri: String? = job.optString("uri").takeIf { it.isNotEmpty() }
            if (uri != null && displayName(context, Uri.parse(uri)) == null) uri = null
            if (uri == null) {
                val preview = File(dir, "result.jpg")
                if (!preview.isFile) {
                    _work.update { it.copy(finished = FinishedSweep("", taken)) }
                    if (attempts >= 2) File(dir, "job.json").delete()
                    continue
                }
                try {
                    val published = publishImage(context, context.cameraMedia, Instant.ofEpochMilli(taken), "SWEEP", preview)
                    uri = published.toString()
                    job.put("uri", uri)
                    writeSidecar(context, displayName(context, published), sweepAngle(dir), dir)
                    _work.update { it.copy(pending = it.pending + (uri to 0f), finished = FinishedSweep(uri, taken)) }
                } catch (e: Exception) {
                    android.util.Log.w("Sweep", "Sweep preview save failed", e)
                    if (attempts >= 2) File(dir, "job.json").delete()
                    continue
                }
            }
            File(dir, "job.json").writeText(job.toString())
            val active = uri!!
            if (job.optBoolean("previewOnly", false)) {
                _work.update { it.copy(pending = it.pending - active) }
                File(dir, "job.json").delete()
                File(dir, "done").writeText(taken.toString())
                clean(context, dir)
                continue
            }
            _work.update { it.copy(pending = it.pending + (active to 0f)) }
            try {
                val full = SweepFull.rebuild(dir) { done, total ->
                    _work.update { it.copy(pending = it.pending + (active to done.toFloat() / total.coerceAtLeast(1))) }
                }
                val output = File(dir, "full.jpg")
                output.outputStream().use { out -> full.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                full.recycle()
                replaceImage(context, Uri.parse(active), output)
                output.delete()
                _work.update { it.copy(pending = it.pending - active) }
                File(dir, "job.json").delete()
                File(dir, "done").writeText(taken.toString())
                _work.update { it.copy(finished = FinishedSweep(active, taken)) }
                clean(context, dir)
            } catch (e: Exception) {
                android.util.Log.w("Sweep", "Sweep full rebuild failed", e)
                _work.update { it.copy(pending = it.pending - active) }
                if (attempts >= 2) File(dir, "job.json").delete()
            } catch (e: OutOfMemoryError) {
                android.util.Log.w("Sweep", "Sweep full rebuild ran out of memory", e)
                _work.update { it.copy(pending = it.pending - active) }
                if (attempts >= 2) File(dir, "job.json").delete()
            }
        }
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
