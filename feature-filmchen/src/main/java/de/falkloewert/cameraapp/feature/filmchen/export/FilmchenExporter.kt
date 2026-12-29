package de.falkloewert.cameraapp.feature.filmchen.export

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Matrix
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import de.falkloewert.cameraapp.core.media.SlowMotionDenoise
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import de.falkloewert.cameraapp.core.media.filmchen.writeAtomically
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.editor.mimeTypeOf
import de.falkloewert.cameraapp.feature.filmchen.editor.probeClip
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The export sheet's state; one at a time for the whole app. */
sealed interface ExportJob {
    val folder: String

    /** The sheet offers "Film" and "Für Schnitt-Apps". */
    data class Choosing(override val folder: String) : ExportJob

    /** [fraction] includes analysis. [analyzing] is the 1-based piece during that pass only. */
    data class Running(
        val plan: ExportPlan,
        val fraction: Float = 0f,
        val analyzing: Int? = null,
        val piece: Int = 1,
    ) : ExportJob {
        override val folder get() = plan.folder
    }

    /**
     * [names] as the gallery has them (it may have added " (1)"). [originalKept]: "Replace original" left the
     * original where it was (not ours); [originalTrashed]: the user has moved it to the trash since.
     */
    data class Done(
        val plan: ExportPlan,
        val uris: List<String>,
        val names: List<String>,
        val originalKept: Boolean = false,
        val originalTrashed: Boolean = false,
    ) : ExportJob {
        override val folder get() = plan.folder
    }

    data class Failed(
        override val folder: String,
        val noSpace: Boolean,
        val analysisFailed: Boolean = false,
        val video: Boolean = false,
    ) : ExportJob
}

internal val ExportJob.Running.titleRes: Int
    get() = when {
        analyzing != null -> R.string.filmchen_export_analyzing
        plan.cuts -> R.string.filmchen_export_running_cuts
        plan.video != null -> R.string.filmchen_video_running
        else -> R.string.filmchen_export_running_film
    }

internal val ExportJob.Done.titleRes: Int
    get() = plan.video.let { video ->
        when {
            plan.cuts -> R.string.filmchen_export_done_cuts
            video == null -> R.string.filmchen_export_done_film
            video.replace && !originalKept -> R.string.filmchen_video_replaced
            else -> R.string.filmchen_video_saved
        }
    }

/** A written export the Filmchen's manifest does not know yet, see [FilmchenExporter.results]. */
data class ExportOutcome(val folder: String, val cuts: Boolean, val record: ExportRecord, val deleteClips: Boolean = false)

