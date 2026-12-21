package de.falkloewert.cameraapp.core.camera

import android.view.Surface
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlin.math.roundToInt

/** Largest brightness change the focus slider offers and the wish may hold, in EV (like Google Camera). */
const val MAX_EXPOSURE_EV = 2f

enum class CaptureMode { PHOTO, VIDEO, SLOW_MOTION, TIME_LAPSE }

/** Frame of a photo by its [long] and [short] side; the portrait viewfinder shows it upright (3:4, 9:16). */
enum class PhotoAspect(val long: Int, val short: Int) { RATIO_4_3(4, 3), RATIO_16_9(16, 9) }

/**
 * More light for a photo, one choice (Falk's decision 2026-12-01, like Google Camera): [OFF] neither,
 * [AUTO_NIGHT] the night extension once the host reports a dark scene (see [CameraUiState.sceneDark]),
 * [FLASH] the flash on every shot.
 */
enum class LightMode { OFF, AUTO_NIGHT, FLASH }

/**
 * The user's lasting choices from the settings sheet, kept across app starts by the host app. They are wishes:
 * each applies only where the lens and mode can (see [CameraStateReducer.nightActive],
 * [CameraStateReducer.flashActive], [CameraStateReducer.videoQuality]), so a detour to the other lens does not
 * overwrite them.
 */
data class CaptureSettings(
    val photoAspect: PhotoAspect = PhotoAspect.RATIO_4_3,
    val light: LightMode = LightMode.AUTO_NIGHT,
    /** Wanted quality of normal video and time lapse; null records the highest the lens offers. */
    val videoQuality: VideoQuality? = null,
    /** How large the dual bubble is (pinch or handle on the bubble, Issue #70); kept across app starts. */
    val bubbleSize: BubbleSize = BubbleSize.MEDIUM,
    /** Look of the dual bubble (rounding, border), stepped by the arrows; kept across app starts. */
    val bubbleStyle: BubbleStyle = BubbleStyle.CAPSULE,
    /** The looks the arrows step through; never empty (the settings sheet keeps one ticked). */
    val bubbleLooks: Set<BubbleStyle> = BubbleStyle.entries.toSet(),
    /** Border color of the looks with a border. */
    val bubbleBorderColor: BubbleBorderColor = BubbleBorderColor.WHITE,
)

/** What the user just triggered, for instant feedback (sound, flash, haptic) before any result exists. */
enum class ShutterTrigger {
    /** A photo capture was accepted. */
    PHOTO,

    /** A recording start was accepted. */
    RECORDING_START,

    /** A recording ended and its file is closed, so a sound can no longer end up in the clip. */
    RECORDING_STOP,

    /** A photo while recording (#195): no sound and no haptic tick, both would end up in the clip. */
    VIDEO_PHOTO,
}

/**
 * [UNAVAILABLE]: bound, but the camera reports an error (see [CameraUiState.cameraError]), the preview is
 * dead until it recovers to [BOUND].
 */
enum class BindingStatus { UNBOUND, BINDING, BOUND, UNAVAILABLE, FAILED }

enum class CameraErrorCode {
    /** CAMERA permission missing. */
    PERMISSION_MISSING,
    BIND_FAILED,
    CAPTURE_FAILED,
    RECORDING_FAILED,

    /** Recording ended early (source inactive, storage full, limit reached) but the file is usable. */
    RECORDING_INTERRUPTED,

    /** A parameter is outside its valid values (e.g. rotation). */
    INVALID_ARGUMENT,

    // Camera state errors after a successful bind (CameraX CameraState.StateError):
    CAMERA_IN_USE,
    MAX_CAMERAS_IN_USE,
    CAMERA_DISABLED,
    CAMERA_FATAL_ERROR,
    DO_NOT_DISTURB,

    /** Any other camera error reported by CameraX (recoverable or stream config). */
    CAMERA_ERROR,

    /** Lens or mode is not offered by the device (per capabilities). */
    UNSUPPORTED,

    /** Wrong mode, not bound yet, capabilities not scanned yet, or a recording is running. */
    NOT_READY,
}

data class CameraError(val code: CameraErrorCode, val message: String? = null)

