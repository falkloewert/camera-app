package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange

/** Asynchronous outcomes reported by an engine back into the reducer. */
sealed interface CameraEvent {
    /**
     * [exposureRange] and [warmthAvailable] describe what the bound session takes, [photoAspect] the frame its
     * photo capture delivers (null outside photo mode), [night] whether it runs the night extension, and
     * [nightRefused] whether night was wanted but the lens fell back to the normal session, [videoPhoto] whether
     * the video session also takes photos, see [CameraUiState].
     */
    data class Bound(
        val zoomRange: ZoomRange,
        val exposureRange: ExposureRange? = null,
        val warmthAvailable: Boolean = false,
        val photoAspect: PhotoAspect? = null,
        val night: Boolean = false,
        val nightRefused: Boolean = false,
        val videoPhoto: Boolean = false,
    ) : CameraEvent
    data class BindFailed(val error: CameraError) : CameraEvent

    /** The bound camera reports an error, e.g. in use by another app. */
    data class CameraUnavailable(val error: CameraError) : CameraEvent

    /** The camera is open again without error. */
    data object CameraRecovered : CameraEvent

    /**
     * The app left the foreground (lifecycle stop): CameraX detaches the use cases and drops the exposure
     * compensation, so the adjustments end here too.
     */
    data object Stopped : CameraEvent

    /** Processing progress of a running photo capture in percent (extensions such as night report it). */
    data class CaptureProgress(val percent: Int) : CameraEvent

    /** The camera's estimate for the night shot just taken, see [CameraUiState.nightTimes]. */
    data class CaptureEstimate(val times: NightTimes) : CameraEvent

    /** The bound night session's estimate before a shot, null where it gives none, see [CameraUiState.nightEstimateMs]. */
    data class NightEstimate(val millis: Long?) : CameraEvent

    /** Progress of a running astro capture (#224), emitted as frames arrive and on a short tick. */
    data class AstroProgress(
        val elapsedMs: Long,
        val totalMs: Long,
        val framesDone: Int,
        val preview: android.graphics.Bitmap? = null,
        val saving: Boolean = false,
    ) : CameraEvent

    /** A capture or recording ended; also ends a running recording. */
    data class Finished(val result: CameraResult) : CameraEvent
}

/** [accepted] false means the action was rejected: the state carries the reason, nothing must be done. */
data class Reduction(val state: CameraUiState, val accepted: Boolean)

/** Hardware-independent state logic shared by [CameraXEngine] and [FakeCameraEngine]. */
object CameraStateReducer {

    private val ROTATIONS = 0..3 // Surface.ROTATION_0..ROTATION_270

    /** The high-speed session runs on the main camera only, so there is nothing to zoom out to. */
    private const val SLOW_MOTION_MIN_ZOOM = 1f

    /**
     * Digital zoom on top of the longest lens a session reaches; beyond it the picture is visibly pixelated
     * (acceptance run 2026-11-30: slow motion at 5x kept 1/70 of the detail of 1x).
     */
    const val MAX_DIGITAL_ZOOM = 2f

    /** Modes the dual camera runs in: CameraX composites the bubble into a preview plus video capture. */
    val DUAL_MODES = setOf(CaptureMode.PHOTO, CaptureMode.VIDEO)

    /** Zoom limits of [range] as usable in [mode]. */
    private fun limits(mode: CaptureMode, range: ZoomRange): ZoomRange =
        if (mode == CaptureMode.SLOW_MOTION) range.withFloor(SLOW_MOTION_MIN_ZOOM) else range

    /**
     * [range] without its purely digital end: at most [MAX_DIGITAL_ZOOM] beyond the longest physical lens of
     * [camera] (in-sensor crops count, the Pixel 9 Pro back camera ends at 2 x 10x, its front at 2x). The
     * high-speed session runs on the main sensor only, so slow motion ends at [MAX_DIGITAL_ZOOM]. A camera
     * without lens data that zooms no wider than 1x is a single lens. The engines pass their bound range
     * through here.
     * ponytail: slow motion assumes the high-speed session never switches lenses, and a camera without lens
     * data but with zoom-out (hidden multi-camera, e.g. Samsung) keeps its full range; revisit when such a
     * device shows up in the acceptance run.
     */
    fun usefulZoom(range: ZoomRange, mode: CaptureMode, camera: CameraCapability?): ZoomRange {
        val lenses = camera?.physicalLenses.orEmpty()
        val longest = when {
            mode == CaptureMode.SLOW_MOTION -> 1f
            lenses.isNotEmpty() -> lenses.maxOf { it.relativeZoom }
            range.min >= 1f -> 1f
            else -> return range
        }
        return ZoomRange(range.min, range.max.coerceAtMost(longest * MAX_DIGITAL_ZOOM).coerceAtLeast(range.min))
    }

