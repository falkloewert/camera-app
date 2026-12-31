package de.falkloewert.cameraapp.v2

import android.view.Surface
import androidx.compose.runtime.Immutable
import de.falkloewert.cameraapp.core.camera.AstroCapture
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CameraError
import de.falkloewert.cameraapp.core.camera.CameraErrorCode
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.MAX_EXPOSURE_EV
import de.falkloewert.cameraapp.core.camera.NightTimes
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import de.falkloewert.cameraapp.core.camera.TimeLapse
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedPlanner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.ui.components.CameraModeItem
import de.falkloewert.cameraapp.core.ui.components.ModeBarDefaults
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import de.falkloewert.cameraapp.feature.panorama.seriesZoomChips
import java.util.Locale

/** What the host knows about one runtime permission. */
@Immutable
data class PermissionCheck(val granted: Boolean, val showRationale: Boolean)

/**
 * Where a runtime permission stands. [ASK] means nothing was requested yet in this process, [RETRY] a
 * denial the system still lets us ask again, [SETTINGS] a denial without rationale. That is a permanent
 * denial, but also a dismissed dialog or "ask every time", so the UI asks once more before it opens the
 * settings, see [opensSettingsAfterRequest].
 */
enum class CameraAccess { UNKNOWN, GRANTED, ASK, RETRY, SETTINGS }

fun resolveAccess(check: PermissionCheck, requestedBefore: Boolean): CameraAccess = when {
    check.granted -> CameraAccess.GRANTED
    !requestedBefore -> CameraAccess.ASK
    check.showRationale -> CameraAccess.RETRY
    else -> CameraAccess.SETTINGS
}

/**
 * After a request that was started from the [CameraAccess.SETTINGS] state: only a denial that still has no
 * rationale proves the system will not ask again, then the app settings are the way forward.
 */
fun opensSettingsAfterRequest(fromSettingsState: Boolean, check: PermissionCheck): Boolean =
    fromSettingsState && !check.granted && !check.showRationale

/** A dead or missing viewfinder that needs an explanation instead of a snackbar. */
enum class ViewfinderNotice { CAMERA_IN_USE, CAMERA_DISABLED, DO_NOT_DISTURB, CAMERA_FATAL, CAMERA_ERROR, BIND_FAILED }

/** Short feedback for failures and rejected actions, shown as a snackbar. Successes show nothing. */
enum class MessageKind {
    PHOTO_FAILED, RECORDING_FAILED, RECORDING_INTERRUPTED, NOT_READY, DUAL_TIMEOUT, UNSUPPORTED, GENERIC, ASTRO_SHAKE
}

/** [id] is unique per message, so the same kind twice in a row still shows twice. */
@Immutable
data class UiMessage(val id: Long, val kind: MessageKind)

/**
 * Last saved capture, for the thumbnail and the gallery link. [uri] is the MediaStore content URI, [subfolder] set =
 * it went into a Filmchen (see CameraResult.Saved.subfolder). [found]: not just taken but looked up in the media store
 * (app start, the last one was deleted), so it does not fly in.
 */
@Immutable
data class SavedMedia(val uri: String, val mode: CaptureMode, val subfolder: String? = null, val found: Boolean = false)

/** One shutter feedback (sound, flash, haptic) to play; [id] is the engine's trigger count, unique per cue. */
@Immutable
data class ShutterCue(val id: Long, val trigger: ShutterTrigger)

/** One slow-motion speed button: the clip plays [factor] times slower than real time. */
@Immutable
data class SlowMotionRateChip(val fps: Int, val factor: Int, val active: Boolean)

/** Brightness slider at the focus ring: exposure compensation [index] in [min]..[max]; 0 is neutral. */
@Immutable
data class ExposureSlider(val index: Int, val min: Int, val max: Int)

/**
 * What is shifted away from neutral right now (#112), for the badge that also resets: [exposureEv] in EV and [warmth]
 * from -1 to 1, each null while it is neutral or the bound session does not take it.
 */
@Immutable
data class AdjustmentBadge(val exposureEv: Float?, val warmth: Float?)

/**
 * Strength pill right of the Foto/Video switch in slow motion and time lapse (#265); [open] guards against dead states.
 * [stopsAfterMs]: this time lapse ends by itself (#219), nobody should forget that.
 */
@Immutable
data class SpeedPillState(val mode: ScreenMode, val factor: Double, val open: Boolean, val stopsAfterMs: Long? = null)

/** One row of the settings sheet: the choices, the active one, and whether it can change right now. */
@Immutable
data class SettingRow<T>(val options: List<T>, val selected: T, val enabled: Boolean = true)

/** One row of the settings sheet with several choices ticked at once; [selected] never goes empty. */
@Immutable
data class MultiSettingRow<T>(val options: List<T>, val selected: Set<T>)

/** The photo size row (#225): the choices this lens has for the ratio and what each one is in megapixels. */
@Immutable
data class PhotoResolutionRow(val row: SettingRow<PhotoResolution>, val megapixels: Map<PhotoResolution, Int>)

/** The settings sheet for the current mode and lens: a row is null where [ControlMap] or the camera does not offer it. */
@Immutable
data class SettingsSheetState(
    val photoAspect: SettingRow<PhotoAspect>? = null,
    val videoQuality: SettingRow<VideoQuality>? = null,
    /** The dual bubble's looks the arrows step through, see [CameraUiState.settings]. */
    val bubbleLooks: MultiSettingRow<BubbleStyle>? = null,
    val bubbleBorder: SettingRow<BubbleBorderColor>? = null,
    val photoResolution: PhotoResolutionRow? = null,
    /** Titles the sheet: the video modes' settings, not the photo ones. */
    val video: Boolean = false,
) {
    val hasGeneral get() = photoAspect != null || videoQuality != null || bubbleLooks != null || bubbleBorder != null
    val hasPro get() = photoResolution != null
}

/**
 * What the light button lights: the flash of a photo, the torch of the video modes, on the front lens and in the dual
 * camera the screen as ring light around the viewfinder ([RING], #123).
 */
enum class LightKind { FLASH, TORCH, RING }

/**
 * The rail top right (#125) with the switches photo and video share; Filmchen sits there too ([CameraScreenState.showFilmchen]).
 * A button is null where [ControlMap] or the camera does not offer it right now. While recording, counting down or
 * taking a night photo only the torch stays; a recording adds the lens switch above it and, paused, the pause timer below.
 */
