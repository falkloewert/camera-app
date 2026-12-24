package de.falkloewert.cameraapp.core.camera

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.CameraInfo
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.media.AstroPhoto
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor

/**
 * Astro captures (#224): an own Camera2 session in place of the CameraX preview. The engine provides the bound
 * camera, ends the running session ([unbind]) and binds again afterwards ([requestBind]).
 */
internal class AstroControl(
    private val context: Context,
    private val mainExecutor: Executor,
    private val scope: CoroutineScope,
    private val state: StateFlow<CameraUiState>,
    private val capabilities: StateFlow<CameraCapabilities>,
    private val boundCameraInfo: () -> CameraInfo?,
    private val attached: () -> Boolean,
    private val stopRecording: () -> Unit,
    private val unbind: () -> Unit,
    private val requestBind: () -> Unit,
    private val contentValues: (CaptureMode, String, String?) -> ContentValues,
    private val mediaConfig: MediaConfig,
    private val dispatch: (CameraAction) -> Unit,
    private val emit: (CameraEvent) -> Unit,
) {
    /** Running astro capture (#224) and the short settle job before it opens its own Camera2 session. */
    private var astroSession: AstroCameraSession? = null
    private var astroStartJob: Job? = null
    @Volatile private var lastAstroShakeElapsedMs: Long? = null

    /** A shake during the capture, remembered for the warning of the result. */
    fun shake() {
        astroSession?.let { lastAstroShakeElapsedMs = it.elapsedMs() }
    }

    /** Ends the capture together with the rest of the bound session. */
    fun release() {
        astroStartJob?.cancel()
        astroStartJob = null
        astroSession?.cancel()
        astroSession = null
        lastAstroShakeElapsedMs = null
    }

    /**
     * Starts the astro capture (#224): closes the CameraX preview and opens the own Camera2 session after a short
     * settle (the camera service needs the old session closed, as with dual and night sessions).
     */
    fun startAstroCapture() {
        if (astroSession != null || astroStartJob?.isActive == true) return
        val current = state.value
        val cameraCaps = capabilities.value.forFacing(current.lens)
            ?: return emit(failure(CameraErrorCode.CAPTURE_FAILED, "no camera for astro"))
        val cameraId = cameraCaps.cameraId
        val lens = current.lens
        val rotation = current.targetRotation
        val aspect = current.settings.photoAspect
        val folder = current.captureFolder
        lastAstroShakeElapsedMs = null
        val boundInfo = boundCameraInfo()
        stopRecording()
        unbind()
        var sessionRef: AstroCameraSession? = null
        astroStartJob = scope.launch {
            if (boundInfo != null) {
                withTimeoutOrNull(ASTRO_CLOSE_TIMEOUT_MS) { awaitClosed(listOf(boundInfo), mainExecutor) }
            }
            delay(ASTRO_SESSION_SETTLE_MS)
            if (state.value.astroCapture == null) return@launch
            val created = AstroCameraSession(
                context = context,
                cameraId = cameraId,
                lensFacing = lens,
                targetRotation = rotation,
                aspect = aspect,
                subfolder = folder,
                mainExecutor = mainExecutor,
                longExposure = current.longExposure,
                trailKind = current.trailKind,
                previewEnabled = { !state.value.stackScreenSaver },
                zoom = current.zoomRatio,
                compensation = current.effectiveExposure,
                save = { frame, degrees, metadata ->
                    val values = contentValues(CaptureMode.PHOTO, Environment.DIRECTORY_PICTURES, folder)
                    if (metadata != null) {
                        values.put(MediaStore.MediaColumns.DISPLAY_NAME, MediaNaming.fileName(mediaConfig, CaptureMode.PHOTO, metadata.started))
                        values.put(MediaStore.MediaColumns.DATE_TAKEN, metadata.started.toEpochMilli())
                    }
                    AstroPhoto.save(context, frame, degrees, values, metadata)
                },
                shakeWarning = { manual, elapsed -> astroShakeWarning(lastAstroShakeElapsedMs, elapsed, manual) },
                onProgress = { elapsedMs, totalMs, frames, preview, saving ->
                    if (astroSession === sessionRef) emit(CameraEvent.AstroProgress(elapsedMs, totalMs, frames, preview, saving))
                },
                onFinished = { result ->
                    if (astroSession === sessionRef) {
                        astroSession = null
                        lastAstroShakeElapsedMs = null
                        emit(CameraEvent.Finished(result))
                        if (attached() &&
                            (state.value.binding == BindingStatus.BOUND || state.value.binding == BindingStatus.BINDING)
                        ) {
                            requestBind()
                        }
                    }
                },
            )
            sessionRef = created
            astroSession = created
            created.start()
        }
    }

    fun stopAstroCapture() {
        val session = astroSession
        if (state.value.astroCapture == null) {
            // The reducer already aborted the state (X before the first frame): drop the frames without saving.
            astroStartJob?.cancel()
            astroStartJob = null
            astroSession = null
            session?.cancel()
            lastAstroShakeElapsedMs = null
            if (state.value.binding == BindingStatus.BOUND) requestBind()
        } else if (session != null && session.hasFrames()) {
            session.stop(manual = true)
        } else {
            astroStartJob?.cancel()
            astroStartJob = null
            astroSession = null
            session?.cancel()
            lastAstroShakeElapsedMs = null
            emit(failure(CameraErrorCode.CAPTURE_FAILED, "no astro frames"))
            if (state.value.binding == BindingStatus.BOUND) requestBind()
        }
    }

    fun cancelAstroCapture() {
        astroStartJob?.cancel()
        astroStartJob = null
        val session = astroSession
        astroSession = null
        session?.cancel()
        lastAstroShakeElapsedMs = null
        if (attached() && state.value.binding == BindingStatus.BOUND) requestBind()
    }

    /**
     * The app left the foreground with a stack pending: a long exposure saves its finished frames (#135), astro
     * drops them and clears the pending photo.
     */
    fun interruptAstro() {
        val current = state.value
        if (current.longExposure && current.astroCapture != null) {
            if (!current.astroCapture.saving) dispatch(CameraAction.StopAstro)
            return
        }
        if (astroSession == null && astroStartJob?.isActive != true && state.value.astroCapture == null) return
        astroStartJob?.cancel()
        astroStartJob = null
        val session = astroSession
        astroSession = null
        session?.cancel()
        lastAstroShakeElapsedMs = null
        if (state.value.astroCapture != null) {
            emit(failure(CameraErrorCode.CAPTURE_FAILED, "astro interrupted"))
        }
    }
}

/** Allow physical CameraX teardown to finish after CLOSED before opening Camera2 directly. */
private const val ASTRO_SESSION_SETTLE_MS = 150L

/** Max time astro waits reactively for the CameraX preview camera to reach CLOSED (#224). */
private const val ASTRO_CLOSE_TIMEOUT_MS = 300L