    /** A device without the wished lens (front-only tablet) starts on the one it has. */
    fun withExistingLens(state: CameraUiState, caps: CameraCapabilities): CameraUiState {
        if (!caps.isScanned || caps.forFacing(state.lens) != null) return state
        val lens = LensFacing.entries.firstOrNull { caps.forFacing(it) != null } ?: return state
        return state.copy(
            lens = lens,
            longExposure = state.longExposure && caps.forFacing(lens)?.supportsLongExposure == true,
            zoomRatio = 1f,
            mode = if (supports(state.mode, lens, caps)) state.mode else CaptureMode.VIDEO,
            nightMode = state.nightMode && caps.forFacing(lens)?.supportsNight == true,
        )
    }

    /** Video sub-modes that need a lens capability; elsewhere they fall back to normal video. */
    fun supports(mode: CaptureMode, lens: LensFacing, caps: CameraCapabilities): Boolean {
        val camera = caps.forFacing(lens)
        return when (mode) {
            CaptureMode.SLOW_MOTION -> camera?.supportsSlowMotion == true
            CaptureMode.TIME_LAPSE -> camera?.supportsTimeLapse == true
            CaptureMode.PHOTO, CaptureMode.VIDEO -> true
        }
    }

    /**
     * Whether the photo binding of [state] runs the night extension: night mode, or auto night in a dark scene; on a
     * lens that offers night and has not refused it.
     */
    fun nightActive(state: CameraUiState, caps: CameraCapabilities): Boolean =
        (state.nightMode || state.settings.light == LightMode.AUTO_NIGHT && state.sceneDark) &&
            state.mode == CaptureMode.PHOTO && !state.dual && !state.astroMode && !state.longExposure &&
            caps.forFacing(state.lens)?.supportsNight == true && state.lens !in state.nightRefused

    fun supportsLongExposure(state: CameraUiState, caps: CameraCapabilities): Boolean =
        caps.forFacing(state.lens)?.supportsLongExposure == true

    /** The astro mode of [state] runs a photo capture on a lens that supports it (#224). */
    fun astroActive(state: CameraUiState, caps: CameraCapabilities): Boolean =
        state.astroMode && state.mode == CaptureMode.PHOTO && !state.dual && !state.nightMode &&
            caps.forFacing(state.lens)?.supportsAstro == true

    /**
     * A photo can be taken while recording (#195): a normal video recording, not stopping, on a bound session that
     * binds an image capture next to the video; the dual camera saves the composited preview like its photos.
     * Slow motion and time lapse never (their sessions take no third stream).
     */
    fun videoPhotoReady(state: CameraUiState): Boolean =
        state.isRecording && state.mode == CaptureMode.VIDEO && !state.isStopping && state.binding == BindingStatus.BOUND &&
            (state.dual || state.boundVideoPhoto)

    /**
     * Whether the photo capture of [state] fires the flash: chosen, photo mode, a lens with a flash unit. Never
     * in a night session (the engine asks its bound session, which may not match the wish while it rebinds) nor
     * in a dual photo, which is a snapshot of the preview, nor in night mode.
     */
    fun flashActive(state: CameraUiState, caps: CameraCapabilities, nightSession: Boolean): Boolean =
        state.settings.light == LightMode.FLASH && state.mode == CaptureMode.PHOTO && !state.dual && !state.nightMode && !state.longExposure &&
            caps.forFacing(state.lens)?.hasFlashUnit == true && !nightSession

    /**
     * Whether the torch shines: wished, a video mode or the dual camera (#123), a bound camera with a flash unit. In
     * the dual camera only the camera bound for the frame takes controls (CameraX composites the other one in), so a
     * back camera in the bubble stays dark; after a live swap the bound camera sits in the bubble and still lights.
     */
    fun torchActive(state: CameraUiState, caps: CameraCapabilities): Boolean {
        if (!state.torch || state.binding != BindingStatus.BOUND) return false
        if (state.dual) {
            val boundLens = if (state.liveSwapped) state.lens.other() else state.lens
            return caps.forFacing(boundLens)?.hasFlashUnit == true
        }
        return state.mode != CaptureMode.PHOTO && !state.liveSwapped && caps.forFacing(state.lens)?.hasFlashUnit == true
    }

    private fun LensFacing.other() = if (this == LensFacing.BACK) LensFacing.FRONT else LensFacing.BACK

    /**
     * Whether the screen shines as ring light around the viewfinder (#123): the torch wish where a face is in the
     * picture, on the front lens (photo too, a steady light instead of a flash, Falk 2026-12-11) and in the dual
     * camera (the bubble). Never in night mode, which offers no light.
     */
    fun ringLightActive(state: CameraUiState): Boolean =
        state.torch && state.binding == BindingStatus.BOUND && !state.nightMode && !state.longExposure && (state.dual || state.lens == LensFacing.FRONT)

    /** A lens that can light at all: its flash unit, or the screen in front of it as ring light. */
    fun canLight(camera: CameraCapability?): Boolean = camera?.hasFlashUnit == true || camera?.facing == LensFacing.FRONT