@Immutable
data class RailState(
    val light: LightKind? = null,
    val lightOn: Boolean = false,
    /** Auto night wished; offered only with a light sensor and a lens that does night. Shares the wish with the flash. */
    val night: Boolean? = null,
    val dual: Boolean? = null,
    /** Self-timer of the next photo or recording in seconds; behind the arrow while off, in sight while set (#136). */
    val timer: Int? = null,
    /** Grid over the viewfinder, behind the arrow. */
    val grid: Boolean? = null,
    /** Pause timer (#197): only in a paused recording, under the light; not behind the arrow. */
    val pauseTimer: Int? = null,
    /** Buttons this mode rules out (#160): grey at their place, a tap says why; their own fields above stay null. */
    val locked: RailLock? = null,
    /** Lens switch while recording (#195), top of the rail; the value says whether it can switch right now. */
    val lensSwitch: Boolean? = null,
) {
    /** Timer and grid sit behind the arrow; without them there is no arrow. */
    val hasMore: Boolean get() = timer != null || grid != null
}

/**
 * Rail buttons [mode] locks ([ModeEntry.locked]) and the lens could otherwise offer; [light] is what the light button
 * would be, for its symbol and name.
 */
@Immutable
data class RailLock(val mode: ScreenMode, val controls: Set<Control>, val light: LightKind? = null)

/** Everything the screen renders, derived from the engine state plus what only the UI layer knows. */
@Immutable
data class CameraScreenState(
    val access: CameraAccess = CameraAccess.UNKNOWN,
    val micAccess: CameraAccess = CameraAccess.UNKNOWN,
    val mode: CaptureMode = CaptureMode.PHOTO,
    /** [mode] with or without the dual camera; the mode bar marks the capture mode. */
    val screenMode: ScreenMode = ScreenMode.PHOTO,
    val modes: List<ScreenMode> = listOf(ScreenMode.PHOTO, ScreenMode.VIDEO),
    /** Half of the camera the Foto/Video switch shows, see [ControlMap]. */
    val world: CaptureWorld = CaptureWorld.PHOTO,
    /** The available modes of [world], for the mode bar; one mode alone needs no bar. */
    val worldModes: List<ScreenMode> = listOf(ScreenMode.PHOTO),
    val rearOnlySlowMotion: Boolean = false,
    /** The entry the mode bar marks ([ScreenMode.barMode]): of [screenMode], or the guided series already tapped that waits for the camera (#328). */
    val barMode: ScreenMode = screenMode,
    /** The guided series on screen or about to be, see [toward]; null for the camera itself. */
    val series: ScreenMode? = null,
    /** The guided series „Pano/360°“ opens, as last chosen in its sheet. */
    val guidedKind: ScreenMode = ScreenMode.PANORAMA,
    /** Corner of the dual camera's selfie bubble; null outside the dual camera. */
    val bubbleCorner: BubbleCorner? = null,
    /** Size of the dual camera's selfie bubble. */
    val bubbleSize: BubbleSize = BubbleSize.MEDIUM,
    /** Look of the dual camera's selfie bubble. */
    val bubbleStyle: BubbleStyle = BubbleStyle.CAPSULE,
    /** The looks the arrows step through. */
    val bubbleLooks: Set<BubbleStyle> = BubbleStyle.entries.toSet(),
    /** Frame color of the bubble, also for the outline while it is dragged. */
    val bubbleBorderColor: BubbleBorderColor = BubbleBorderColor.WHITE,
    /** A lens switch is possible now: the button right of the shutter, or while recording the rail's, and the double tap. */
    val canSwitchLens: Boolean = false,
    /**
     * Photo while recording (#195), in the lens switch's place right of the shutter; null where it does not show, the
     * value says whether a tap takes one now.
     */
    val videoPhoto: Boolean? = null,
    val shutter: ShutterButtonState = ShutterButtonState.PhotoIdle,
    val shutterEnabled: Boolean = false,
    val isRecording: Boolean = false,
    /** [monotonicMillis] when the running recording started. */
    val recordingStartedAt: Long? = null,
    /**
     * [monotonicMillis] from which the timer stands still: the pause, or the stop while the clip is finished
     * (a time lapse is saved).
     */
    val recordingStoppedAt: Long? = null,
    /** A stop is running: the shutter waits for the finished file. */
    val isStopping: Boolean = false,
    /** While recording the pause button takes the place of the last-capture thumbnail (normal and dual video). */
    val showPause: Boolean = false,
    val isPaused: Boolean = false,
    val zoomChips: List<ZoomChip> = emptyList(),
    /** What the camera in the frame can zoom right now; the stops and the wheel end here. */
    val zoomRange: ZoomRange = ZoomRange.FIXED,
    /** A night photo is being taken: the phone has to stay still until it is saved. */
    val holdStill: Boolean = false,
    /** Progress of that night photo, 0..1, null while the camera reports none (the ring then spins). */
    val captureProgress: Float? = null,
    /** How long the steps of that night photo take, null where the camera gives no estimate. */
    val nightTimes: NightTimes? = null,
    /** The bound photo session runs night (night mode, or auto night in the dark): the shutter shows a moon. */
    val nightShutter: Boolean = false,
    /** The lens in use (in dual the one in the frame); auto night measures the light on its side. */
    val lens: LensFacing = LensFacing.BACK,
    /** The pill right of the Foto/Video switch, see [nightPill]; null where it does not show. */
    val nightPill: NightPillState? = null,
    /** Strength pill right of the Foto/Video switch in slow motion and time lapse (#265); null where it does not show. */
    val speedPill: SpeedPillState? = null,
    /**
     * Active night setting of the night tile (#218): [NightSetting.AUTO] in photo while auto night is on,
     * [NightSetting.MAX] in night mode, null where the night tile does not show (auto night off in photo).
     */
    val nightChoice: NightSetting? = null,
    val rail: RailState = RailState(),
    /** The screen shines as ring light around the viewfinder, at full brightness (#123). */
    val ringLight: Boolean = false,
    /** Thirds over the viewfinder. */
    val showGrid: Boolean = false,
    /** The level may show when the phone is held still (#300). Not while busy: a recording keeps the viewfinder free, the waits have their own sign in the middle. */
    val showLevel: Boolean = false,
    /** Speed choice in slow motion before recording, see [slowMotionRateChips]. */
    val slowMotionRates: List<SlowMotionRateChip> = emptyList(),
    /** Speed choice in time lapse before recording, see [timeLapseChips]. */
    val timeLapseFactors: List<Int> = emptyList(),
    /** Speed-up of a time lapse, for the expected clip length next to the recording time; null in other modes. */
    val timeLapseFactor: Double? = null,
    /** What ends a time lapse by itself (#219), also while it records; null: nothing, and in other modes. */
    val timeLapseLimit: TimeLapseLimit? = null,
    /** Width to height of the viewfinder, see [viewfinderAspect]. */
    val viewfinderAspect: Float = PHOTO_VIEWFINDER_ASPECT,
    /** Taps may focus; false while no preview is bound. */
    val canFocus: Boolean = false,
    /** Brightness slider at the focus ring; null where the bound session offers no exposure compensation. */
    val exposure: ExposureSlider? = null,
    /** Warm/cold slider value, -1 to 1; null where the bound session cannot shift the white balance. */
    val warmth: Float? = null,
    /** The badge for a brightness or warm/cold shift that is in effect; null while both are neutral. */
    val adjustmentBadge: AdjustmentBadge? = null,
    /** Pending feedback, cleared by the UI after playing it, see [CameraViewModel.onCueHandled]. */
    val cue: ShutterCue? = null,
    /** Engine shutter triggers; a night photo fires its PHOTO trigger when it is saved, not when pressed. */
    val triggerSeq: Long = 0L,
    val notice: ViewfinderNotice? = null,
    /** Video mode without microphone permission: the clip would be silent. */
    val showMicHint: Boolean = false,
    /** Not recording: the Filmchen button may show, in every mode (the screen needs a Filmchen too). */
    val showFilmchen: Boolean = false,
    val lastSaved: SavedMedia? = null,
    val message: UiMessage? = null,
    /** `graphicsLayer.rotationZ` for control glyphs, see [DeviceRotation]. */
    val glyphRotation: Float = 0f,
    /** Settings sheet rows; null where the mode offers none (then there is nothing to open). */
    val settings: SettingsSheetState? = null,
    /** The settings button can open the sheet; not during a countdown or a night shot. */
    val canOpenSettings: Boolean = false,
    /** The camera is being rebound, also while a recording goes on. */
    val isBinding: Boolean = false,
    /** Keep the previous dock symbol (locked) during the auto-night rebind, then crossfade. */
    val photoDockBinding: Boolean = false,
    /** The Regler-Blatt can open: in photo via the Regler button (also in auto-night dark via the night pill), in night mode via the night pill; only while bound and not busy (#218). */
    val canOpenPro: Boolean = false,
    /** The Regler-Blatt may stay open through a rebind (bright/dark switch of auto night keeps it open, #218); closes on busy states or modes without it. */
    val proSheetAllowed: Boolean = false,
    /** Seconds left until the self-timer takes the photo or starts the recording; null while no countdown runs. */
    val countdown: Int? = null,
    /**
     * A lone mode remains visible as a centered label. Not while recording, counting down (#159) or
     * during a night shot (a mode change would rebind and fail it). The agent control (#151) asks the same.
     */
    val modeBarVisible: Boolean = false,
    /** The Foto/Video switch can be tapped: not while recording, counting down or taking a night shot. */
    val worldSwitchVisible: Boolean = true,
    /** The „?“ for Info & Hilfe (#138): gone like the rail while recording, counting down or taking a night shot. */
    val showHelp: Boolean = false,
    /**
     * A short wait that ends by itself runs (countdown, night shot): the fixed controls at the bottom stay dimmed instead
     * of fading away, see [Presence].
     */
    val dimmed: Boolean = false,
    /** Astro mode (#224) waits for the phone to rest before the countdown starts; the waiting hint is shown. */
    val astroWaiting: Boolean = false,
    /** Seconds left of the astro stillness countdown before the exposure starts; null while none runs. */
    val astroCountdown: Int? = null,
    /** Running astro exposure (#224): timer, progress ring, preview and shake warning; null outside the exposure. */
    val astroCapture: AstroCapture? = null,
    /** Short hint above the shutter during the astro exposure (#224); null while none applies. */
    val astroNotice: AstroNotice? = null,
) {
    /** Waiting, counting down or exposing: all controls except the shutter are gone (#224). */
    val astroRunning: Boolean get() = astroWaiting || astroCountdown != null || astroCapture != null

    /** The last capture's thumbnail is away or takes no tap. */
    val thumbnailLeaves: Boolean get() = isRecording || dimmed || astroRunning
}