/**
 * Writes films and clips for editing apps with the Media3 Transformer, while [ExportService] keeps the process in
 * the foreground. Lives as long as the process, not the screen: leaving the app, or a new activity, finds the
 * running export in [job]. A finished export waits in [results], also on disk ([PENDING_FILE], the old files are in
 * the trash by then), until a [FilmchenController] has saved it ([recorded]). Main thread only (the Transformer's
 * looper).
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

    private val pendingFile = File(app.filesDir, PENDING_FILE)
    private val pendingLock = Any()
    private val _results = MutableStateFlow(readPending())
    val results: StateFlow<List<ExportOutcome>> = _results.asStateFlow()

    /** Opens the sheet for [folder]; ignored while an export runs. */
    fun choose(folder: String) {
        if (_job.value !is ExportJob.Running) _job.value = ExportJob.Choosing(folder)
    }

    /** Closes the sheet; not while an export runs, that only [cancel] ends. Also the "exported" notification. */
    fun dismiss() {
        if (_job.value is ExportJob.Running) return
        _job.value = null
        NotificationManagerCompat.from(app).cancel(ExportService.ENDED_ID)
    }

    fun cancel() {
        running?.cancel()
    }

    /** The original a "Replace original" left behind is in the trash now. */
    fun originalTrashed() {
        val done = _job.value as? ExportJob.Done ?: return
        _job.value = done.copy(originalTrashed = true)
    }

    /** [outcome] is in its manifest now. */
    fun recorded(outcome: ExportOutcome) {
        updatePending { it - outcome }
    }

    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The last choice between 1080p and "Beste" in the sheet, kept for the next export. */
    var preferBest: Boolean
        get() = prefs.getBoolean(PREF_BEST, false)
        set(value) = prefs.edit { putBoolean(PREF_BEST, value) }

    /** The album the film goes to, e.g. "Falks Kamera". */
    val albumName: String get() = albumPath.substringAfterLast('/')

    /** Which of [uris] (a last export) are still in the gallery, not deleted or trashed. */
    suspend fun existing(uris: List<String>): List<String> = media.existing(uris)

    fun start(plan: ExportPlan) {
        if (_job.value is ExportJob.Running || plan.pieces.isEmpty()) return
        _job.value = ExportJob.Running(plan)
        try {
            ContextCompat.startForegroundService(app, android.content.Intent(app, ExportService::class.java))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Export foreground service could not start: ${e.javaClass.simpleName}")
        }
        running = scope.launch {
            val cacheRoot = File(app.cacheDir, CACHE_DIR)
            val dir = File(cacheRoot, "run-${System.nanoTime()}")
            var outcome: ExportJob? = null
            try {
                val space = withContext(Dispatchers.IO) {
                    // Remove leftovers from exports the process did not survive, without touching our own dir.
                    cacheRoot.listFiles()?.forEach { child -> if (child.name != dir.name) child.deleteRecursively() }
                    dir.mkdirs()
                    enoughSpace(dir, plan)
                }
                if (!space) {
                    outcome = ExportJob.Failed(plan.folder, noSpace = true, video = plan.video != null)
                    return@launch
                }
                val files = if (plan.cuts || plan.direct) writeCuts(plan, dir) else listOf(writeFilm(plan, dir))
                currentCoroutineContext().ensureActive()
                // Half a publish would leave a pending file or trash the old film without a new one.
                outcome = withContext(NonCancellable) {
                    publish(plan, files).also { done ->
                        // A single video has no manifest to record it in.
                        if (plan.video != null) return@also
                        val pending = ExportOutcome(plan.folder, plan.cuts, ExportRecord(now(), plan.content, done.uris), plan.deleteClips)
                        withContext(Dispatchers.IO) { updatePending { it + pending } }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the kind: messages can name paths.
                Log.w(TAG, "Export failed: ${e.javaClass.simpleName}" + ((e as? ExportException)?.errorCodeName?.let { " $it" } ?: ""))
                outcome = ExportJob.Failed(
                    plan.folder, noSpace = e.isNoSpace(), analysisFailed = (_job.value as? ExportJob.Running)?.analyzing != null,
                    video = plan.video != null,
                )
            } finally {
                // Clean cache before leaving Running so a subsequent export cannot race with this cleanup. Both inside
                // NonCancellable: after a cancel, coming back from Dispatchers.IO into the cancelled job throws at once,
                // and the sheet would stay at "Film wird exportiert" for good (Falk 2026-12-14).
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { dir.deleteRecursively() }
                    _job.value = outcome
                }
            }
        }
    }

    /**
     * All pieces in one sequence; a forced audio track keeps the silence of muted pieces, photos and clips without sound.
     * Every piece's sound is made stereo (mono on both sides), so the film is stereo whatever the first piece is, and
     * ends with its picture: a CameraX clip carries about 25 ms more sound, which pushed the sound of every later
     * piece behind its picture (#90).
     */
    private suspend fun writeFilm(plan: ExportPlan, dir: File): File {
        val (pictureEnds, photoMimes) = withContext(Dispatchers.IO) {
            val ends = plan.pieces.filterNot { it.photo }.map { it.uri }.distinct().associateWith(::videoTrackMs)
            ends to photoMimeTypes(plan)
        }
        val work = Stabilization(plan)
        val tracks = withContext(Dispatchers.Default) {
            work.analyze({ index, fraction ->
                progress(plan, fraction, index, analyzing = true)
            }) { p, report ->
                correction(p, clipEndMs(p.startMs, p.endMs, pictureEnds[p.uri]), report)
            }
        }
        progress(plan, work.renderProgress(0f), 1)
        val items = plan.pieces.mapIndexed { i, p ->
            val layout = if (p.fit) Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            // Correct inside the source frame, then fit/crop that frame. Letterbox bars must stay put.
            val video = listOfNotNull(
                // Below the recorded tempo the frames lie further apart, still next to each other.
                if (plan.video?.grainy == true) SlowMotionDenoise((50_000 / p.speeds.slowest.coerceAtMost(1.0)).toLong()) else null,
                tracks[i]?.effect(p),
                Presentation.createForWidthAndHeight(plan.width, plan.height, layout),
                p.zoomEffect(),
            )
            if (p.photo) {
                photoItem(p, video, photoMimes[p.uri])
            } else {
                val end = clipEndMs(p.startMs, p.endMs, pictureEnds[p.uri])
                EditedMediaItem.Builder(p.mediaItem(end))
                    .setRemoveAudio(p.muted)
                    .setEffects(Effects(listOf(stereo()), video))
                    .withSpeeds(p.speeds)
                    .build()
            }
        }
        val out = File(dir, "film.mp4")
        transformSdr(items, out, plan) { progress(plan, work.renderProgress(it), plan.pieceAt(it)) }
        return out
    }

    /** Kept while the app lives: a film right after the preview, or a second export, need not analyze again. */
    private val corrections: MutableMap<String, CorrectionTrack> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CorrectionTrack>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CorrectionTrack>) = size > CORRECTIONS
        },
    )

    private suspend fun correction(p: ExportPiece, end: Long?, report: (Long) -> Unit): CorrectionTrack {
        val key = "${p.uri} ${p.startMs} $end"
        return corrections[key] ?: analyzeVideo(app, p, end, report).also { corrections[key] = it }
    }

    /**
     * The stabilized picture of [clip]'s range as a small file for the editor's preview (#236): the same correction as in
     * the film, at normal speed, whole frame, with sound. [onProgress] gets 0..1 on the main thread.
     */
    internal suspend fun renderPreview(clip: FilmchenClip, out: File, onProgress: (Float) -> Unit) {
        val piece = ExportPiece(clip.uri, clip.startMs, clip.endMs, clip.lengthMs, muted = false, fit = false, stabilize = true)
        val (end, side) = withContext(Dispatchers.IO) {
            check(StatFs(app.cacheDir.path).availableBytes > PREVIEW_FREE_BYTES) { "no space" }
            clipEndMs(piece.startMs, piece.endMs, videoTrackMs(piece.uri)) to (probeClip(app, piece.uri)?.shortSide ?: PREVIEW_SHORT_SIDE)
        }
        val track = withContext(Dispatchers.Default) {
            correction(piece, end) { us -> scope.launch { onProgress((us / 2000f / piece.lengthMs).coerceIn(0f, 0.5f)) } }
        }
        val effects = listOf(track.effect(piece), Presentation.createForShortSide(side.coerceIn(2, PREVIEW_SHORT_SIDE) / 2 * 2))
        val item = EditedMediaItem.Builder(piece.mediaItem(end)).setEffects(Effects(listOf(stereo()), effects)).build()
        transformSdr(listOf(item), out) { onProgress(0.5f + it / 2) }
    }

    private fun CorrectionTrack.effect(p: ExportPiece): MatrixTransformation {
        var firstUs: Long? = null
        return MatrixTransformation { us ->
            val start = firstUs ?: us.also { firstUs = it }
            val warp = warp(p.sourceUs(us - start))
            Matrix().apply { setValues(warp.matrix()) }
        }
    }

    /** Mixes 1..8 channels (mono, stereo, surround gallery videos like 5.1/7.1) down to stereo without clipping. */
    private fun stereo() = ChannelMixingAudioProcessor().apply {
        for (channels in 1..8) putChannelMixingMatrix(stereoDownmixMatrix(channels))
    }

    /**
     * Where the picture of [uri] ends in ms: its first frame's time plus its length (a picture may start after the
     * sound); null if unreadable or non-positive duration, then the piece runs as the player sees it.
     */
    private fun videoTrackMs(uri: String): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(app, uri.toUri(), null)
            val track = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).let { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true && it.containsKey(MediaFormat.KEY_DURATION) }
            } ?: return null
            val durationUs = extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
            if (durationUs <= 0L) return null
            extractor.selectTrack(track)
            val first = extractor.sampleTime.coerceAtLeast(0)
            (first + durationUs) / 1000
        } catch (_: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    /**
     * One file per piece, picture as recorded: only the range and "Ton aus"; the codec stays where it can. A photo
     * becomes a still clip of its hold time (with its zoom), in its own frame, so editing apps take it like a video.
     * Also the way of a single video that is only cut or muted ([ExportPlan.direct]).
     */
    private suspend fun writeCuts(plan: ExportPlan, dir: File): List<File> {
        val photoMimes = withContext(Dispatchers.IO) { photoMimeTypes(plan) }
        var doneMs = 0L
        return plan.pieces.mapIndexed { i, p ->
            val item = if (p.photo) {
                photoItem(p, listOfNotNull(Presentation.createForShortSide(ExportPlan.SHORT_SIDE), p.zoomEffect()), photoMimes[p.uri])
            } else {
                EditedMediaItem.Builder(p.mediaItem()).setRemoveAudio(p.muted).build()
            }
            val out = File(dir, "cut$i.mp4")
            val builder = if (p.photo) Transformer.Builder(app).setVideoMimeType(MimeTypes.VIDEO_H264) else Transformer.Builder(app).experimentalSetTrimOptimizationEnabled(true)
            transform(builder.like(plan), out, { it.start(item, out.path) }) {
                progress(plan, (doneMs + it * p.lengthMs) / plan.totalMs)
            }
            doneMs += p.lengthMs
            out
        }
    }

    private fun progress(plan: ExportPlan, fraction: Float, piece: Int = plan.pieceAt(fraction), analyzing: Boolean = false) {
        val current = _job.value
        if (current is ExportJob.Running && current.plan === plan) {
            _job.value = current.copy(
                fraction = maxOf(current.fraction, fraction), analyzing = piece.takeIf { analyzing }, piece = piece,
            )
        }
    }

    /** The MIME type per photo of [plan], for [photoItem]. Blocking. */
    private fun photoMimeTypes(plan: ExportPlan): Map<String, String?> =
        plan.pieces.filter { it.photo }.map { it.uri }.distinct().associateWith { mimeTypeOf(app, it) }

    /**
     * A photo as a still clip of [ExportPiece.lengthMs] at the rate of own clips; it has no sound of its own. The MIME
     * type, since a content URI has no extension to tell an image by.
     */
    private fun photoItem(p: ExportPiece, video: List<Effect>, mimeType: String?): EditedMediaItem =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(p.uri).setMimeType(mimeType).setImageDurationMs(p.lengthMs).build())
            .setFrameRate(PHOTO_FPS)
            .setEffects(Effects(emptyList(), video))
            .build()

    /**
     * "Leichter Zoom": grows from 1 to [FilmchenEdit.ZOOM_END_SCALE] over the photo's time, after the frame is set (as
     * the preview scales the framed picture). Counted from the photo's first frame: in a sequence the times may run on
     * from the pieces before.
     */
    private fun ExportPiece.zoomEffect(): MatrixTransformation? {
        if (!photo || !zoom) return null
        val totalUs = lengthMs * 1000
        var firstUs = -1L
        return MatrixTransformation { us ->
            if (firstUs < 0 || us < firstUs) firstUs = us
            Matrix().apply { FilmchenEdit.zoomAt((us - firstUs).toFloat() / totalUs).let { setScale(it, it) } }
        }
    }

    /**
     * Tempo: picture and sound of the piece run at [speeds] (slower below 1, faster above), the sound keeps its pitch
     * (as in the preview). Faster than the file caps the output frame rate, else 5x of 30 fps would export 150 fps.
     */
    private fun EditedMediaItem.Builder.withSpeeds(speeds: PieceSpeeds): EditedMediaItem.Builder {
        if (speeds.outside == null && abs(speeds.rate - 1.0) < FilmchenEdit.RATE_TOLERANCE) return this
        val builder = setSpeed(SpeedParameters(PieceSpeedProvider(speeds), /* shouldMaintainPitch= */ true))
        return if (speeds.fastest > 1.0) builder.setFrameRate(FAST_MAX_FPS) else builder
    }

    private fun ExportPiece.mediaItem(end: Long? = endMs): MediaItem {
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs)
        end?.takeIf { it > startMs }?.let(clipping::setEndPositionMs)
        return MediaItem.Builder().setUri(uri).setClippingConfiguration(clipping.build()).build()
    }

    /**
     * [items] in a row as one file, for the film and the editor's preview: H.264 for messengers and older players,
     * whatever the clips were, and SDR, as gallery videos may be HDR (own clips are not).
     */
    private suspend fun transformSdr(items: List<EditedMediaItem>, out: File, plan: ExportPlan? = null, onProgress: (Float) -> Unit) {
        val composition = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(items))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
        transform(Transformer.Builder(app).setVideoMimeType(MimeTypes.VIDEO_H264).like(plan), out, { it.start(composition, out.path) }, onProgress)
    }

    /**
     * A single video stays like its original. Its recording time goes inside the file too, else the media store and
     * Immich sort it under today; the muxer is the Transformer's own default one, so trim optimization stays. Where
     * the picture is encoded anew it gets the original's bitrate: the Transformer guesses one from the size, which
     * halved it (#389). For the capture rate see [ExportPlan.asRecorded].
     */
    private suspend fun Transformer.Builder.like(plan: ExportPlan?): Transformer.Builder {
        if (plan == null) return this
        val original = plan.video?.source
        if (original != null) withContext(Dispatchers.IO) { bitrateOf(original.uri) }?.let { bitrate ->
            setEncoderFactory(
                OnlyIfNeeded(
                    DefaultEncoderFactory.Builder(app)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                        .build(),
                ),
            )
        }
        val seconds = original?.takenMs?.takeIf { it > 0 }?.let(Mp4TimestampData::unixTimeToMp4TimeSeconds)
        if (seconds == null && plan.asRecorded) return this
        return setMuxerFactory(
            InAppMp4Muxer.Factory { entries ->
                if (!plan.asRecorded) entries.removeAll { it is MdtaMetadataEntry && it.key == MdtaMetadataEntry.KEY_ANDROID_CAPTURE_FPS }
                if (seconds != null) {
                    entries.removeAll { it is Mp4TimestampData }
                    entries.add(Mp4TimestampData(seconds, seconds))
                }
            },
        )
    }

    /** Requested settings alone make the default factory encode every picture, also those that could be copied. */
    private class OnlyIfNeeded(private val encoders: Codec.EncoderFactory) : Codec.EncoderFactory by encoders {
        override fun videoNeedsEncoding() = false

        // A default method of the Java interface, which "by" does not hand on.
        override fun isVideoFormatSupported(format: Format) = encoders.isVideoFormatSupported(format)
    }

    /** Bits per second of the video [uri], its sound included (next to nothing); null if unknown. Blocking. */
    private fun bitrateOf(uri: String): Int? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(app, uri.toUri())
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.takeIf { it > 0 }
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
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
            val stop = {
                handler.removeCallbacks(poll)
                transformer.cancel()
                out.delete()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) stop() else handler.post { stop() }
        }
        begin(transformer)
        handler.postDelayed(poll, PROGRESS_MS)
    }

    /**
     * Into the gallery: the new files first (pending, under a temporary name), then the last export of this kind
     * into the system trash, then the new files get their names; that order frees the names and never leaves
     * neither. A failure before the trash removes the new files again, after it brings the old ones back.
     * "Replace original" of a single video is the same with the original as the old file; if that one cannot be
     * trashed it stays and the new file keeps its "_edit" name.
     */
    private suspend fun publish(plan: ExportPlan, files: List<File>): ExportJob.Done = withContext(Dispatchers.IO) {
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
                    // As the original, not today.
                    plan.video?.source?.takenMs?.takeIf { it > 0 }?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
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
        val trashedOld = mutableListOf<String>()
        val original = plan.video?.takeIf { it.replace }
        var originalKept = false
        try {
            val replaced = existing(plan.replaces + listOfNotNull(original?.source?.uri))
            trashedOld += media.setTrashed(replaced, trashed = true, ask = false)
            // Not ours any more (a reinstall): it stays, no question in the middle of an export (the app may be in the
            // background); the new file gets " (1)", the sheet shows the real name.
            if (trashedOld.size < replaced.size) Log.w(TAG, "Only ${trashedOld.size} of ${replaced.size} old export files went to the trash")
            originalKept = original != null && original.source.uri in replaced && original.source.uri !in trashedOld
            inserted.forEachIndexed { i, uri ->
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, original?.takeUnless { originalKept }?.originalName ?: plan.names[i])
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                // Else it would stay pending, invisible, and the system deletes it after a week.
                check(resolver.update(uri, values, null, null) == 1) { "MediaStore publish failed" }
            }
        } catch (t: Throwable) {
            inserted.forEach { runCatching { resolver.delete(it, null, null) } }
            if (trashedOld.isNotEmpty()) runCatching { media.setTrashed(trashedOld, trashed = false, ask = false) }
            throw t
        }
        val names = inserted.mapIndexed { i, uri ->
            runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: plan.names[i]
        }
        ExportJob.Done(plan, inserted.map(Uri::toString), names, originalKept = originalKept)
    }

    /** The outcomes not yet in a manifest; a broken file counts as none (the files are in the gallery anyway). */
    private fun readPending(): List<ExportOutcome> = runCatching {
        if (!pendingFile.exists()) return@runCatching emptyList()
        val array = JSONArray(pendingFile.readText())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            val uris = o.getJSONArray("uris").let { u -> (0 until u.length()).map(u::getString) }
            ExportOutcome(o.getString("folder"), o.getBoolean("cuts"), ExportRecord(o.getLong("at"), o.getString("content"), uris), o.optBoolean("deleteClips", false))
        }
    }.getOrElse {
        Log.w(TAG, "Pending exports unreadable: ${it.javaClass.simpleName}")
        emptyList()
    }

    /** Change and write in one step: two writers (main thread, IO) must not leave the older list on disk. */
    private fun updatePending(change: (List<ExportOutcome>) -> List<ExportOutcome>) = synchronized(pendingLock) {
        val outcomes = _results.updateAndGet(change)
        try {
            writePending(outcomes)
        } catch (e: IOException) {
            // The list in memory is right; the file catches up with the next change.
            Log.w(TAG, "Pending exports not written: ${e.javaClass.simpleName}")
        }
    }

    private fun writePending(outcomes: List<ExportOutcome>) {
        if (outcomes.isEmpty()) {
            pendingFile.delete()
            return
        }
        val array = JSONArray()
        outcomes.forEach { o ->
            array.put(
                JSONObject()
                    .put("folder", o.folder)
                    .put("cuts", o.cuts)
                    .put("deleteClips", o.deleteClips)
                    .put("at", o.record.at)
                    .put("content", o.record.content)
                    .put("uris", JSONArray(o.record.uris)),
            )
        }
        writeAtomically(pendingFile, array.toString())
    }

    private fun Throwable.isNoSpace(): Boolean =
        generateSequence(this) { it.cause }.any { (it as? ErrnoException)?.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true }

    /** The cache file and its copy in the gallery side by side, with a margin. */
    private fun enoughSpace(dir: File, plan: ExportPlan): Boolean {
        // The film's bitrate grows about with its pixels.
        val bytesPerSecond = if (plan.cuts || plan.direct) CUTS_BYTES_PER_S else FILM_BYTES_PER_S * plan.width * plan.height / (1920 * 1080)
        val needed = 2 * plan.totalMs / 1000 * bytesPerSecond + MARGIN_BYTES
        return StatFs(dir.path).availableBytes > needed
    }

    companion object {
        private const val TAG = "FilmchenExport"
        private const val CACHE_DIR = "export"
        private const val PENDING_FILE = "filmchen-exports-pending.json"
        private const val PROGRESS_MS = 200L
        private const val CORRECTIONS = 30
        private const val PREVIEW_SHORT_SIDE = 720
        private const val PREVIEW_FREE_BYTES = 300_000_000L
        private const val PHOTO_FPS = 30
        private const val FAST_MAX_FPS = 60
        private const val PREFS = "filmchen-export"
        private const val PREF_BEST = "best"

        // Rough upper bounds: a 1080p film, clips that may be 4K as recorded.
        private const val FILM_BYTES_PER_S = 3_000_000L
        private const val CUTS_BYTES_PER_S = 15_000_000L
        private const val MARGIN_BYTES = 100_000_000L

        // Holds only the application context.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        var current: FilmchenExporter? = null
            private set

        /**
         * Whether a hardware H.264 encoder takes a [width] x [height] film at 30 fps (own clips' rate); either way
         * round, the Transformer may encode a portrait film turned. A software encoder alone would crawl through 4K.
         */
        fun encoderSupports(width: Int, height: Int): Boolean =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && !info.isSoftwareOnly && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H264, ignoreCase = true) } &&
                    runCatching {
                        val caps = checkNotNull(info.getCapabilitiesForType(MimeTypes.VIDEO_H264).videoCapabilities)
                        caps.areSizeAndRateSupported(width, height, 30.0) || caps.areSizeAndRateSupported(height, width, 30.0)
                    }.getOrDefault(false)
            }

        /** The one exporter of the process; [albumPath] e.g. "Movies/Falks Kamera". */
        fun get(context: Context, media: FilmchenMedia, albumPath: String): FilmchenExporter =
            current ?: synchronized(this) { current ?: FilmchenExporter(context, media, albumPath).also { current = it } }
    }
}