    /**
     * Quality a normal video or time-lapse binding of [state] on [camera] records: the wish where the lens has
     * it, else the highest the lens offers; null for a lens that reports none. Slow motion picks its own
     * high-speed quality.
     */
    fun videoQuality(state: CameraUiState, camera: CameraCapability?): VideoQuality? {
        val offered = camera?.videoQualities.orEmpty()
        return state.settings.videoQuality?.takeIf { it in offered } ?: offered.maxOrNull()
    }

    /**
     * Whether a session of [mode] on [camera] can shift the white balance: the high-speed session and the
     * night extension take no manual white balance.
     */
    fun warmthSupported(mode: CaptureMode, nightSession: Boolean, camera: CameraCapability?): Boolean =
        camera?.supportsManualWhiteBalance == true && mode != CaptureMode.SLOW_MOTION && !nightSession

    fun reduce(
        state: CameraUiState,
        action: CameraAction,
        caps: CameraCapabilities,
    ): Reduction =
        when (action) {
            is CameraAction.BindPreview ->
                accept(state.copy(binding = BindingStatus.BINDING, cameraError = null, liveSwapped = false).withoutOffer())

            // Pending captures fail with the closed camera; resetting keeps a lost callback from sticking.
            CameraAction.UnbindPreview -> accept(
                state.copy(binding = BindingStatus.UNBOUND, cameraError = null, liveSwapped = false)
                    .withoutPendingPhotos()
                    .withoutOffer(),
            )

            is CameraAction.SelectLens -> when {
                action.facing == state.lens -> ignore(state)
                // Each dual swap closes and reopens both cameras; one on top of a running one leaves the camera
                // service busy (Falk 2026-12-01: rapid double taps hung the camera), so it waits for the last.
                state.dual && state.binding == BindingStatus.BINDING -> ignore(state)
                // The composition swaps roles, the clip goes on; the binding follows once the recording ends.
                state.dual && state.isRecording && !state.isStopping ->
                    accept(state.copy(lens = action.facing, liveSwapped = !state.liveSwapped, zoomRatio = 1f))
                // A video recording survives the rebind (persistent recording); slow motion, time lapse and
                // the dual camera (its swap) record on one binding only.
                state.isRecording && (state.mode != CaptureMode.VIDEO || state.isStopping || state.dual) ->
                    reject(state, CameraErrorCode.NOT_READY, "${state.mode} recording running")
                // A rebind would fail the pending capture (a night shot takes seconds).
                state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                caps.forFacing(action.facing) == null ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.facing} camera")
                else -> accept(
                    rebinding(
                        state.copy(
                            lens = action.facing,
                            longExposure = state.longExposure && caps.forFacing(action.facing)?.supportsLongExposure == true,
                            zoomRatio = state.zoomRange.clamp(1f),
                            // Slow motion and time lapse are not offered by every lens, fall back to normal video.
                            mode = if (supports(state.mode, action.facing, caps)) state.mode else CaptureMode.VIDEO,
                            // Night mode likewise falls back to the normal photo.
                            nightMode = state.nightMode && caps.forFacing(action.facing)?.supportsNight == true &&
                                action.facing !in state.nightRefused,
                            astroMode = state.astroMode && caps.forFacing(action.facing)?.supportsAstro == true,
                        ),
                    ),
                )
            }