/**
 * The camera's state as [series] with [lens] shows it, in every place the two screens share. Both screens draw it, the
 * leaving one from the tap on: everything turns into its new form at once and nothing waits for the next screen (#374).
 */
internal fun CameraScreenState.toward(series: ScreenMode, lens: CameraCapability, supportsDual: Boolean): CameraScreenState {
    val light = when {
        lens.facing == LensFacing.FRONT -> LightKind.RING
        lens.hasFlashUnit -> LightKind.FLASH
        else -> null
    }
    val locks = ControlMap.entry(series).locked.filterTo(mutableSetOf()) { it != Control.DUAL || supportsDual }
    return copy(
        series = series,
        barMode = series.barMode,
        world = CaptureWorld.PHOTO,
        zoomChips = if (series == ScreenMode.SWEEP) emptyList() else seriesZoomChips(lens),
        rail = RailState(locked = RailLock(series, locks, light)),
        adjustmentBadge = null,
        showFilmchen = false,
        showHelp = false,
        canOpenSettings = false,
    )
}

/** State that lives next to the engine state: permissions, sensor angle, feedback bookkeeping. */
internal data class LocalState(
    val access: CameraAccess = CameraAccess.UNKNOWN,
    val micAccess: CameraAccess = CameraAccess.UNKNOWN,
    val requestedBefore: Boolean = false,
    val snappedDegrees: Float = 0f,
    /** `Surface.ROTATION_*` of the window; differs from 0 only where the portrait lock is ignored. */
    val displayRotation: Int = Surface.ROTATION_0,
    /** Moved on by every pause on resume, so the timer counts recorded time only. */
    val recordingStartedAt: Long? = null,
    val recordingStoppedAt: Long? = null,
    val recordingPausedAt: Long? = null,
    /** Video mode (without the dual camera) to return to when the switch goes back to video. */
    val lastVideoMode: CaptureMode = CaptureMode.VIDEO,
    /** What ends the next time lapse by itself (#219). Like the speed not stored; only the ViewModel stops, the engine does not know it. */
    val timeLapseLimit: TimeLapseLimit? = null,
    /** Guided series tapped while the camera binds, until it opens or something else is chosen; only for the mode bar. */
    val guidedWish: ScreenMode? = null,
    /** Panorama or 360°, chosen in the sheet (#335); back to Panorama with a new process, like the mode itself. */
    val guidedKind: ScreenMode = ScreenMode.PANORAMA,
    /** Self-timer setting, one of [TIMER_SECONDS]. */
    val timerSeconds: Int = 0,
    /** Pause timer (#197): delays the next resume, one of [TIMER_SECONDS]; never stored, off again once it records or stops. */
    val pauseTimerSeconds: Int = 0,
    /** Grid over the viewfinder wished. */
    val grid: Boolean = false,
    /** The device has an ambient light sensor, which auto night needs. */
    val hasLightSensor: Boolean = true,
    val scanAvailable: Boolean = false,
    val hasRotationVector: Boolean = false,
    val sweepAvailable: Boolean = false,
    /** Seconds left of the running self-timer, null while none runs. */
    val countdown: Int? = null,
    /** Astro flow before the exposure (#224): waiting for rest or counting down; IDLE once the engine captures. */
    val astroStage: AstroStage = AstroStage.IDLE,
    /** Seconds left of the astro countdown (3..1), null while none runs. */
    val astroCountdown: Int? = null,
    val lastSaved: SavedMedia? = null,
    /** Epoch milliseconds, a panorama finished in the background must not push away a newer photo. */
    val lastSavedAt: Long = 0,
    val message: UiMessage? = null,
    val messageCount: Long = 0,
    val seenResultSeq: Long = 0,
    val seenRejectionSeq: Long = 0,
    val cue: ShutterCue? = null,
    val seenTriggerSeq: Long = 0,
)

