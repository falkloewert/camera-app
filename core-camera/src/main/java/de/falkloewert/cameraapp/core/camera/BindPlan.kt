package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.PhotoSize
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedProfile
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.PhysicalLens
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality

/**
 * What a bind of the current state would actually do, and with which failures already known. Two equal plans
 * mean the bound camera already runs that session: a queued request that adds nothing (an action that arrived
 * while another bind was running, e.g. a light reading or background capability enrichment that does not affect
 * the current session) is skipped instead of tearing the session down and opening it again.
 *
 * Every state and capability fact that changes what [CameraXEngine] binds belongs in here; a field left out
 * makes its change silently wait for the next real rebind (the request that should apply it is skipped as a duplicate).
 */
internal data class BindPlan(
    val attachment: Int,
    /** The primary camera: always the back one in dual, where a swap needs no rebind (#302). */
    val lens: LensFacing,
    val mode: CaptureMode,
    val dual: Boolean,
    /** A video recording is carried over the rebind (persistent recording, #195). */
    val recording: Boolean,
    /** The night extension session is bound. */
    val night: Boolean,
    /** The photo session belongs to astro mode (#224): fixed infinity focus, no Ultra HDR. */
    val astro: Boolean,
    /** The photo capture is bound as Ultra HDR. */
    val ultraHdr: Boolean,
    /** Frame of the photo capture; null outside photo mode. */
    val photoAspect: PhotoAspect?,
    /** Smaller size asked of the normal photo session (#225); null takes the largest. */
    val photoSize: PhotoSize?,
    /** Quality of normal video or time lapse; null outside those modes and in dual, which has its own. */
    val videoQuality: VideoQuality?,
    /** Target high-speed frame rate; null outside slow motion. */
    val slowMotionFps: Int?,
    /** High-speed profiles for the active lens in slow motion; empty in other modes. */
    val slowMotionProfiles: List<HighSpeedProfile>,
    /** The video session also binds a photo for a photo while recording (#195). */
    val videoPhoto: Boolean,
    /** The preview watches settled auto white balance for manual warmth shifts. */
    val watchWhiteBalance: Boolean,
    /** Non-null when capability scanning failed and the bind must retry/report instead of skipping. */
    val scanError: String?,
    /** The photo session also binds the zoom overview's lens (#380); null where there is none. */
    val overviewLens: PhysicalLens? = null,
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
    overviewFailed: Set<LensFacing> = emptySet(),
): BindPlan {
    val lens = state.lens
    val camera = caps.forFacing(lens)
    val videoMode = state.mode == CaptureMode.VIDEO
    val videoOrLapse = videoMode || state.mode == CaptureMode.TIME_LAPSE
    val night = extensionsAvailable && CameraStateReducer.nightActive(state, caps) && lens !in nightFailed
    val astro = CameraStateReducer.astroActive(state, caps)
    return BindPlan(
        attachment = attachment,
        lens = if (state.dual) LensFacing.BACK else lens,
        mode = state.mode,
        dual = state.dual,
        recording = state.isRecording && videoMode && !state.dual,
        night = night,
        astro = astro,
        ultraHdr = state.mode == CaptureMode.PHOTO && !state.dual && !state.astroMode &&
            camera?.supportsUltraHdr == true && lens !in ultraHdrFailed,
        photoAspect = state.settings.photoAspect.takeIf { state.mode == CaptureMode.PHOTO },
        // A refused night session is a normal one before the state has heard of it: it gets the wish too.
        photoSize = CameraStateReducer.requestedPhotoSize(
            if (lens in nightFailed) state.copy(nightRefused = state.nightRefused + lens) else state,
            caps,
        ),
        videoQuality = if (videoOrLapse && !state.dual) CameraStateReducer.videoQuality(state, camera) else null,
        slowMotionFps = state.slowMotionFps.takeIf { state.mode == CaptureMode.SLOW_MOTION },
        slowMotionProfiles = if (state.mode == CaptureMode.SLOW_MOTION) camera?.highSpeed.orEmpty() else emptyList(),
        videoPhoto = videoMode && !state.dual &&
            camera?.supportsVideoSnapshot == true && lens !in videoPhotoFailed,
        watchWhiteBalance = !state.dual && camera?.supportsManualWhiteBalance == true,
        scanError = caps.scanError,
        // Neither the night extension nor astro takes a second preview, and dual has its two cameras already.
        overviewLens = camera?.overviewLens()?.takeIf {
            state.mode == CaptureMode.PHOTO && !state.dual && !night && !astro &&
                lens == LensFacing.BACK && lens !in overviewFailed
        },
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

/**
 * PreviewView learns of a new session through posts from CameraX threads; a busy main thread delays them, so
 * a fresh bind is counted generously: within this window a rebind (fast taps) keeps its poll as before #199,
 * at normal pace the old session's STREAMING is trusted. A torn-down session that was still opening is #185.
 */
internal const val FRESH_BIND_MS = 250L

internal fun freshBind(sinceLastBindMs: Long): Boolean = sinceLastBindMs < FRESH_BIND_MS

/** Dual can take more than the ordinary 1.5 s frame wait. A lifecycle stop closes the pair and resets the wait. */
internal class DualPreviewStart {
    enum class Status { WAIT, READY, TIMEOUT }

    private var startedAt: Long? = null

    fun check(nowMs: Long, foreground: Boolean, streaming: Boolean): Status {
        if (!foreground) {
            startedAt = null
            return Status.WAIT
        }
        if (streaming) return Status.READY
        val start = startedAt ?: nowMs.also { startedAt = it }
        return if (nowMs - start >= 4_000L) Status.TIMEOUT else Status.WAIT
    }
}

/**
 * The bubble can trail the main preview by 300 ms. A rapid switch 240 ms after the first composite
 * broke the camera service on device (#283). Keep streaming through this short window, before freeze.
 */
internal fun dualWarmupRemaining(sinceFirstFrameMs: Long): Long =
    (500L - sinceFirstFrameMs).coerceIn(0L, 500L)