/** [speeds] for Media3, whose times count from the start of the clipped item. */
@OptIn(UnstableApi::class)
internal class PieceSpeedProvider(private val speeds: PieceSpeeds) : SpeedProvider {
    private fun clipMs(timeUs: Long) = speeds.startMs + timeUs / 1000.0

    override fun getSpeed(timeUs: Long): Float = speeds.rateAt(clipMs(timeUs)).toFloat()

    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long =
        speeds.nextChange(clipMs(timeUs))?.let { (it - speeds.startMs) * 1000 } ?: C.TIME_UNSET
}

/**
 * Effective clip end time in ms for [MediaItem.ClippingConfiguration]: picks the earlier of [pieceEndMs] and the
 * video track end [videoTrackEndMs] (so trailing audio never drifts subsequent pieces), ignoring any end <= [startMs].
 */
internal fun clipEndMs(startMs: Long, pieceEndMs: Long?, videoTrackEndMs: Long?): Long? {
    val validTrack = videoTrackEndMs?.takeIf { it > startMs }
    return listOfNotNull(pieceEndMs, validTrack).minOrNull()?.takeIf { it > startMs }
}

/**
 * Stereo downmix matrix for 1..8 input channels (mono, stereo, 3.0, 4.0, 5.0, 5.1, 6.1, 7.1), normalized so each
 * output channel's weights sum to at most 1 (preventing clipping).
 */