/** Photo viewfinder 3:4 portrait, the 4:3 frame the capture saves by default. */
const val PHOTO_VIEWFINDER_ASPECT = 3f / 4f

/** Lowest video quality the settings sheet offers, where the lens has anything from it up. */
private val LOWEST_OFFERED_QUALITY = VideoQuality.FHD

/** Video and slow motion viewfinder 9:16 portrait, the 16:9 frame of the clip. */
const val VIDEO_VIEWFINDER_ASPECT = 9f / 16f

/** Slow-motion clips play at 30 fps, so a 120 fps capture is 4x and 240 fps 8x slower. */
const val SLOW_MOTION_PLAYBACK_FPS = 30

/** Largest brightness change the focus slider offers, in EV. */
const val EXPOSURE_SLIDER_EV = MAX_EXPOSURE_EV

/** Monotonic clock in milliseconds, the time base of [CameraScreenState.recordingStartedAt]. */
fun monotonicMillis(): Long = System.nanoTime() / 1_000_000

internal fun buildScreenState(engine: CameraUiState, caps: CameraCapabilities, local: LocalState): CameraScreenState {
    val slowMotion = caps.forFacing(engine.lens)?.supportsSlowMotion == true
    val timeLapse = caps.forFacing(engine.lens)?.supportsTimeLapse == true
    val zoomRange = effectiveZoomRange(engine, caps)
    val modes = buildList {
        add(ScreenMode.PHOTO)
        if (caps.forFacing(engine.lens)?.supportsNight == true && engine.lens !in engine.nightRefused) add(ScreenMode.NIGHT)
        if (caps.forFacing(engine.lens)?.supportsAstro == true) add(ScreenMode.ASTRO)
        if (local.hasRotationVector && !engine.dual && engine.captureFolder == null) {
            if (caps.forFacing(engine.lens)?.shortTangent != null) add(ScreenMode.PANORAMA)
            if (caps.forFacing(LensFacing.BACK)?.shortTangent != null) add(ScreenMode.SPHERE)
            if (local.sweepAvailable && caps.forFacing(LensFacing.BACK) != null) add(ScreenMode.SWEEP)
        }
        if (local.scanAvailable && engine.lens == LensFacing.BACK && !engine.dual && engine.captureFolder == null &&
            caps.forFacing(LensFacing.BACK) != null
        ) add(ScreenMode.SCAN)
        add(ScreenMode.VIDEO)
        if (slowMotion) add(ScreenMode.SLOW_MOTION)
        if (timeLapse) add(ScreenMode.TIME_LAPSE)
    }
    val screenMode = ScreenMode.of(engine.mode, engine.dual, engine.nightMode, engine.astroMode)
    val world = ControlMap.world(screenMode)
    fun allows(control: Control) = ControlMap.allows(screenMode, control)
    val settings = settingsSheet(engine, caps)
    val worldModes = ControlMap.modes(world).filter { it in modes }
    val camera = caps.forFacing(engine.lens)
    val nightCapable = local.hasLightSensor && camera?.supportsNight == true && engine.lens !in engine.nightRefused
    val nightChoice = when {
        screenMode == ScreenMode.ASTRO && allows(Control.PRO_NIGHT) -> NightSetting.ASTRO
        screenMode == ScreenMode.NIGHT && allows(Control.PRO_NIGHT) -> NightSetting.MAX
        screenMode == ScreenMode.PHOTO && allows(Control.PRO_NIGHT) && nightCapable && engine.settings.light == LightMode.AUTO_NIGHT ->
            NightSetting.AUTO
        else -> null
    }
    val slowMotionRates = if (allows(Control.SPEED_SETTING) && local.countdown == null) {
        slowMotionRateChips(engine, caps.forFacing(engine.lens)?.slowMotionRates.orEmpty())
    } else {
        emptyList()
    }
    val timeLapseFactors = if (allows(Control.SPEED_SETTING) && local.countdown == null) timeLapseFactors(engine) else emptyList()
    val speedChoicesAvailable = slowMotionRates.isNotEmpty() || timeLapseFactors.isNotEmpty()
    val astroCapture = engine.astroCapture
    val astroFlow = local.astroStage != AstroStage.IDLE || local.astroCountdown != null || astroCapture != null
    val panelAllowed = allows(Control.PRO) || ((screenMode == ScreenMode.NIGHT || screenMode == ScreenMode.ASTRO) && allows(Control.PRO_NIGHT))
    val speedPanelAllowed = allows(Control.PRO_SPEED) && speedChoicesAvailable
    val canOpenPro = panelAllowed && !busy(engine, local) && engine.binding == BindingStatus.BOUND
    val proSheetAllowed = (panelAllowed || speedPanelAllowed) && !busy(engine, local) &&
        (engine.binding == BindingStatus.BOUND || engine.binding == BindingStatus.BINDING)
    val speedPill = if (allows(Control.SPEED_PILL) && !busy(engine, local)) {
        when (screenMode) {
            ScreenMode.SLOW_MOTION -> slowMotionRates.firstOrNull { it.active }?.let {
                SpeedPillState(screenMode, it.factor.toDouble(), open = proSheetAllowed)
            }
            ScreenMode.TIME_LAPSE -> engine.timeLapseFactor.takeIf { timeLapseFactors.isNotEmpty() }?.let {
                SpeedPillState(screenMode, it, open = proSheetAllowed, stopsAfterMs = local.timeLapseLimit?.recordingMs(it))
            }
            else -> null
        }
    } else {
        null
    }
    return CameraScreenState(
        access = local.access,
        micAccess = local.micAccess,
        mode = engine.mode,
        screenMode = screenMode,
        modes = modes,
        world = world,
        worldModes = worldModes,
        rearOnlySlowMotion = ControlMap.showRearOnlySlowMotion(
            world, engine.lens == LensFacing.FRONT, slowMotion, caps.forFacing(LensFacing.BACK)?.supportsSlowMotion == true,
        ),
        guidedKind = local.guidedKind,
        barMode = (local.guidedWish?.takeIf { it in worldModes } ?: screenMode).barMode,
        bubbleCorner = engine.bubbleCorner.takeIf { engine.dual },
        bubbleSize = engine.bubbleSize,
        bubbleStyle = engine.bubbleStyle,
        bubbleLooks = engine.settings.bubbleLooks,
        bubbleBorderColor = engine.settings.bubbleBorderColor,
        canSwitchLens = canSwitchLens(engine, caps, screenMode),
        // Shown wherever the session takes a photo while recording; grey while that waits (a lens switch binds, a stop).
        videoPhoto = CameraStateReducer.videoPhotoReady(engine)
            .takeIf { allows(Control.VIDEO_PHOTO) && engine.isRecording && (engine.dual || engine.boundVideoPhoto) },
        nightShutter = engine.mode == CaptureMode.PHOTO && engine.binding == BindingStatus.BOUND && engine.boundNight,
        lens = engine.lens,
        nightPill = if (allows(Control.NIGHT_PILL) && !busy(engine, local)) nightPill(engine, screenMode, nightChoice, openPanel = proSheetAllowed) else null,
        speedPill = speedPill,
        nightChoice = nightChoice,
        shutter = when {
            // Night shots are cancellable: same white core with an X, not a locked capturing core.
            engine.nightCaptureRunning -> ShutterButtonState.PhotoIdle
            astroCapture != null && astroCapture.framesDone > 0 && !astroCapture.saving -> ShutterButtonState.PhotoStop
            astroCapture?.saving == true -> ShutterButtonState.PhotoCapturing
            else -> shutterState(engine.mode, engine.isRecording)
        },
        // A running recording stays stoppable when the camera dies under it (UNAVAILABLE). Astro waits and cancels
        // without the camera bound to CameraX: the X stays tappable.
        shutterEnabled = when {
            local.astroStage != AstroStage.IDLE || local.astroCountdown != null -> local.access == CameraAccess.GRANTED
            astroCapture != null -> local.access == CameraAccess.GRANTED && !astroCapture.saving
            else -> local.access == CameraAccess.GRANTED && !engine.isStopping &&
                (engine.binding == BindingStatus.BOUND || engine.isRecording)
        },
        isRecording = engine.isRecording,
        recordingStartedAt = local.recordingStartedAt,
        recordingStoppedAt = local.recordingPausedAt ?: local.recordingStoppedAt,
        isStopping = engine.isStopping,
        showPause = allows(Control.PAUSE) && engine.isRecording,
        isPaused = engine.isPaused,
        // Hidden while a night photo is running: zooming during multi-frame capture disturbs the shot.
        zoomChips = if (allows(Control.ZOOM) && !engine.nightCaptureRunning && !astroFlow) {
            ZoomStops.chips(zoomRange, engine.zoomRatio)
        } else {
            emptyList()
        },
        zoomRange = zoomRange,
        holdStill = engine.nightCaptureRunning,
        captureProgress = engine.captureProgress?.let { it / 100f },
        nightTimes = engine.nightTimes,
        rail = rail(engine, caps, local, screenMode),
        ringLight = CameraStateReducer.ringLightActive(engine),
        showGrid = allows(Control.GRID) && local.grid,
        showLevel = allows(Control.LEVEL) && !busy(engine, local),
        // Speed choices for the speed tile (#265) and the agent control: gone while recording or counting down.
        slowMotionRates = slowMotionRates,
        timeLapseFactors = timeLapseFactors,
        timeLapseFactor = engine.timeLapseFactor.takeIf { engine.mode == CaptureMode.TIME_LAPSE },
        timeLapseLimit = local.timeLapseLimit.takeIf { engine.mode == CaptureMode.TIME_LAPSE },
        // The frame the bound session delivers, which may differ from the wish; the wish before the first bind.
        viewfinderAspect = viewfinderAspect(engine.mode, engine.boundPhotoAspect ?: engine.settings.photoAspect),
        canFocus = engine.binding == BindingStatus.BOUND && !engine.astroMode,
        exposure = engine.exposureRange?.takeIf { allows(Control.BRIGHTNESS) }?.let { exposureSlider(engine.effectiveExposure, it) },
        warmth = engine.warmth.takeIf { engine.warmthAvailable && allows(Control.WARMTH) },
        adjustmentBadge = adjustmentBadge(engine).takeIf { allows(Control.ADJUSTMENTS) },
        cue = local.cue,
        triggerSeq = engine.triggerSeq,
        notice = noticeFor(engine),
        showMicHint = allows(Control.MIC_HINT) && local.micAccess != CameraAccess.GRANTED && local.countdown == null,
        showFilmchen = allows(Control.FILMCHEN) && !busy(engine, local),
        lastSaved = local.lastSaved,
        message = local.message,
        glyphRotation = DeviceRotation.glyphRotation(local.snappedDegrees, local.displayRotation),
        settings = settings,
        isBinding = engine.binding == BindingStatus.BINDING,
        // Unbound too: the first moment after a guided series, before the engine starts to bind.
        photoDockBinding = allows(Control.PRO) && !busy(engine, local) &&
            (engine.binding == BindingStatus.BINDING || engine.binding == BindingStatus.UNBOUND),
        canOpenPro = canOpenPro,
        proSheetAllowed = proSheetAllowed,
        canOpenSettings = settings != null && local.countdown == null && !engine.nightCaptureRunning && !astroFlow,
        countdown = local.countdown,
        modeBarVisible = !busy(engine, local) && worldModes.isNotEmpty(),
        worldSwitchVisible = !busy(engine, local),
        showHelp = allows(Control.HELP) && !busy(engine, local),
        // A paused recording counting down to resume (#197) keeps what recording took away gone, nothing comes back dimmed.
        // Astro's own wait takes everything away instead of dimming it (#224).
        dimmed = (local.countdown != null && !engine.isRecording) || engine.nightCaptureRunning,
        astroWaiting = local.astroStage == AstroStage.WAITING,
        astroCountdown = local.astroCountdown,
        astroCapture = astroCapture,
        astroNotice = when {
            astroCapture == null || astroCapture.saving || astroCapture.framesDone == 0 -> null
            astroCapture.shaking -> AstroNotice.SHAKE
            astroCapture.totalMs > 0 && astroCapture.elapsedMs < astroCapture.totalMs ->
                astroTipSlot(astroCapture.elapsedMs)?.let(AstroNotice::Tip)
            else -> null
        },
    )
}

