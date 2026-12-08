package de.falkloewert.cameraapp.feature.filmchen.export

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The export sheet's state; one at a time for the whole app. */
sealed interface ExportJob {
    val folder: String

    /** The sheet offers "Film" and "Für Schnitt-Apps". */
    data class Choosing(override val folder: String) : ExportJob

    /** [fraction] of the film's time written so far. */
    data class Running(val plan: ExportPlan, val fraction: Float = 0f) : ExportJob {
        override val folder get() = plan.folder
    }

    data class Done(val plan: ExportPlan, val uris: List<String>) : ExportJob {
        override val folder get() = plan.folder
    }

    data class Failed(override val folder: String, val noSpace: Boolean) : ExportJob
}

/** A written export the Filmchen's manifest does not know yet, see [FilmchenExporter.results]. */
data class ExportOutcome(val folder: String, val cuts: Boolean, val record: ExportRecord)

/**
 * Writes films and clips for editing apps with the Media3 Transformer, while [ExportService] keeps the process in
 * the foreground. Lives as long as the process, not the screen: leaving the app, or a new activity, finds the
 * running export in [job]. A finished export waits in [results] until a [FilmchenController] has recorded it
 * ([recorded]). Main thread only (the Transformer's looper).
 */
@OptIn(UnstableApi::class, ExperimentalApi::class) // Transformer, trim optimization
class FilmchenExporter private constructor(
    context: Context,
    private val media: FilmchenMedia,
    private val albumPath: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val app = context.applicationContext
    private val scope = MainScope()
    private var running: Job? = null

    private val _job = MutableStateFlow<ExportJob?>(null)
    val job: StateFlow<ExportJob?> = _job.asStateFlow()

    private val _results = MutableStateFlow<List<ExportOutcome>>(emptyList())
    val results: StateFlow<List<ExportOutcome>> = _results.asStateFlow()

    /** Opens the sheet for [folder]; ignored while an export runs. */
    fun choose(folder: String) {
        if (_job.value !is ExportJob.Running) _job.value = ExportJob.Choosing(folder)
    }

    /** Closes the sheet; not while an export runs, that only [cancel] ends. */
    fun dismiss() {
        if (_job.value !is ExportJob.Running) _job.value = null
    }

    fun cancel() {
        running?.cancel()
    }

    fun recorded(outcome: ExportOutcome) = _results.update { it - outcome }

    /** The album the film goes to, e.g. "Falks Kamera". */
    val albumName: String get() = albumPath.substringAfterLast('/')

    /** Which of [uris] (a last export) are still in the gallery, not deleted or trashed. */
    suspend fun existing(uris: List<String>): List<String> = withContext(Dispatchers.IO) {
        uris.filter { uri ->
            runCatching {
                app.contentResolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null)?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
        }
    }

    fun start(plan: ExportPlan) {
        if (_job.value is ExportJob.Running || plan.pieces.isEmpty()) return
        _job.value = ExportJob.Running(plan)
        ContextCompat.startForegroundService(app, android.content.Intent(app, ExportService::class.java))
        running = scope.launch {
            val dir = File(app.cacheDir, CACHE_DIR)
            try {
                // Left over from an export the process did not survive.
                dir.deleteRecursively()
                dir.mkdirs()
                if (!enoughSpace(dir, plan)) {
                    _job.value = ExportJob.Failed(plan.folder, noSpace = true)
                    return@launch
                }
                val files = if (plan.cuts) writeCuts(plan, dir) else listOf(writeFilm(plan, dir))
                // Half a publish would leave a pending file or trash the old film without a new one.
                val uris = withContext(NonCancellable) { publish(plan, files) }
                _results.update { it + ExportOutcome(plan.folder, plan.cuts, ExportRecord(now(), plan.content, uris)) }
                _job.value = ExportJob.Done(plan, uris)
            } catch (e: CancellationException) {
                _job.value = null
                throw e
            } catch (e: Exception) {
                // Only the kind: messages can name paths.
                Log.w(TAG, "Export failed: ${e.javaClass.simpleName}" + ((e as? ExportException)?.errorCodeName?.let { " $it" } ?: ""))
                _job.value = ExportJob.Failed(plan.folder, noSpace = false)
            } finally {
                withContext(NonCancellable) { dir.deleteRecursively() }
            }
        }
    }

    /** All pieces in one sequence; a forced audio track keeps the silence of muted pieces and of clips without sound. */
    private suspend fun writeFilm(plan: ExportPlan, dir: File): File {
        val items = plan.pieces.map { p ->
            val layout = if (p.fit) Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            EditedMediaItem.Builder(p.mediaItem())
                .setRemoveAudio(p.muted)
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(plan.width, plan.height, layout))))
                .build()
        }
        val composition = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(items))
            // Gallery videos may be HDR, own clips are not; one SDR film plays everywhere.
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
        val out = File(dir, "film.mp4")
        // H.264 for messengers and older players, whatever the clips were.
        transform(Transformer.Builder(app).setVideoMimeType(MimeTypes.VIDEO_H264), out, { it.start(composition, out.path) }) {
            progress(plan, it)
        }
        return out
    }

    /** One file per piece, picture as recorded: only the range and "Ton aus"; the codec stays where it can. */
    private suspend fun writeCuts(plan: ExportPlan, dir: File): List<File> {
        var doneMs = 0L
        return plan.pieces.mapIndexed { i, p ->
            val item = EditedMediaItem.Builder(p.mediaItem()).setRemoveAudio(p.muted).build()
            val out = File(dir, "cut$i.mp4")
            transform(Transformer.Builder(app).experimentalSetTrimOptimizationEnabled(true), out, { it.start(item, out.path) }) {
                progress(plan, (doneMs + it * p.lengthMs) / plan.totalMs)
            }
            doneMs += p.lengthMs
            out
        }
    }

    private fun progress(plan: ExportPlan, fraction: Float) {
        val current = _job.value
        if (current is ExportJob.Running && current.plan == plan) _job.value = current.copy(fraction = fraction)
    }

    private fun ExportPiece.mediaItem(): MediaItem {
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs)
        endMs?.let(clipping::setEndPositionMs)
        return MediaItem.Builder().setUri(uri).setClippingConfiguration(clipping.build()).build()
    }

    /** Runs one Transformer export; cancelling the coroutine cancels it. [onProgress] gets 0..1. */
    private suspend fun transform(
        builder: Transformer.Builder,
        out: File,
        begin: (Transformer) -> Unit,
        onProgress: (Float) -> Unit,
    ) = suspendCancellableCoroutine { cont ->
        val handler = Handler(Looper.getMainLooper())
        val holder = ProgressHolder()
        lateinit var poll: Runnable
        val transformer = builder.addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                handler.removeCallbacks(poll)
                cont.resume(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                handler.removeCallbacks(poll)
                cont.resumeWithException(exportException)
            }
        }).build()
        poll = Runnable {
            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
            handler.postDelayed(poll, PROGRESS_MS)
        }
        cont.invokeOnCancellation {
            handler.post {
                handler.removeCallbacks(poll)
                transformer.cancel()
                out.delete()
            }
        }
        begin(transformer)
        handler.postDelayed(poll, PROGRESS_MS)
    }

    /**
     * Into the gallery: the new files first (pending, under a temporary name), then the last export of this kind
     * into the system trash, then the new files get their names; that order frees the names and never leaves
     * neither. A failure before the trash removes the new files again, after it brings the old ones back.
     */
    private suspend fun publish(plan: ExportPlan, files: List<File>): List<String> = withContext(Dispatchers.IO) {
        val resolver = app.contentResolver
        val path = listOfNotNull(albumPath, plan.subfolder).joinToString("/")
        val stamp = now()
        val inserted = mutableListOf<Uri>()
        try {
            files.forEachIndexed { i, file ->
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "export-$stamp-$i.mp4")
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
                inserted += uri
                (resolver.openOutputStream(uri) ?: error("cannot open")).use { out -> file.inputStream().use { it.copyTo(out) } }
                file.delete()
            }
        } catch (t: Throwable) {
            inserted.forEach { runCatching { resolver.delete(it, null, null) } }
            throw t
        }
        val replaced = existing(plan.replaces)
        media.setTrashed(replaced, trashed = true)
        try {
            inserted.forEachIndexed { i, uri ->
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, plan.names[i])
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, values, null, null)
            }
        } catch (t: Throwable) {
            inserted.forEach { runCatching { resolver.delete(it, null, null) } }
            media.setTrashed(replaced, trashed = false)
            throw t
        }
        inserted.map(Uri::toString)
    }

    /** The cache file and its copy in the gallery side by side, with a margin. */
    private fun enoughSpace(dir: File, plan: ExportPlan): Boolean {
        val bytesPerSecond = if (plan.cuts) CUTS_BYTES_PER_S else FILM_BYTES_PER_S
        val needed = 2 * plan.totalMs / 1000 * bytesPerSecond + MARGIN_BYTES
        return StatFs(dir.path).availableBytes > needed
    }

    companion object {
        private const val TAG = "FilmchenExport"
        private const val CACHE_DIR = "export"
        private const val PROGRESS_MS = 200L

        // Rough upper bounds: a 1080p film, clips that may be 4K as recorded.
        private const val FILM_BYTES_PER_S = 3_000_000L
        private const val CUTS_BYTES_PER_S = 8_000_000L
        private const val MARGIN_BYTES = 100_000_000L

        // Holds only the application context.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        var current: FilmchenExporter? = null
            private set

        /** The one exporter of the process; [albumPath] e.g. "Movies/Falks Kamera". */
        fun get(context: Context, media: FilmchenMedia, albumPath: String): FilmchenExporter =
            current ?: synchronized(this) { current ?: FilmchenExporter(context, media, albumPath).also { current = it } }
    }
}