/** Outcome of a capture, recording or bind. */
sealed interface CameraResult {
    /**
     * [uri] is the MediaStore content URI as string, kept free of android.net.Uri for JVM tests.
     * [endReason] is set when a recording ended early but the file is usable. [subfolder] is the
     * [CameraUiState.captureFolder] the file went into (it may have changed since, a night shot takes seconds).
     */
    data class Saved(
        val uri: String,
        val mode: CaptureMode,
        val endReason: CameraError? = null,
        val subfolder: String? = null,
        /** An astro shot (#224) saw a real shake during exposure outside the pickup buffer. */
        val shakeWarning: Boolean = false,
    ) : CameraResult
    data class Failed(val error: CameraError) : CameraResult
}

data class CameraUiState(
    val binding: BindingStatus = BindingStatus.UNBOUND,
    /** Set while [binding] is [BindingStatus.UNAVAILABLE]. */
    val cameraError: CameraError? = null,
    val lens: LensFacing = LensFacing.BACK,
    val mode: CaptureMode = CaptureMode.PHOTO,
    /**
     * Dual camera (photo or video mode only): [lens] fills the frame, the other camera sits in a bubble at
     * [bubbleCorner] in [bubbleSize] and always shows its default zoom; zoom, focus and exposure act on [lens].
     */
    val dual: Boolean = false,
    /**
     * Night mode of the mode bar (photo only, never with [dual], #142): the photo session runs night always, not only
     * in a dark scene; no flash. Ends with any other mode, with dual or on a lens without night. Not kept across starts.
     */
    val nightMode: Boolean = false,
    /** Independent light-trail mode, reset on restart. A running stack shares astroCapture with Astro. */
    val longExposure: Boolean = false,
    /** Variant of the next long exposure, reset on restart. */
    val trailKind: TrailKind = TrailKind.LIGHT,
    /**
     * Astro mode of the night choice (#224): long multi-frame photo with manual exposure and fixed infinity focus;
     * needs a lens with [CameraCapability.supportsAstro]. Exclusive with [nightMode] and [dual], not kept across starts.
     */
    val astroMode: Boolean = false,
    /**
     * A running astro exposure (#224): elapsed and planned time, completed frames, latest preview and shake warning.
     * Null outside an astro capture. While it is set the pending photo counts in [photosInProgress].
     */
    val astroCapture: AstroCapture? = null,
    /**
     * Where the dual bubble sits; kept when dual ends, so it comes back in the same corner. It starts top left, the
     * app's switches sit top right (#125).
     */
    val bubbleCorner: BubbleCorner = BubbleCorner.TOP_LEFT,
    /**
     * A dual recording swapped frame and bubble without rebind: [lens] fills the frame, but the bound main camera
     * (the other one) sits in the bubble, so the frame zooms by a crop only (see [DualLayout.SWAPPED_ZOOM]) until
     * the recording ends and the binding follows.
     */
    val liveSwapped: Boolean = false,
    val zoomRatio: Float = 1f,
    /** Limits of the bound camera, fixed 1x until the first successful bind. */
    val zoomRange: ZoomRange = ZoomRange.FIXED,
    /** Chosen slow-motion capture rate in fps; null takes the highest the camera offers. */
    val slowMotionFps: Int? = null,
    /** Chosen time-lapse speed-up, one of [TimeLapse.FACTORS]. */
    val timeLapseFactor: Int = TimeLapse.DEFAULT_FACTOR,
    /** The host measures a dark scene; with [LightMode.AUTO_NIGHT] the photo session then runs night. */
    val sceneDark: Boolean = false,
    /** Lenses whose night session failed (bind, stream or capture); they take normal photos from then on. */
    val nightRefused: Set<LensFacing> = emptySet(),
    val settings: CaptureSettings = CaptureSettings(),
    /**
     * Torch or ring light requested; it shines where the session has one (see
     * [CameraStateReducer.torchActive]). Not a lasting setting: leaving the app switches it off.
     */
    val torch: Boolean = false,
    /**
     * Subfolder below the app's album for every capture, e.g. `Filmchen/2026-12-07`: recordings (video, dual, slow
     * motion, time lapse) under Movies, photos (also dual) under Pictures; null saves into the album itself. Read
     * when a recording starts or a photo is taken, and reported back in [CameraResult.Saved.subfolder].
     */
    val captureFolder: String? = null,
    /**
     * Frame the bound photo capture really delivers; it can differ from the wish where a session (night,
     * Ultra HDR) offers no such size. Kept through rebinds until the next bind reports, so the viewfinder does
     * not jump; null outside photo mode, before the first photo bind and after a new wish.
     */
    val boundPhotoAspect: PhotoAspect? = null,
    /** The bound session runs the night extension; false where it fell back to a normal photo session. */
    val boundNight: Boolean = false,
    /**
     * The bound video session also takes a photo while recording (#195): an image capture bound next to the video,
     * where the lens guarantees the stream combination and the bind took it. Dual photos come from the preview.
     */
    val boundVideoPhoto: Boolean = false,
    val isRecording: Boolean = false,
    /** A stop was accepted; the recording ends (and a time lapse is saved, which takes a while) with Finished. */
    val isStopping: Boolean = false,
    /**
     * The running video recording is paused: the clip gets no frames until resumed and goes on without a gap.
     * Slow motion and time lapse do not pause (high-speed session, retimed clip).
     */
    val isPaused: Boolean = false,
    /** Accepted photo captures whose result is still pending (a night shot takes seconds). */
    val photosInProgress: Int = 0,
    /**
     * The pending photos are night shots: their [ShutterTrigger.PHOTO] comes when the photo is saved, not on
     * the shutter press, since the phone has to stay still until then.
     */
    val nightCaptureRunning: Boolean = false,
    /** Processing progress of the pending night shot in percent, null while the camera reports none. */
    val captureProgress: Int? = null,
    /** How long the steps of the pending night shot take; null where the camera gives no estimate (#142). */
    val nightTimes: NightTimes? = null,
    /**
     * The bound night session's estimate for a shot taken now, in ms (capture and processing, without saving); it
     * follows the scene and drives the night pill's seconds. Null without night binding or where the camera gives
     * no estimate (#142).
     */
    val nightEstimateMs: Long? = null,
    /** Exposure compensation the bound session offers; null where it offers none (or nothing is bound). */
    val exposureRange: ExposureRange? = null,
    /**
     * Chosen brightness in EV (at most [MAX_EXPOSURE_EV] either way), 0 = neutral. Like [warmth] it is one global
     * wish (#112): it stays across taps, mode and lens changes and app starts until [CameraAction.ResetAdjustments].
     * In EV, not as index, because cameras differ in step size. What the camera gets is [effectiveExposure].
     */
    val exposureEv: Float = 0f,
    /** The bound session can shift the white balance (not in slow motion or a night session). */
    val warmthAvailable: Boolean = false,
    /** White balance shift, -1 (cold) to 1 (warm); 0 is the camera's auto white balance. A lasting wish, see [exposureEv]. */
    val warmth: Float = 0f,
    /** Rotation applied to captures, `Surface.ROTATION_*`. */
    val targetRotation: Int = Surface.ROTATION_0,
    /** Last capture, recording or bind outcome; never overwritten by rejected actions. */
    val lastResult: CameraResult? = null,
    /** Counts [lastResult] updates, so two equal results in a row still arrive as new state. */
    val resultSeq: Long = 0,
    /** Last [ShutterTrigger]; the capture start, not the save result (saving takes time). */
    val lastTrigger: ShutterTrigger? = null,
    /** Counts [lastTrigger] updates, same purpose as [resultSeq]. */
    val triggerSeq: Long = 0,
    /** Last rejected action (wrong mode, unsupported, not ready); separate so it keeps [lastResult]. */
    val lastRejection: CameraError? = null,
    /** Counts [lastRejection] updates, same purpose as [resultSeq]. */
    val rejectionSeq: Long = 0,
) {
    /** The exposure index the bound session takes: the wish in its steps and range, 0 where it offers none. */
    val effectiveExposure: Int
        get() = exposureRange?.let {
            val ev = exposureEv.takeIf { v -> v.isFinite() } ?: 0f
            it.clamp((ev / it.stepEv).roundToInt())
        } ?: 0

    /** The warmth the bound session takes: the wish where it can shift the white balance, else neutral. */
    val effectiveWarmth: Float get() = if (warmthAvailable) warmth else 0f

    /** Size of the dual bubble; lives in [settings], so it is kept when dual ends and across app starts. */
    val bubbleSize: BubbleSize get() = settings.bubbleSize

    /** Look of the dual bubble, kept like [bubbleSize]. */
    val bubbleStyle: BubbleStyle get() = settings.bubbleStyle
}

/**
 * The camera's estimate before a night shot in ms (#142): [captureMs] exposing the frames, [processingMs] merging
 * them. Saving the photo after that is not in it.
 */
data class NightTimes(val captureMs: Long, val processingMs: Long)