/**
 * A video recording continues with the other lens (dual: frame and bubble swap), slow motion and time lapse record on
 * one lens only: [ControlMap] gives the recording its own switch where the clip goes on (#195).
 */
private fun canSwitchLens(engine: CameraUiState, caps: CameraCapabilities, mode: ScreenMode): Boolean =
    ControlMap.allows(mode, if (engine.isRecording) Control.RECORDING_LENS_SWITCH else Control.LENS_SWITCH) &&
        caps.isScanned && bothLenses(caps) && !engine.isStopping &&
        // A rebind would fail the pending capture (a night shot takes seconds, a photo while recording less).
        engine.photosInProgress == 0

private fun bothLenses(caps: CameraCapabilities) = caps.forFacing(LensFacing.BACK) != null && caps.forFacing(LensFacing.FRONT) != null

/** Recording, counting down or taking a night shot: the rail keeps only the torch, the „?“ leaves. */
private fun busy(engine: CameraUiState, local: LocalState) =
    engine.isRecording || local.countdown != null || engine.nightCaptureRunning ||
        local.astroStage != AstroStage.IDLE || local.astroCountdown != null || engine.astroCapture != null

/** Rows that still change while recording: the bubble, which is composed live. */
private val LIVE_WHILE_RECORDING = setOf(Control.BUBBLE_LOOKS, Control.BUBBLE_BORDER)

