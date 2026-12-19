package de.falkloewert.cameraapp.core.camera

import android.graphics.Bitmap
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality

/**
 * The preview as the window shows it (e.g. `PreviewView.getBitmap`) and the window's rotation
 * (`Surface.ROTATION_*`), which differs from 0 where a large screen ignores the portrait lock.
 */
class PreviewSnapshot(val bitmap: Bitmap, val displayRotation: Int)

sealed interface CameraAction {
    /**
     * Starts the camera for the current lens and mode; also the retry after a failed bind. [snapshot] returns
     * what the preview shows right now, called on the main thread: the dual camera's photo, since CameraX
     * composites the bubble into preview and video only. Without it a dual photo fails. [streaming] tells,
     * also on the main thread, whether the preview shows camera frames (e.g. `PreviewView.previewStreamState`):
     * a rebind waits for it, see `CameraXEngine.bind`. [beforeRebind] starts on the main thread right before a
     * rebind closes the running session, while the preview still shows its frames (e.g. to keep the last one).
     * Without a recording the session closes as soon as it suspends, so request the copy before that (#302);
     * it may suspend (the engine waits at most a short moment and reads the state again afterwards), and it is
     * not called when the rebind turns out to be a duplicate of the session already bound.
     */
    data class BindPreview(
        val surfaceProvider: Preview.SurfaceProvider,
        val lifecycleOwner: LifecycleOwner,
        val snapshot: (() -> PreviewSnapshot?)? = null,
        val streaming: (() -> Boolean)? = null,
        /** Select the surface implementation for this actual bind, after freezing the previous surface. */
        val preparePreview: ((dual: Boolean) -> Unit)? = null,
        val beforeRebind: (suspend () -> Unit)? = null,
    ) : CameraAction

    /** Releases the camera; a running recording is stopped. */
    data object UnbindPreview : CameraAction

    /**
     * Also while a video (not slow-motion or time-lapse) recording runs: the clip continues with the other lens.
     * The bound dual camera swaps frame and bubble without rebind, recording or not.
     */
    data class SelectLens(val facing: LensFacing) : CameraAction
    data class SelectMode(val mode: CaptureMode) : CameraAction

    /**
     * Dual camera on or off, see [CameraUiState.dual]; needs `supportsDual`, not while recording. Turning it on
     * in slow motion or time lapse switches to video, a later slow-motion or time-lapse mode turns it off.
     */
    data class SetDual(val enabled: Boolean) : CameraAction

    /** Night mode on (photo, dual off, see [CameraUiState.nightMode]) or off; any other mode turns it off too. */
    data class SetNightMode(val enabled: Boolean) : CameraAction

    /**
     * Astro mode on (photo, dual and night off, see [CameraUiState.astroMode], #224) or off; any other mode turns
     * it off too.
     */
    data class SetAstroMode(val enabled: Boolean) : CameraAction


    /** Moves the dual bubble, also while recording; no rebind. */
    data class SetBubbleCorner(val corner: BubbleCorner) : CameraAction

    /** Resizes the dual bubble, also while recording; no rebind. */
    data class SetBubbleSize(val size: BubbleSize) : CameraAction

    /** Changes the look of the dual bubble, also while recording; no rebind. */
    data class SetBubbleStyle(val style: BubbleStyle) : CameraAction

    /**
     * The looks the arrows step through; an empty set is ignored (one stays), a current look outside it moves on to
     * the next one in it. Also while recording; no rebind.
     */
    data class SetBubbleLooks(val looks: Set<BubbleStyle>) : CameraAction

    /** Changes the border color of the dual bubble's looks with a border, also while recording; no rebind. */
    data class SetBubbleBorderColor(val color: BubbleBorderColor) : CameraAction

    /**
     * Shows the dual bubble centered at ([x], [y]) in viewfinder fractions while a finger drags it or it springs
     * to a corner; changes no state, [SetBubbleCorner] ends the move. Ignored outside the dual camera.
     */
    data class MoveBubble(val x: Float, val y: Float) : CameraAction

    data class SetZoom(val ratio: Float) : CameraAction

    /**
     * More light for photos; a wish that applies where the lens can, see [CameraStateReducer.nightActive] and
     * [CameraStateReducer.flashActive]. Rebinds when night starts or ends, not while a photo is processed.
     */
    data class SetLight(val light: LightMode) : CameraAction

    /**
     * The host's light measurement, see [CameraUiState.sceneDark]. Rebinds when night starts or ends; ignored
     * while a photo is processed, so the host reports again once it is saved.
     */
    data class SetSceneDark(val dark: Boolean) : CameraAction

