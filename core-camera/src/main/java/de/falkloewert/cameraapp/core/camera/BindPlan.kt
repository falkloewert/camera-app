package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality

/**
 * What a bind of the current state would actually do, and with which failures already known. Two equal plans
 * mean the bound camera already runs that session: a queued request that adds nothing (an action that arrived
 * while another bind was running, e.g. a light reading) is skipped instead of tearing the session down and
 * opening it again.
 */
internal data class BindPlan(
    val attachment: Int,
    val lens: LensFacing,
    val mode: CaptureMode,
    val dual: Boolean,
    /** A video recording is carried over the rebind (persistent recording, #195). */
    val recording: Boolean,
    /** The night extension session is bound. */
    val night: Boolean,
    /** The photo capture is bound as Ultra HDR. */
    val ultraHdr: Boolean,
    /** Frame of the photo capture; null outside photo mode. */
    val photoAspect: PhotoAspect?,
    /** Quality of normal video or time lapse; null outside those modes. */
    val videoQuality: VideoQuality?,
    /** Target high-speed frame rate; null outside slow motion. */
    val slowMotionFps: Int?,
    /** The video session also binds a photo for a photo while recording (#195). */
    val videoPhoto: Boolean,
    val capabilities: CameraCapabilities,
)

/** The plan [state] would bind now; [extensionsAvailable] is false while the night extension manager is missing. */
internal fun bindPlan(
    state: CameraUiState,
    caps: CameraCapabilities,
    attachment: Int,
    extensionsAvailable: Boolean,
    nightFailed: Set<LensFacing> = emptySet(),
    ultraHdrFailed: Set<LensFacing> = emptySet(),
    videoPhotoFailed: Set<LensFacing> = emptySet(),
): BindPlan {
    val lens = state.lens
    val camera = caps.forFacing(lens)
    val videoMode = state.mode == CaptureMode.VIDEO
    val videoOrLapse = videoMode || state.mode == CaptureMode.TIME_LAPSE
    return BindPlan(
        attachment = attachment,
        lens = lens,
        mode = state.mode,
        dual = state.dual,
        recording = state.isRecording && videoMode && !state.dual,
        night = extensionsAvailable && CameraStateReducer.nightActive(state, caps) && lens !in nightFailed,
        ultraHdr = state.mode == CaptureMode.PHOTO && !state.dual &&
            camera?.supportsUltraHdr == true && lens !in ultraHdrFailed,
        photoAspect = state.settings.photoAspect.takeIf { state.mode == CaptureMode.PHOTO },
        videoQuality = if (videoOrLapse) CameraStateReducer.videoQuality(state, camera) else null,
        slowMotionFps = state.slowMotionFps.takeIf { state.mode == CaptureMode.SLOW_MOTION },
        videoPhoto = videoMode && !state.dual &&
            camera?.supportsVideoSnapshot == true && lens !in videoPhotoFailed,
        capabilities = caps,
    )
}

/**
 * A queued bind request is only skipped when the camera is actually bound, the UI is not waiting for a bind,
 * and the session this request would build is exactly the one [last] that is already running.
 */
internal fun canSkipRebind(last: BindPlan?, next: BindPlan, cameraBound: Boolean, status: BindingStatus): Boolean =
    cameraBound && status == BindingStatus.BOUND && last == next

/**
 * Whether a rebind before closing the old session has to wait for its first frame. A session that has been
 * bound for a while reports STREAMING exactly when it streams; right after a bind PreviewView still reports
 * the frames of the session before, so one poll is kept there (see `CameraXEngine.bind`).
 */
internal fun needsFirstFrameWait(streaming: Boolean?, error: Boolean, sinceLastBindMs: Long): Boolean =
    !error && (freshBind(sinceLastBindMs) || streaming == false)

internal fun freshBind(sinceLastBindMs: Long): Boolean = sinceLastBindMs < FIRST_FRAME_POLL_MS