/**
 * Rows [ControlMap] allows in the current mode and the lens supports. While recording only the [LIVE_WHILE_RECORDING]
 * ones can change; the video quality is fixed for the clip. Null without any row.
 */
internal fun settingsSheet(engine: CameraUiState, caps: CameraCapabilities): SettingsSheetState? {
    val camera = caps.forFacing(engine.lens)
    fun allows(control: Control) =
        ControlMap.allows(ScreenMode.of(engine.mode, engine.dual, engine.nightMode, engine.astroMode), control) &&
            (!engine.isRecording || control in LIVE_WHILE_RECORDING)
    val qualities = camera?.videoQualities.orEmpty().let { all -> all.filter { it >= LOWEST_OFFERED_QUALITY }.ifEmpty { all } }
    val sizes = camera?.photoSizes?.get(engine.settings.photoAspect)
    val photoResolution = sizes?.let {
        val byChoice = listOfNotNull(PhotoResolution.FULL to it.full, it.saving?.let { small -> PhotoResolution.SAVING to small }).toMap()
        val selected = engine.settings.photoResolution.takeIf { wish -> wish in byChoice } ?: PhotoResolution.FULL
        PhotoResolutionRow(
            SettingRow(byChoice.keys.toList(), selected, enabled = !CameraStateReducer.nightActive(engine, caps)),
            // Rounded down with a little slack, as cameras count: 3264 x 2448 is „8 MP“, 4080 x 3072 „12 MP“.
            byChoice.mapValues { (_, size) -> (size.area / 1_000_000.0 + 0.1).toInt() },
        )
    }
    val sheet = SettingsSheetState(
        photoAspect = SettingRow(PhotoAspect.entries, engine.settings.photoAspect).takeIf { allows(Control.PHOTO_ASPECT) },
        videoQuality = CameraStateReducer.videoQuality(engine, camera)
            ?.let { SettingRow(qualities, it) }
            .takeIf { allows(Control.VIDEO_QUALITY) && qualities.size > 1 },
        bubbleLooks = MultiSettingRow(BubbleStyle.entries, engine.settings.bubbleLooks).takeIf { allows(Control.BUBBLE_LOOKS) },
        // Without a look with a border the color would change nothing.
        bubbleBorder = SettingRow(BubbleBorderColor.entries, engine.settings.bubbleBorderColor)
            .takeIf { allows(Control.BUBBLE_BORDER) && engine.settings.bubbleLooks.any { it.border } },
        photoResolution = photoResolution.takeIf { allows(Control.PHOTO_RESOLUTION) },
        video = engine.mode != CaptureMode.PHOTO,
    )
    return sheet.takeIf { it.hasGeneral || it.hasPro }
}

/**
 * Buttons of the rail where [ControlMap] allows them and the lens can. Flash and night are one wish
 * ([CaptureSettings.light][de.falkloewert.cameraapp.core.camera.CaptureSettings.light]): a wish the lens cannot
 * follow shows as off, it comes back on the other lens.
 */
internal fun rail(engine: CameraUiState, caps: CameraCapabilities, local: LocalState, mode: ScreenMode): RailState {
    val camera = caps.forFacing(engine.lens)
    val busy = busy(engine, local)
    fun allows(control: Control) = ControlMap.allows(mode, control) && !busy
    val flashUnit = camera?.hasFlashUnit == true
    val front = camera?.facing == LensFacing.FRONT
    // The torch and the ring shine on while recording: it gets dark in the middle of a clip.
    val lensLight = when {
        // The bubble is a face: ring light, plus the torch where the back camera fills the frame. Like the front photo,
        // the dual photo hides it in the countdown; the dual video keeps it while filming.
        engine.dual -> LightKind.RING.takeIf { engine.mode != CaptureMode.PHOTO || !busy }
        engine.mode == CaptureMode.PHOTO && flashUnit -> LightKind.FLASH.takeIf { !busy }
        flashUnit -> LightKind.TORCH
        // A steady light for the front photo too, no flash that blinds (Falk 2026-12-11).
        front -> LightKind.RING.takeIf { engine.mode != CaptureMode.PHOTO || !busy }
        else -> null
    }
    val light = lensLight.takeIf { ControlMap.allows(mode, Control.LIGHT) }
    val autoNight = local.hasLightSensor && camera?.supportsNight == true && engine.lens !in engine.nightRefused
    val dualSupported = caps.isScanned && caps.supportsDual
    // Grey only where the lens could do it in the neighbouring mode; busy, like everything else, it goes.
    val locked = ControlMap.entry(mode).locked.filterTo(mutableSetOf()) { control ->
        !busy && when (control) {
            Control.LIGHT -> lensLight != null
            Control.NIGHT -> autoNight
            Control.DUAL -> dualSupported
            else -> true
        }
    }
    return RailState(
        // Recording is busy: like the pause timer it asks the map itself.
        lensSwitch = canSwitchLens(engine, caps, mode).takeIf {
            ControlMap.allows(mode, Control.RECORDING_LENS_SWITCH) && engine.isRecording && !engine.isStopping && caps.isScanned && bothLenses(caps)
        },
        light = light,
        lightOn = when (light) {
            LightKind.FLASH -> engine.settings.light == LightMode.FLASH
            LightKind.TORCH, LightKind.RING -> engine.torch
            null -> false
        },
        night = (engine.settings.light == LightMode.AUTO_NIGHT).takeIf { allows(Control.NIGHT) && autoNight },
        dual = engine.dual.takeIf { allows(Control.DUAL) && dualSupported },
        timer = local.timerSeconds.takeIf { allows(Control.TIMER) },
        grid = local.grid.takeIf { allows(Control.GRID) },
        // Recording is busy: the pause timer asks the map itself, like the light.
        pauseTimer = local.pauseTimerSeconds.takeIf {
            ControlMap.allows(mode, Control.PAUSE_TIMER) && engine.isPaused && !engine.isStopping && local.countdown == null
        },
        locked = RailLock(mode, locked, lensLight.takeIf { Control.LIGHT in locked }).takeIf { locked.isNotEmpty() },
    )
}