    /** Slow-motion capture rate in fps, one of the lens's `slowMotionRates`; rebinds in slow motion. */
    data class SetSlowMotionRate(val fps: Int) : CameraAction

    /** Time-lapse speed-up, an integer in [TimeLapse.MIN_FACTOR]..[TimeLapse.MAX_FACTOR]; applies from the next recording, no rebind. */
    data class SetTimeLapseFactor(val factor: Int) : CameraAction

    /** Automatic time-lapse speed: resolves to [TimeLapse.DEFAULT_FACTOR] for now (dynamic speed follows in #220). */
    data object SetTimeLapseAuto : CameraAction

    /** Time-lapse length target: unlimited, finished clip (Film) or camera run (Recording). */
    data class SetTimeLapseLengthMode(val mode: TimeLapseLengthMode) : CameraAction

    /** Chosen film or recording duration in ms for [mode] (clamped to the wheel range). */
    data class SetTimeLapseLength(val mode: TimeLapseLengthMode, val durationMs: Long) : CameraAction

    /** Photo frame; rebinds in photo mode, not while a photo is still processed. */
    data class SetPhotoAspect(val aspect: PhotoAspect) : CameraAction

    /** Video quality, one of the lens's `videoQualities`; rebinds in video and time lapse, not while recording. */
    data class SetVideoQuality(val quality: VideoQuality) : CameraAction

    /**
     * Light and video quality taken over from a backup (#110): stored as wishes whatever the current lens offers, the
     * way settings loaded at the start are, where [SetLight] and [SetVideoQuality] refuse what this lens lacks.
     */
    data class RestoreSettings(val light: LightMode, val videoQuality: VideoQuality?) : CameraAction

    /** Video torch on or off, also while recording; needs a lens with a flash unit, see [CameraUiState.torch]. */
    data class SetTorch(val enabled: Boolean) : CameraAction

    /** Subfolder for the next photos and recordings, see [CameraUiState.captureFolder]; no rebind, also while recording. */
    data class SetCaptureFolder(val subfolder: String?) : CameraAction

    /**
     * Rotation for captures and recordings (`Surface.ROTATION_*`), applied without rebind. The host app
     * sets it from its orientation listener.
     */
    data class SetTargetRotation(val rotation: Int) : CameraAction
    data object CapturePhoto : CameraAction

    /**
     * Aborts a running night photo without saving it. The engine closes and rebinds the night session, which
     * cancels the pending camera request, and discards its temporary file.
     */
    data object CancelNight : CameraAction

    /** Starts the long astro exposure on the bound astro mode (#224), after the stillness wait and countdown. */
    data object StartAstro : CameraAction

    /** Stops a running astro capture (#224): before the first frame it discards without saving, after it saves. */
    data object StopAstro : CameraAction

    /** Discards a running astro capture without saving it (the X before the first frame, #224). */
    data object CancelAstro : CameraAction

    /** Motion sensor reports shaking during an astro exposure (#224); drives the warning and the save hint. */
    data class AstroShake(val shaking: Boolean) : CameraAction

    /**
     * Focus and meter (AF + AE) on [point], e.g. from `PreviewView.meteringPointFactory`, which already
     * accounts for crop, rotation and front mirroring. Ignored while no camera is bound. Leaves exposure and
     * warmth as they are (#112): they last until [ResetAdjustments]. [x] and [y] are the same spot in viewfinder
     * fractions: the factory knows only the back camera of the dual pair, the engine converts them for the front one.
     */
    data class FocusAt(val point: MeteringPoint, val x: Float = 0.5f, val y: Float = 0.5f) : CameraAction

    /** Exposure compensation index, clamped to [CameraUiState.exposureRange]. */
    data class SetExposure(val index: Int) : CameraAction

    /** White balance shift -1 (cold) to 1 (warm), clamped; needs [CameraUiState.warmthAvailable]. */
    data class SetWarmth(val warmth: Float) : CameraAction

    /** Exposure and warmth back to neutral (#112), the one way besides the sliders themselves. */
    data object ResetAdjustments : CameraAction
    data object StartRecording : CameraAction
    data object StopRecording : CameraAction

    /** Pauses a running video recording, see [CameraUiState.isPaused]; not slow motion or time lapse. */
    data object PauseRecording : CameraAction

    /** Continues a paused recording in the same clip. */
    data object ResumeRecording : CameraAction
}