            is CameraAction.SelectMode -> when {
                action.mode == state.mode && !state.nightMode && !state.astroMode && !state.longExposure -> ignore(state)
                // Like a swap, a dual rebind waits for the one before.
                state.dual && state.binding == BindingStatus.BINDING -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                // A rebind or switch to video would fail or race with the pending photo capture.
                state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                // Night or astro mode back to photo: the same session where auto night runs anyway (a dark scene).
                action.mode == state.mode -> state.copy(nightMode = false, astroMode = false, longExposure = false).let {
                    accept(
                        if (state.longExposure || nightActive(it, caps) != nightActive(state, caps) || it.astroMode != state.astroMode) rebinding(it) else it,
                    )
                }
                !supports(action.mode, state.lens, caps) && !caps.isScanned ->
                    reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                action.mode == CaptureMode.SLOW_MOTION && !caps.isEnriched -> awaitingEnrichment(state)
                !supports(action.mode, state.lens, caps) ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.mode} on ${state.lens}")
                else -> {
                    // A zoom-out from the previous mode must not carry into slow motion.
                    val range = usefulZoom(limits(action.mode, state.zoomRange), action.mode, caps.forFacing(state.lens))
                    accept(
                        rebinding(
                            state.copy(
                                mode = action.mode,
                                dual = state.dual && action.mode in DUAL_MODES,
                                nightMode = false,
                                longExposure = false,
                                astroMode = false,
                                zoomRange = range,
                                zoomRatio = range.clamp(state.zoomRatio),
                            ),
                        ),
                    )
                }
            }

            is CameraAction.SetDual -> when {
                action.enabled == state.dual -> ignore(state)
                // Also while dual goes off: reopened before the dual cameras closed, the camera service failed
                // for seconds (Falk 2026-12-16, #185: Dual tapped quickly, "Kamera nicht verfuegbar").
                state.binding == BindingStatus.BINDING -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                // A rebind would fail the pending capture (a night shot takes seconds); a dual photo is a snapshot
                // taken already, only its file is still written.
                !state.dual && state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                action.enabled && !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                action.enabled && !caps.isEnriched -> awaitingEnrichment(state)
                action.enabled && !caps.supportsDual -> reject(state, CameraErrorCode.UNSUPPORTED, "no dual camera")
                else -> accept(
                    rebinding(
                        state.copy(
                            dual = action.enabled,
                            mode = if (action.enabled && state.mode !in DUAL_MODES) CaptureMode.VIDEO else state.mode,
                            nightMode = state.nightMode && !action.enabled,
                            longExposure = false,
                            astroMode = state.astroMode && !action.enabled,
                        ),
                    ),
                )
            }

            is CameraAction.SetNightMode -> when {
                action.enabled == state.nightMode -> ignore(state)
                state.dual && state.binding == BindingStatus.BINDING -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                // A rebind would fail the pending capture (a night shot takes seconds).
                state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                action.enabled && !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                action.enabled && !caps.isEnriched -> awaitingEnrichment(state)
                action.enabled && (caps.forFacing(state.lens)?.supportsNight != true || state.lens in state.nightRefused) ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no night mode on ${state.lens}")
                else -> {
                    val range = usefulZoom(limits(CaptureMode.PHOTO, state.zoomRange), CaptureMode.PHOTO, caps.forFacing(state.lens))
                    val next = state.copy(
                        nightMode = action.enabled,
                        longExposure = false,
                        astroMode = false,
                        mode = CaptureMode.PHOTO,
                        dual = false,
                        zoomRange = range,
                        zoomRatio = range.clamp(state.zoomRatio),
                    )
                    val changes = state.longExposure || nightActive(next, caps) != nightActive(state, caps) || next.mode != state.mode ||
                        next.dual != state.dual || next.astroMode != state.astroMode
                    accept(if (changes) rebinding(next) else next)
                }
            }

            CameraAction.WakeLongExposure -> {
                val capture = state.astroCapture
                if (state.stackScreenSaver && capture != null) {
                    accept(state.copy(astroCapture = capture.copy(lastWakeMs = capture.elapsedMs)))
                } else ignore(state)
            }

            is CameraAction.SetTrailKind -> when {
                action.kind == state.trailKind -> ignore(state)
                state.astroCapture != null -> reject(state, CameraErrorCode.NOT_READY, "capture running")
                else -> accept(state.copy(trailKind = action.kind))
            }

            CameraAction.SetLongExposure -> when {
                state.longExposure -> ignore(state)
                state.dual && state.binding == BindingStatus.BINDING -> ignore(state)
                state.photosInProgress > 0 || state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "capture running")
                !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                !supportsLongExposure(state, caps) -> reject(state, CameraErrorCode.UNSUPPORTED, "no manual exposure on ${state.lens}")
                else -> {
                    val range = usefulZoom(limits(CaptureMode.PHOTO, state.zoomRange), CaptureMode.PHOTO, caps.forFacing(state.lens))
                    accept(rebinding(state.copy(
                        mode = CaptureMode.PHOTO,
                        longExposure = true,
                        nightMode = false,
                        astroMode = false,
                        dual = false,
                        zoomRange = range,
                        zoomRatio = range.clamp(state.zoomRatio),
                    )))
                }
            }

            is CameraAction.SetAstroMode -> when {
                action.enabled == state.astroMode -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                action.enabled && !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                action.enabled && caps.forFacing(state.lens)?.supportsAstro != true ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no astro mode on ${state.lens}")
                else -> {
                    val range = usefulZoom(limits(CaptureMode.PHOTO, state.zoomRange), CaptureMode.PHOTO, caps.forFacing(state.lens))
                    val next = state.copy(
                        astroMode = action.enabled,
                        longExposure = false,
                        nightMode = false,
                        mode = CaptureMode.PHOTO,
                        dual = false,
                        zoomRange = range,
                        zoomRatio = range.clamp(state.zoomRatio),
                    )
                    val changes = next.astroMode != state.astroMode || nightActive(next, caps) != nightActive(state, caps) ||
                        next.mode != state.mode || next.dual != state.dual
                    accept(if (changes) rebinding(next) else next)
                }
            }

            // Only the composition changes, nothing in the state.
            is CameraAction.MoveBubble ->
                if (state.dual && action.x.isFinite() && action.y.isFinite()) accept(state) else ignore(state)

            // Only the composition changes, no rebind, so also while recording.
            is CameraAction.SetBubbleCorner ->
                if (action.corner == state.bubbleCorner) ignore(state) else accept(state.copy(bubbleCorner = action.corner))
            is CameraAction.SetBubbleSize ->
                if (action.size == state.bubbleSize) ignore(state) else accept(state.withSettings { copy(bubbleSize = action.size) })
            is CameraAction.SetBubbleStyle ->
                if (action.style == state.bubbleStyle) ignore(state) else accept(state.withSettings { copy(bubbleStyle = action.style) })
            // A look that is no longer ticked moves on to the next ticked one; the last tick cannot go.
            is CameraAction.SetBubbleLooks ->
                if (action.looks.isEmpty() || action.looks == state.settings.bubbleLooks) {
                    ignore(state)
                } else {
                    accept(
                        state.withSettings {
                            copy(bubbleLooks = action.looks, bubbleStyle = bubbleStyle.takeIf { it in action.looks } ?: bubbleStyle.steppedIn(action.looks, 1))
                        },
                    )
                }
            is CameraAction.SetBubbleBorderColor ->
                if (action.color == state.settings.bubbleBorderColor) ignore(state) else accept(state.withSettings { copy(bubbleBorderColor = action.color) })

            is CameraAction.SetZoom -> when {
                !action.ratio.isFinite() -> reject(state, CameraErrorCode.INVALID_ARGUMENT, "zoom is not finite")
                state.nightCaptureRunning || state.astroCapture != null -> ignore(state)
                else -> {
                    // After a live swap the camera in the frame is not the one the zoom control reaches; the engine
                    // crops it instead.
                    val zoom = (if (state.liveSwapped) DualLayout.SWAPPED_ZOOM else state.zoomRange).clamp(action.ratio)
                    if (zoom == state.zoomRatio) ignore(state) else accept(state.copy(zoomRatio = zoom))
                }
            }

            is CameraAction.SetLight -> {
                val camera = caps.forFacing(state.lens)
                val next = state.copy(settings = state.settings.copy(light = action.light))
                val nightChanges = nightActive(next, caps) != nightActive(state, caps)
                when {
                    action.light == state.settings.light -> ignore(state)
                    action.light != LightMode.OFF && !caps.isScanned ->
                        reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                    action.light == LightMode.AUTO_NIGHT && !caps.isEnriched -> awaitingEnrichment(state)
                    action.light == LightMode.AUTO_NIGHT && camera?.supportsNight != true ->
                        reject(state, CameraErrorCode.UNSUPPORTED, "no night mode on ${state.lens}")
                    action.light == LightMode.FLASH && camera?.hasFlashUnit != true ->
                        reject(state, CameraErrorCode.UNSUPPORTED, "no flash on ${state.lens}")
                    // A rebind would fail the pending capture (a night shot takes seconds).
                    nightChanges && state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                    // Only the photo binding changes, and only when night starts or ends; the flash needs no rebind.
                    else -> accept(if (nightChanges) rebinding(next) else next)
                }
            }

            // A measurement, no user choice: no rejection while a photo is processed, the host reports again.
            is CameraAction.SetSceneDark -> {
                val next = state.copy(sceneDark = action.dark)
                val nightChanges = nightActive(next, caps) != nightActive(state, caps)
                when {
                    action.dark == state.sceneDark -> ignore(state)
                    nightChanges && state.photosInProgress > 0 -> ignore(state)
                    else -> accept(if (nightChanges) rebinding(next) else next)
                }
            }

            is CameraAction.RestoreSettings -> {
                val camera = caps.forFacing(state.lens)
                val next = state.copy(settings = state.settings.copy(light = action.light, videoQuality = action.videoQuality))
                val nightChanges = nightActive(next, caps) != nightActive(state, caps)
                when {
                    next.settings == state.settings -> ignore(state)
                    state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                    nightChanges && state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                    else -> {
                        val qualityChanges = (state.mode == CaptureMode.VIDEO || state.mode == CaptureMode.TIME_LAPSE) &&
                            videoQuality(next, camera) != videoQuality(state, camera)
                        accept(if (nightChanges || qualityChanges) rebinding(next) else next)
                    }
                }
            }

            is CameraAction.SetSlowMotionRate -> when {
                action.fps == state.slowMotionFps -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                !caps.isScanned || !caps.isEnriched -> awaitingEnrichment(state)
                action.fps !in caps.forFacing(state.lens)?.slowMotionRates.orEmpty() ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.fps} fps slow motion on ${state.lens}")
                else -> state.copy(slowMotionFps = action.fps).let {
                    accept(if (state.mode == CaptureMode.SLOW_MOTION) rebinding(it) else it)
                }
            }

            is CameraAction.SetTimeLapseFactor -> when {
                action.factor == state.timeLapseFactor -> ignore(state)
                state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                action.factor !in TimeLapse.FACTORS ->
                    reject(state, CameraErrorCode.INVALID_ARGUMENT, "no ${action.factor}x time lapse")
                else -> accept(state.copy(timeLapseFactor = action.factor))
            }

            is CameraAction.SetPhotoAspect -> when {
                action.aspect == state.settings.photoAspect -> ignore(state)
                // A rebind would fail the pending capture (a night shot takes seconds).
                state.mode == CaptureMode.PHOTO && state.photosInProgress > 0 ->
                    reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                // The frame of the old session no longer counts; the viewfinder shows the wish until the next bind.
                else -> state.copy(settings = state.settings.copy(photoAspect = action.aspect), boundPhotoAspect = null).let {
                    accept(if (state.mode == CaptureMode.PHOTO) rebinding(it) else it)
                }
            }

            is CameraAction.SetVideoQuality -> {
                val camera = caps.forFacing(state.lens)
                when {
                    action.quality == state.settings.videoQuality -> ignore(state)
                    state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "recording running")
                    !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                    action.quality !in camera?.videoQualities.orEmpty() ->
                        reject(state, CameraErrorCode.UNSUPPORTED, "no ${action.quality} video on ${state.lens}")
                    else -> state.copy(settings = state.settings.copy(videoQuality = action.quality)).let {
                        val rebind = (state.mode == CaptureMode.VIDEO || state.mode == CaptureMode.TIME_LAPSE) &&
                            videoQuality(it, camera) != videoQuality(state, camera)
                        accept(if (rebind) rebinding(it) else it)
                    }
                }
            }

            // Also while recording: it gets dark in the middle of a clip.
            is CameraAction.SetTorch -> when {
                action.enabled == state.torch -> ignore(state)
                action.enabled && !caps.isScanned -> reject(state, CameraErrorCode.NOT_READY, "capabilities not scanned yet")
                // The front lens and the dual camera light with the screen (ring light, see ringLightActive).
                action.enabled && !canLight(caps.forFacing(state.lens)) && !state.dual ->
                    reject(state, CameraErrorCode.UNSUPPORTED, "no torch on ${state.lens}")
                else -> accept(state.copy(torch = action.enabled))
            }

            // A running recording keeps the folder it started with (the engine reads it at the start).
            is CameraAction.SetCaptureFolder ->
                if (action.subfolder == state.captureFolder) ignore(state) else accept(state.copy(captureFolder = action.subfolder))

            is CameraAction.SetTargetRotation -> when {
                action.rotation !in ROTATIONS ->
                    reject(state, CameraErrorCode.INVALID_ARGUMENT, "invalid rotation ${action.rotation}")
                action.rotation == state.targetRotation -> ignore(state)
                else -> accept(state.copy(targetRotation = action.rotation))
            }

            CameraAction.CapturePhoto -> when {
                // A photo while filming (#195), also paused; the clip goes on.
                state.isRecording ->
                    if (videoPhotoReady(state)) {
                        accept(triggered(state, ShutterTrigger.VIDEO_PHOTO).copy(photosInProgress = state.photosInProgress + 1))
                    } else {
                        reject(state, CameraErrorCode.NOT_READY, "no photo while this recording")
                    }
                state.astroMode || state.longExposure -> reject(state, CameraErrorCode.NOT_READY, "stack needs its own capture action")
                state.mode != CaptureMode.PHOTO || state.binding != BindingStatus.BOUND ->
                    reject(state, CameraErrorCode.NOT_READY, "photo needs bound photo mode")
                // The bound session decides, not the wish: a lens may have fallen back to normal photos.
                state.boundNight -> accept(
                    state.copy(
                        photosInProgress = state.photosInProgress + 1,
                        nightCaptureRunning = true,
                        captureProgress = null,
                        nightTimes = null,
                    ),
                )
                else -> accept(triggered(state, ShutterTrigger.PHOTO).copy(photosInProgress = state.photosInProgress + 1))
            }

            CameraAction.StartAstro -> when {
                !astroActive(state, caps) && !(state.longExposure && supportsLongExposure(state, caps) &&
                    state.mode == CaptureMode.PHOTO && !state.dual && !state.astroMode && !state.nightMode) ->
                    reject(state, CameraErrorCode.NOT_READY, "stack needs a capable lens and mode")
                state.binding != BindingStatus.BOUND || state.isRecording -> reject(state, CameraErrorCode.NOT_READY, "camera not ready for astro")
                state.astroCapture != null || state.photosInProgress > 0 -> reject(state, CameraErrorCode.NOT_READY, "photo in progress")
                else -> accept(state.copy(photosInProgress = state.photosInProgress + 1, astroCapture = AstroCapture()))
            }

            CameraAction.CancelAstro -> {
                val capture = state.astroCapture
                if (capture == null || capture.saving) ignore(state) else accept(state.abortAstro())
            }

            CameraAction.StopAstro -> {
                val capture = state.astroCapture
                when {
                    capture == null || capture.saving -> ignore(state)
                    // Before the first frame the X only aborts, nothing is saved.
                    capture.framesDone == 0 -> accept(state.abortAstro())
                    else -> accept(state.copy(astroCapture = capture.copy(saving = true, shaking = false)))
                }
            }

            is CameraAction.AstroShake -> {
                val capture = state.astroCapture
                if (capture == null || capture.saving || capture.shaking == action.shaking) {
                    ignore(state)
                } else {
                    accept(state.copy(astroCapture = capture.copy(shaking = action.shaking)))
                }
            }

            // A tap on a dead or not yet bound viewfinder is no error, there is just nothing to focus.
            // Exposure and warmth last across taps (#112, before 2026-12-11 a tap reset them).
            // After a live swap the control reaches the camera in the bubble, not the one tapped.
            is CameraAction.FocusAt ->
                if (state.binding == BindingStatus.BOUND && !state.liveSwapped && !state.longExposure) accept(state) else ignore(state)

            // Like the sliders: after a live swap it would reach the bubble camera mid-clip.
            CameraAction.ResetAdjustments ->
                if (state.liveSwapped || (state.exposureEv == 0f && state.warmth == 0f)) ignore(state) else accept(state.copy(exposureEv = 0f, warmth = 0f))

            // Like a tap, a late slider move on a dead or rebinding viewfinder is no error.
            is CameraAction.SetExposure -> {
                val range = state.exposureRange
                when {
                    state.binding != BindingStatus.BOUND || state.liveSwapped -> ignore(state)
                    range == null -> reject(state, CameraErrorCode.UNSUPPORTED, "no exposure compensation")
                    else -> range.clamp(action.index).let {
                        val ev = (it * range.stepEv).coerceIn(-MAX_EXPOSURE_EV, MAX_EXPOSURE_EV)
                        if (ev == state.exposureEv) ignore(state) else accept(state.copy(exposureEv = ev))
                    }
                }
            }

            is CameraAction.SetWarmth -> when {
                action.warmth.isNaN() -> reject(state, CameraErrorCode.INVALID_ARGUMENT, "warmth is NaN")
                state.binding != BindingStatus.BOUND -> ignore(state)
                !state.warmthAvailable -> reject(state, CameraErrorCode.UNSUPPORTED, "no white balance shift")
                else -> action.warmth.coerceIn(-1f, 1f).let {
                    if (it == state.warmth) ignore(state) else accept(state.copy(warmth = it))
                }
            }

            CameraAction.StartRecording -> when {
                state.mode == CaptureMode.PHOTO || state.binding != BindingStatus.BOUND || state.isRecording || state.photosInProgress > 0 ->
                    reject(state, CameraErrorCode.NOT_READY, "recording needs bound video mode")
                else -> accept(triggered(state, ShutterTrigger.RECORDING_START).copy(isRecording = true))
            }

            // Stays "recording" until the engine reports Finished (stopping is asynchronous).
            // Unbind and rebind end a running recording the same way, see [BindPreview]/[UnbindPreview].
            CameraAction.StopRecording ->
                if (state.isRecording && !state.isStopping) accept(state.copy(isStopping = true)) else ignore(state)

            // A recording that just ended on its own takes a late tap silently, like a late stop.
            CameraAction.PauseRecording -> when {
                !state.isRecording || state.isStopping || state.isPaused -> ignore(state)
                state.mode != CaptureMode.VIDEO -> reject(state, CameraErrorCode.NOT_READY, "${state.mode} does not pause")
                else -> accept(state.copy(isPaused = true))
            }

            CameraAction.ResumeRecording ->
                if (state.isPaused && !state.isStopping) accept(state.copy(isPaused = false)) else ignore(state)
        }

    private fun awaitingEnrichment(state: CameraUiState) =
        reject(state, CameraErrorCode.NOT_READY, "capability scan still in progress")

    /** Re-evaluate the latest plan on every Finished. Only the last outstanding capture may start a rebind. */
    internal fun reconcileSession(state: CameraUiState, bound: BindPlan, next: BindPlan): CameraUiState {
        if (state.isRecording || state.photosInProgress > 0) return state
        if (state.binding != BindingStatus.BOUND && state.binding != BindingStatus.UNAVAILABLE) return state
        // A clip carried over a lens switch has now ended. That alone does not change the video session.
        val running = if (bound.recording) bound.copy(recording = false) else bound
        return if (running == next) state else rebinding(state)
    }

    fun reduce(state: CameraUiState, event: CameraEvent): CameraUiState = when (event) {
        // The wish for exposure and white balance stays (#112); what the new session takes is CameraUiState.effectiveExposure.
        is CameraEvent.Bound -> {
            val range = limits(state.mode, event.zoomRange)
            state.copy(
                binding = BindingStatus.BOUND,
                cameraError = null,
                zoomRange = range,
                zoomRatio = range.clamp(state.zoomRatio),
                exposureRange = event.exposureRange,
                warmthAvailable = event.warmthAvailable,
                boundPhotoAspect = event.photoAspect,
                boundNight = event.night,
                boundVideoPhoto = event.videoPhoto,
                nightEstimateMs = null,
                nightRefused = if (event.nightRefused) state.nightRefused + state.lens else state.nightRefused,
                // The lens fell back to the normal session: night mode would only pretend.
                nightMode = state.nightMode && !event.nightRefused,
            )
        }
        // A running recording stays until its Finished: the engine stops it, the clip is still saved. A failed dual
        // camera (the other camera busy) ends, so the retry brings back the single camera.
        is CameraEvent.BindFailed -> state.withoutOffer().copy(
            binding = BindingStatus.FAILED,
            dual = false,
            liveSwapped = false,
            cameraError = null,
            lastResult = CameraResult.Failed(event.error),
            resultSeq = state.resultSeq + 1,
        )
        // Late camera state callbacks of an already released binding must not change anything.
        is CameraEvent.CameraUnavailable ->
            if (state.binding == BindingStatus.BOUND || state.binding == BindingStatus.UNAVAILABLE) {
                state.copy(binding = BindingStatus.UNAVAILABLE, cameraError = event.error)
            } else {
                state
            }
        // The camera closes, and with it the torch; it stays off when the app comes back.
        CameraEvent.Stopped -> state.copy(torch = false)
        CameraEvent.CameraRecovered ->
            if (state.binding == BindingStatus.UNAVAILABLE) {
                state.copy(binding = BindingStatus.BOUND, cameraError = null)
            } else {
                state
            }
        is CameraEvent.CaptureProgress ->
            if (state.nightCaptureRunning) state.copy(captureProgress = event.percent.coerceIn(0, 100)) else state
        is CameraEvent.CaptureEstimate ->
            if (state.nightCaptureRunning) state.copy(nightTimes = event.times) else state
        is CameraEvent.NightEstimate ->
            if (state.boundNight) state.copy(nightEstimateMs = event.millis?.takeIf { it > 0 }) else state
        is CameraEvent.AstroProgress ->
            state.astroCapture?.let { capture ->
                state.copy(
                    astroCapture = capture.copy(
                        elapsedMs = maxOf(capture.elapsedMs, event.elapsedMs.coerceAtLeast(0)),
                        totalMs = event.totalMs.coerceAtLeast(0),
                        framesDone = maxOf(capture.framesDone, event.framesDone.coerceAtLeast(0)),
                        preview = event.preview ?: capture.preview,
                        saving = capture.saving || event.saving,
                    ),
                )
            } ?: state
        is CameraEvent.Finished -> {
            // A late photo result must never wipe an active recording; distinguish photo results explicitly.
            val isPhotoResult = (event.result is CameraResult.Saved && event.result.mode == CaptureMode.PHOTO) ||
                (event.result is CameraResult.Failed && event.result.error.code == CameraErrorCode.CAPTURE_FAILED)
            val photo = isPhotoResult || (!state.isRecording && !isClip(event.result))
            val pending = if (photo) (state.photosInProgress - 1).coerceAtLeast(0) else state.photosInProgress
            val endedRecording = state.isRecording && !photo
            val next = state.copy(
                isRecording = if (endedRecording) false else state.isRecording,
                isStopping = if (endedRecording) false else state.isStopping,
                isPaused = if (endedRecording) false else state.isPaused,
                photosInProgress = pending,
                lastResult = event.result,
                resultSeq = state.resultSeq + 1,
            ).let { if (pending == 0) it.withoutPendingPhotos() else it }
                // A live swap ends with the recording: the binding follows, with the camera in the frame as main.
                .let { if (state.liveSwapped && endedRecording) rebinding(it) else it }
            when {
                endedRecording -> triggered(next, ShutterTrigger.RECORDING_STOP)
                // The night shot's and astro shot's sound and flash say "done".
                photo && (state.nightCaptureRunning || state.astroCapture != null) && event.result is CameraResult.Saved ->
                    triggered(next, ShutterTrigger.PHOTO)
                else -> next
            }
        }
    }

    private fun CameraUiState.withoutPendingPhotos() =
        copy(photosInProgress = 0, nightCaptureRunning = false, captureProgress = null, nightTimes = null, astroCapture = null)

    private fun CameraUiState.abortAstro() =
        copy(astroCapture = null, photosInProgress = (photosInProgress - 1).coerceAtLeast(0)).let {
            if (it.photosInProgress == 0) it.withoutPendingPhotos() else it
        }

    /** Nothing to adjust until the next [CameraEvent.Bound]; the wish ([CameraUiState.exposureEv], warmth) stays. */
    private fun CameraUiState.withoutOffer() = copy(exposureRange = null, warmthAvailable = false)

    private fun isClip(result: CameraResult) = result is CameraResult.Saved && result.mode != CaptureMode.PHOTO

    private fun triggered(state: CameraUiState, trigger: ShutterTrigger) =
        state.copy(lastTrigger = trigger, triggerSeq = state.triggerSeq + 1)

    /** Only an attached preview has a binding to redo; the new session takes the wish again, see [CameraEvent.Bound]. */
    /** Every new binding binds [CameraUiState.lens] as main camera, so a live swap ends with it. */
    private fun rebinding(state: CameraUiState): CameraUiState =
        if (state.binding == BindingStatus.UNBOUND) {
            state.copy(liveSwapped = false)
        } else {
            state.copy(binding = BindingStatus.BINDING, cameraError = null, liveSwapped = false).withoutOffer()
        }

    private inline fun CameraUiState.withSettings(change: CaptureSettings.() -> CaptureSettings) = copy(settings = settings.change())

    private fun accept(state: CameraUiState) = Reduction(state, accepted = true)

    private fun ignore(state: CameraUiState) = Reduction(state, accepted = false)

    private fun reject(state: CameraUiState, code: CameraErrorCode, message: String) =
        Reduction(
            state.copy(
                lastRejection = CameraError(code, message),
                rejectionSeq = state.rejectionSeq + 1,
            ),
            accepted = false,
        )
}