/**
 * Buttons only in slow motion before recording, and only when there is a choice. Show the bound profile
 * after fallback and the requested one while binding.
 */
internal fun slowMotionRateChips(engine: CameraUiState, rates: List<Int>): List<SlowMotionRateChip> {
    val slower = rates.filter { it >= 2 * SLOW_MOTION_PLAYBACK_FPS }
    if (engine.mode != CaptureMode.SLOW_MOTION || engine.isRecording || slower.size < 2) return emptyList()
    val active = engine.boundSlowMotionFps?.takeIf { engine.binding == BindingStatus.BOUND && it in slower }
        ?: HighSpeedPlanner.preferredRate(slower, engine.slowMotionFps)
    return slower.map { SlowMotionRateChip(it, it / SLOW_MOTION_PLAYBACK_FPS, active = it == active) }
}

/** The speeds to pick from, only in time lapse before recording; the speed is fixed for the whole clip. */
internal fun timeLapseFactors(engine: CameraUiState): List<Int> {
    if (engine.mode != CaptureMode.TIME_LAPSE || engine.isRecording) return emptyList()
    return TimeLapse.FACTORS
}

/**
 * The slider spans at most [EXPOSURE_SLIDER_EV] either way, like Google Camera: the Pixel 9 Pro offers
 * ±4 EV, and -4 EV turns a lit room black.
 */
internal fun exposureSlider(index: Int, range: ExposureRange): ExposureSlider {
    val limit = (EXPOSURE_SLIDER_EV / range.stepEv).toInt()
    return ExposureSlider(index, range.min.coerceAtLeast(-limit), range.max.coerceAtMost(limit))
}

/** What the camera gets, not the wish: a lens or mode that takes no warm/cold shows no warm/cold badge. */
internal fun adjustmentBadge(engine: CameraUiState): AdjustmentBadge? {
    val steps = engine.effectiveExposure
    val exposureEv = if (steps != 0) steps * (engine.exposureRange?.stepEv ?: 0f) else null
    val warmth = engine.effectiveWarmth.takeIf { it != 0f }
    return if (exposureEv == null && warmth == null) null else AdjustmentBadge(exposureEv, warmth)
}

/** Portrait width to height: photo in the frame of [photoAspect] turned upright, the video modes 9:16. */
internal fun viewfinderAspect(mode: CaptureMode, photoAspect: PhotoAspect = PhotoAspect.RATIO_4_3): Float =
    if (mode == CaptureMode.PHOTO) photoAspect.short.toFloat() / photoAspect.long else VIDEO_VIEWFINDER_ASPECT

/** Adapts the portrait viewfinder ratio for a landscape window (tablets, foldables, multi-window). */
internal fun viewfinderAspectForWindow(portraitAspect: Float, landscapeWindow: Boolean): Float =
    if (landscapeWindow && portraitAspect > 0f && portraitAspect < 1f) 1f / portraitAspect else portraitAspect

/**
 * The scan's range, narrowed to what the bound session takes (night and high speed may offer less), so no stop leads
 * past the end. During a rebind only the scan knows the coming camera, for night mode its own range.
 */
internal fun effectiveZoomRange(engine: CameraUiState, caps: CameraCapabilities): ZoomRange {
    val session = engine.zoomRange
    val camera = caps.forFacing(engine.lens)
    val scan = camera?.nightZoomRange?.takeIf { engine.nightMode } ?: camera?.zoomRange ?: session
    val min = maxOf(scan.min, session.min)
    val max = minOf(scan.max, session.max)
    val range = if (engine.binding == BindingStatus.BOUND && min <= max) ZoomRange(min, max) else scan
    return CameraStateReducer.zoomLimits(range, engine.mode, engine.lens)
}

internal fun shutterState(mode: CaptureMode, isRecording: Boolean): ShutterButtonState = when {
    mode == CaptureMode.PHOTO -> ShutterButtonState.PhotoIdle
    isRecording -> ShutterButtonState.VideoRecording
    else -> ShutterButtonState.VideoIdle
}

internal fun noticeFor(engine: CameraUiState): ViewfinderNotice? = when (engine.binding) {
    BindingStatus.FAILED -> ViewfinderNotice.BIND_FAILED
    BindingStatus.UNAVAILABLE -> when (engine.cameraError?.code) {
        CameraErrorCode.CAMERA_IN_USE, CameraErrorCode.MAX_CAMERAS_IN_USE -> ViewfinderNotice.CAMERA_IN_USE
        CameraErrorCode.CAMERA_DISABLED -> ViewfinderNotice.CAMERA_DISABLED
        CameraErrorCode.DO_NOT_DISTURB -> ViewfinderNotice.DO_NOT_DISTURB
        CameraErrorCode.CAMERA_FATAL_ERROR -> ViewfinderNotice.CAMERA_FATAL
        else -> ViewfinderNotice.CAMERA_ERROR
    }
    else -> null
}

/** Snackbar for a finished capture or recording; null for successes and for bind failures (see [noticeFor]). */
internal fun messageFor(result: CameraResult): MessageKind? = when (result) {
    is CameraResult.Saved -> if (result.endReason != null) MessageKind.RECORDING_INTERRUPTED else null
    is CameraResult.Failed -> when (result.error.code) {
        CameraErrorCode.CAPTURE_FAILED -> MessageKind.PHOTO_FAILED
        CameraErrorCode.RECORDING_FAILED -> MessageKind.RECORDING_FAILED
        CameraErrorCode.BIND_FAILED, CameraErrorCode.PERMISSION_MISSING -> null
        else -> MessageKind.GENERIC
    }
}

internal fun messageFor(rejection: CameraError): MessageKind = when (rejection.code) {
    CameraErrorCode.DUAL_TIMEOUT -> MessageKind.DUAL_TIMEOUT
    CameraErrorCode.NOT_READY -> MessageKind.NOT_READY
    CameraErrorCode.UNSUPPORTED -> MessageKind.UNSUPPORTED
    else -> MessageKind.GENERIC
}

