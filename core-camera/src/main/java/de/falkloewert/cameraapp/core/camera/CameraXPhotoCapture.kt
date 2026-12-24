package de.falkloewert.cameraapp.core.camera

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageCaptureLatencyEstimate
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import de.falkloewert.cameraapp.core.camera.media.NightPhoto
import de.falkloewert.cameraapp.core.camera.media.SnapshotPhoto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.util.concurrent.Executor

/** Photos: the ordinary shot, the night shot through a cache file, the dual snapshot and the night estimate. */
internal class PhotoCapture(
    private val context: Context,
    private val mainExecutor: Executor,
    private val scope: CoroutineScope,
    private val fileScope: CoroutineScope,
    private val state: StateFlow<CameraUiState>,
    private val useCases: BoundUseCases,
    private val attachment: () -> PreviewAttachment?,
    private val contentValues: (CaptureMode, String, String?) -> ContentValues,
    private val emit: (CameraEvent) -> Unit,
) {
    /** Asks the bound night session for its estimate while no shot runs, see [watchNightEstimate]. */
    private var nightEstimateJob: Job? = null

    /** The night photo in flight, from the shutter press until it is saved into MediaStore. */
    @Volatile
    private var activeNightShot: NightShot? = null

    /** One night capture and its temporary cache file; [canceled] stays readable from the saving coroutine. */
    private class NightShot(val file: File) {
        @Volatile
        var canceled = false
    }

    /** Cancels the night shot in flight, its callbacks then do nothing; the file stays for [clearNightCache]. */
    fun abandonNightShot() {
        activeNightShot?.let { it.canceled = true }
        activeNightShot = null
    }

    fun stopNightEstimate() {
        nightEstimateJob?.cancel()
        nightEstimateJob = null
    }

    /**
     * The night pill's seconds (#142): the extension's estimate follows the scene, so it is read once a second while
     * [capture] is bound and no shot runs (a running shot keeps its own [CameraUiState.nightTimes]). Not in
     * the background: the stopped app keeps its binding, but the extension session may be closed and throw.
     */
    fun watchNightEstimate(capture: ImageCapture) {
        nightEstimateJob?.cancel()
        nightEstimateJob = scope.launch(Dispatchers.Main) {
            // Let the engine's bindInternal() finish and yield the frame to Compose before the first synchronous
            // vendor IPC call to realtimeCaptureLatencyEstimate.
            yield()
            while (isActive) {
                val started = attachment()?.lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
                val current = state.value
                if (started && current.binding == BindingStatus.BOUND && !current.nightCaptureRunning) {
                    val millis = runCatching { capture.realtimeCaptureLatencyEstimate }
                        .onFailure { Log.w(TAG, "Night estimate failed", it) }
                        .getOrNull()
                        ?.takeIf { it != ImageCaptureLatencyEstimate.UNDEFINED_IMAGE_CAPTURE_LATENCY }
                        ?.let { it.captureLatencyMillis + it.processingLatencyMillis }
                    if (millis != current.nightEstimateMs) emit(CameraEvent.NightEstimate(millis))
                }
                delay(NIGHT_ESTIMATE_INTERVAL_MS)
            }
        }
    }

    fun takePhoto() {
        if (state.value.dual) return takeDualPhoto()
        // CAPTURE_FAILED marks it a photo result: while recording any other failure would read as the end of the clip.
        val capture = useCases.imageCapture ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no image capture bound"))
        if (useCases.boundNight) return takeNightPhoto(capture)
        val folder = state.value.captureFolder
        val options = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder),
        ).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureProcessProgressed(progress: Int) {
                    emit(CameraEvent.CaptureProgress(progress))
                }

                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val uri = outputFileResults.savedUri
                    emit(
                        if (uri != null) {
                            CameraEvent.Finished(CameraResult.Saved(uri.toString(), CaptureMode.PHOTO, subfolder = folder))
                        } else {
                            failure(CameraErrorCode.CAPTURE_FAILED, "no URI returned")
                        },
                    )
                }

                override fun onError(exception: ImageCaptureException) {
                    // Attribute a failed shot to its original pipeline before Finished reconciles the plan.
                    // A closed camera (home, lens switch) or full storage says nothing about that pipeline.
                    if (exception.imageCaptureError == ImageCapture.ERROR_CAPTURE_FAILED ||
                        exception.imageCaptureError == ImageCapture.ERROR_UNKNOWN
                    ) {
                        if (capture.outputFormat == ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) {
                            Log.w(TAG, "Ultra HDR capture failed for ${state.value.lens}, rebinding with JPEG", exception)
                            useCases.ultraHdrFailed += state.value.lens
                        }
                    }
                    emit(failure(CameraErrorCode.CAPTURE_FAILED, exception.message))
                }
            },
        )
    }

    /**
     * A night shot writes into a cache file instead of MediaStore: CameraX can finish or drop an aborted extension
     * request without a callback, and a canceled photo must never appear in the gallery. Only a still-active shot
     * moves its file into MediaStore.
     */
    private fun takeNightPhoto(capture: ImageCapture) {
        val lens = state.value.lens
        val folder = state.value.captureFolder
        val values = contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder)
        val pressedAt = SystemClock.elapsedRealtime()
        // A closing extension session throws here (see watchNightEstimate); the shot goes on without an estimate.
        val estimate = runCatching { capture.realtimeCaptureLatencyEstimate }
            .onFailure { Log.w(TAG, "Night estimate failed", it) }
            .getOrNull()
        if (estimate != null) {
            Log.i(TAG, "Night shot: estimate capture ${estimate.captureLatencyMillis} ms + processing ${estimate.processingLatencyMillis} ms")
            if (estimate != ImageCaptureLatencyEstimate.UNDEFINED_IMAGE_CAPTURE_LATENCY) {
                emit(CameraEvent.CaptureEstimate(NightTimes(estimate.captureLatencyMillis, estimate.processingLatencyMillis)))
            }
        }
        clearNightCache()
        val dir = File(context.cacheDir, NIGHT_CACHE_DIR).apply { mkdirs() }
        val shot = NightShot(File(dir, "night-${SystemClock.elapsedRealtime()}-${System.nanoTime()}.jpg"))
        activeNightShot = shot
        val options = ImageCapture.OutputFileOptions.Builder(shot.file).build()
        try {
            capture.takePicture(
                options,
                mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onCaptureProcessProgressed(progress: Int) {
                        if (activeNightShot !== shot || shot.canceled) return
                        Log.i(TAG, "Night shot: progress $progress % after ${SystemClock.elapsedRealtime() - pressedAt} ms")
                        emit(CameraEvent.CaptureProgress(progress))
                    }

                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        if (activeNightShot !== shot || shot.canceled) {
                            shot.file.delete()
                            return
                        }
                        Log.i(TAG, "Night shot: captured after ${SystemClock.elapsedRealtime() - pressedAt} ms, saving")
                        fileScope.launch { finishNightShot(shot, values, folder, pressedAt) }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (activeNightShot !== shot || shot.canceled) {
                            Log.i(TAG, "Night shot: canceled, callback ignored (${exception.message})")
                            shot.file.delete()
                            return
                        }
                        activeNightShot = null
                        shot.file.delete()
                        if (exception.imageCaptureError == ImageCapture.ERROR_CAPTURE_FAILED ||
                            exception.imageCaptureError == ImageCapture.ERROR_UNKNOWN
                        ) {
                            Log.w(TAG, "Night capture failed for $lens, rebinding without", exception)
                            useCases.nightFailed += lens
                        }
                        emit(failure(CameraErrorCode.CAPTURE_FAILED, exception.message))
                    }
                },
            )
        } catch (t: Throwable) {
            if (activeNightShot === shot) activeNightShot = null
            shot.file.delete()
            Log.w(TAG, "Night capture could not start", t)
            emit(failure(CameraErrorCode.CAPTURE_FAILED, t.message))
        }
    }

    private suspend fun finishNightShot(shot: NightShot, values: ContentValues, folder: String?, pressedAt: Long) {
        fun active() = activeNightShot === shot && !shot.canceled
        val result = try {
            val uri = NightPhoto.save(context, shot.file, values, ::active)
            if (uri == null) {
                Log.i(TAG, "Night shot: canceled, temp file dropped")
                null
            } else {
                Log.i(TAG, "Night shot: saved after ${SystemClock.elapsedRealtime() - pressedAt} ms")
                CameraResult.Saved(uri, CaptureMode.PHOTO, subfolder = folder)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Night shot could not be saved", t)
            CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}"))
        } finally {
            shot.file.delete()
        }
        withContext(Dispatchers.Main) {
            if (!active()) {
                if (result is CameraResult.Saved) {
                    fileScope.launch { runCatching { context.contentResolver.delete(result.uri.toUri(), null, null) } }
                }
                if (activeNightShot === shot) activeNightShot = null
                return@withContext
            }
            activeNightShot = null
            if (result != null) emit(CameraEvent.Finished(result))
        }
    }

    fun cancelNightCapture() {
        val shot = activeNightShot
        shot?.canceled = true
        activeNightShot = null
        shot?.file?.delete()
        clearNightCache()
        Log.i(TAG, "Night shot: canceled")
    }

    fun clearNightCache() {
        File(context.cacheDir, NIGHT_CACHE_DIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * The composited preview as it is on screen right now, saved as photo, upright for the way the phone is held.
     * ponytail: screen resolution and no EXIF; capture the composited frame if CameraX ever composites an image
     * capture.
     */
    private fun takeDualPhoto() {
        val snapshot = attachment()?.snapshot?.invoke()
            ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no preview snapshot"))
        val clockwise = DualLayout.snapshotTurn(snapshot.displayRotation, state.value.targetRotation)
        val folder = state.value.captureFolder
        val values = contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder)
        fileScope.launch {
            val result = try {
                CameraResult.Saved(SnapshotPhoto.save(context, snapshot.bitmap, clockwise, values).toString(), CaptureMode.PHOTO, subfolder = folder)
            } catch (t: Throwable) {
                Log.w(TAG, "Dual photo could not be saved", t)
                CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "${t::class.simpleName}: ${t.message}"))
            }
            withContext(Dispatchers.Main) { emit(CameraEvent.Finished(result)) }
        }
    }
}

private const val TAG = ENGINE_TAG

private const val NIGHT_ESTIMATE_INTERVAL_MS = 1_000L

/** Cache folder for night captures until they are saved or canceled; never visible in the gallery. */
private const val NIGHT_CACHE_DIR = "night-capture"