@OptIn(UnstableApi::class)
internal fun stereoDownmixMatrix(inChannels: Int): ChannelMixingMatrix {
    if (inChannels == 1 || inChannels == 2) return ChannelMixingMatrix.createForConstantGain(inChannels, 2)
    val c = 0.70710677f // -3 dB (1 / sqrt(2))
    val raw: FloatArray = when (inChannels) {
        // Row-major [inCh * 2 + outCh]: (L, R) per input channel.
        3 -> floatArrayOf(1f, 0f, 0f, 1f, c, c) // L, R, C
        4 -> floatArrayOf(1f, 0f, 0f, 1f, c, 0f, 0f, c) // L, R, Ls, Rs
        5 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, c, 0f, 0f, c) // L, R, C, Ls, Rs
        6 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, c, 0f, 0f, c) // 5.1: L, R, C, LFE, Ls, Rs
        7 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, c, 0f, 0f, c, 0.5f, 0.5f) // 6.1: + Cs
        8 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, c, 0f, 0f, c, c, 0f, 0f, c) // 7.1: + Lb, Rb
        else -> error("Unsupported channel count: $inChannels")
    }
    var sumL = 0f
    var sumR = 0f
    for (i in 0 until inChannels) {
        sumL += raw[i * 2]
        sumR += raw[i * 2 + 1]
    }
    val scale = 1f / maxOf(sumL, sumR, 1f)
    return ChannelMixingMatrix(inChannels, 2, FloatArray(raw.size) { raw[it] * scale })
}