/** Mode bar id of a mode ([ModeBarDefaults] ids, shared with `:core-ui`); with the dual camera on, photo or video stays marked. */
fun ScreenMode.modeBarId(): String = when (this) {
    ScreenMode.PHOTO, ScreenMode.DUAL_PHOTO -> ModeBarDefaults.MODE_PHOTO
    ScreenMode.NIGHT -> ModeBarDefaults.MODE_NIGHT
    ScreenMode.ASTRO -> ModeBarDefaults.MODE_ASTRO
    ScreenMode.PANORAMA -> "panorama"
    ScreenMode.SPHERE -> "sphere"
    ScreenMode.SWEEP -> "sweep"
    ScreenMode.SCAN -> "scan"
    ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO -> ModeBarDefaults.MODE_VIDEO
    ScreenMode.SLOW_MOTION -> ModeBarDefaults.MODE_SLOW_MOTION
    ScreenMode.TIME_LAPSE -> ModeBarDefaults.MODE_TIME_LAPSE
}

/** The mode behind entry [id] of the mode bar: „Pano/360°“ opens the chosen kind, or the one this camera can do. */
internal fun CameraScreenState.modeOfBarItem(id: String): ScreenMode? {
    val behind = worldModes.filter { it.barMode.modeBarId() == id }
    return behind.find { it == guidedKind } ?: behind.firstOrNull()
}

/** Mode bar entries for [modes]; [label] supplies the localized text. */
fun modeBarItems(
    modes: List<ScreenMode>,
    rearOnlyReason: String? = null,
    label: (ScreenMode) -> String,
): List<CameraModeItem> {
    val strip = if (rearOnlyReason == null) modes else ControlMap.modes(CaptureWorld.VIDEO).filter {
        it in modes || it == ScreenMode.SLOW_MOTION
    }
    return strip.map { it.barMode }.distinct().map {
        CameraModeItem(it.modeBarId(), label(it), if (it == ScreenMode.SLOW_MOTION) rearOnlyReason else null)
    }
}

/** Recording time, where it ends by itself and the clip it gives so far, e.g. `02:30 / 05:00 → 00:30` at 5x. */
fun formatTimeLapse(elapsedMs: Long, factor: Double, limit: TimeLapseLimit? = null): String =
    formatElapsed(elapsedMs) + limit?.let { " / ${formatElapsed(it.recordingMs(factor))}" }.orEmpty() +
        " \u2192 ${formatElapsed(TimeLapse.clipDurationMs(elapsedMs, factor))}"

/** Seconds left of the astro exposure, rounded up and never below 0; the big timer and its TalkBack text share it. */
internal fun astroRemainingSeconds(elapsedMs: Long, totalMs: Long): Int =
    (((totalMs - elapsedMs).coerceAtLeast(0L) + 999L) / 1_000L).toInt()

/**
 * Remaining time of an astro exposure as `m:ss` (e.g. `4:00`, `3:59`, `0:09`), rounded up to the next second so the
 * timer starts at the planned total and reaches `0:00` at the end (#224).
 */
fun formatAstroRemaining(elapsedMs: Long, totalMs: Long): String {
    val seconds = astroRemainingSeconds(elapsedMs, totalMs)
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

/** `mm:ss`, or `h:mm:ss` from one hour on. */
fun formatElapsed(elapsedMs: Long): String {
    val total = elapsedMs.coerceAtLeast(0) / 1000
    val hours = total / 3600
    val minutes = total % 3600 / 60
    val seconds = total % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

/** Astro flow before the exposure starts (#224): waiting for stillness, or the 3 s countdown. */
enum class AstroStage { IDLE, WAITING, COUNTDOWN }

/** Short hint above the shutter during the astro exposure (#224): a shake warning or a rotating tip slot. */
@Immutable
sealed interface AstroNotice {
    data object SHAKE : AstroNotice

    /** [slot] is the 7 s cycle index; the UI picks the actual saying once per slot from the weighted pools. */
    @Immutable
    data class Tip(val slot: Int) : AstroNotice
}

/** How long one tip stays and how long the place stays empty before the next one (#224). */
internal const val ASTRO_TIP_SHOW_MS = 5_000L
internal const val ASTRO_TIP_HIDE_MS = 2_000L

/** Tips fade in and out slowly, unlike the 250 ms controls (#224). */
internal const val ASTRO_TIP_FADE_MS = 700

/**
 * The tip slot visible at [elapsedMs], or null during the pause between tips: every 7 s a slot shows for 5 s
 * (with a slow 700 ms fade in and out), then the place is empty for 2 s (#224).
 */
internal fun astroTipSlot(elapsedMs: Long): Int? {
    val t = elapsedMs.coerceAtLeast(0L)
    val cycle = ASTRO_TIP_SHOW_MS + ASTRO_TIP_HIDE_MS
    if (t % cycle >= ASTRO_TIP_SHOW_MS) return null
    return (t / cycle).toInt()
}

/**
 * Night choice of the night tile (#218): Aus (auto night off), Auto (auto night in the dark, normal photo), Max (night
 * mode, always night) and Astro (#224, the long-exposure astro mode). Derived from light wish and night mode, not a
 * stored setting of its own.
 */
enum class NightSetting { OFF, AUTO, MAX, ASTRO }

/** What a tap on the night pill does: nothing yet, or open the night sheet on its night tile (#218). */
enum class NightPillTap { NONE, OPEN_PANEL }

/**
 * Night pill (#142, like Google Camera): moon and the seconds a night shot takes now. [seconds] is null where the
 * camera gives no estimate (then only the moon). [auto] draws the moon with an A while auto night runs in photo; a
 * tap always opens the night sheet (#218), never switches the mode by itself.
 */
@Immutable
data class NightPillState(
    val seconds: Int?,
    val tap: NightPillTap = NightPillTap.NONE,
    val auto: Boolean = false,
    val astro: Boolean = false,
)

/**
 * Night mode shows the pill always, photo only while auto night runs (a dark scene). It leaves during a night shot:
 * its tap would open the sheet while the shot runs.
 * ponytail: the seconds are the extension's estimate (capture and processing), not checked against a stopwatch on the
 * Pixel yet; calibrate with the "Night shot" log once a dark evening allows (#142).
 */
internal fun nightPill(
    engine: CameraUiState,
    screenMode: ScreenMode,
    nightChoice: NightSetting?,
    openPanel: Boolean = false,
): NightPillState? {
    if (engine.nightCaptureRunning) return null
    val running = engine.binding == BindingStatus.BOUND && engine.boundNight
    val seconds = engine.nightEstimateMs?.takeIf { running }?.let { ((it + 500) / 1000).toInt().coerceAtLeast(1) }
    val tap = if (openPanel) NightPillTap.OPEN_PANEL else NightPillTap.NONE
    return when {
        screenMode.astro -> NightPillState(seconds = null, tap = tap, auto = false, astro = true)
        screenMode.night -> NightPillState(seconds, tap, auto = false)
        running && nightChoice == NightSetting.AUTO -> NightPillState(seconds, tap, auto = true)
        else -> null
    }
}
