package de.falkloewert.cameraapp.v2

import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraEngine
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.PreviewSnapshot
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.media.gallery.CaptureSource
import android.net.Uri
import de.falkloewert.cameraapp.feature.filmchen.FilmchenBackupKeeper
import de.falkloewert.cameraapp.feature.filmchen.FilmchenController
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoDraft
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoSource
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import de.falkloewert.cameraapp.feature.filmchen.export.FilmchenExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** Steps of the warm/cold slider per side, see [CameraViewModel.setWarmth]. */
internal const val WARMTH_STEPS = 20

private const val COUNTDOWN_TICK_MS = 1000L

/** Seconds of the astro countdown before the exposure starts (#224). */
internal const val ASTRO_COUNTDOWN_SECONDS = 3

/** A quick second tap after starting a night photo must not immediately discard it. */
internal const val NIGHT_CANCEL_LOCK_MS = 500L

/** The clip starts up to this much after the clock (camera and encoder); without it a 10 s video would come out as 9.9 s. */
private const val LAPSE_START_MS = 500L

/** Debounce window for continuous exposure/warmth slider writes to [SettingsStore]. */
internal const val SETTINGS_SAVE_DEBOUNCE_MS = 250L

/** How long leaving the viewfinder waits for photos on their way, see [CameraViewModel.afterPhotos]. */
internal const val PHOTO_WAIT_MS = 3_000L

/**
 * Holds the [CameraEngine] across configuration changes and turns its state into [CameraScreenState].
 * [onRelease] runs once in [onCleared] (the production factory passes `CameraXEngine::release`).
 * [settingsStore] keeps the settings sheet's choices; the engine gets its camera part at construction, the
 * ViewModel the self-timer, and every change is saved. [hasLightSensor]: the device can measure the ambient
 * light, see [onAmbientLight]. [clock] is injectable for tests. [filmchenFactory] builds the Filmchen target on the
 * ViewModel's scope; without it the camera has no Filmchen. [exporter] outlives the ViewModel; its finished exports
 * go into the manifests here, also one that finished while no ViewModel was alive. [backup] keeps the
 * Filmchen-Sicherung with the Filmchen and the settings and brings them back after a reinstall; its file picker opens
 * in [backupPickerStart]. [captures] is what the gallery shows; without it the gallery is empty.
 */
class CameraViewModel(
    private val engine: CameraEngine,
    private val clock: () -> Long = ::monotonicMillis,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val onRelease: () -> Unit = {},
    private val settingsStore: SettingsStore = SettingsStore.InMemory(),
    hasLightSensor: Boolean = true,
    filmchenFactory: ((CoroutineScope) -> FilmchenController)? = null,
    val exporter: FilmchenExporter? = null,
    val backup: FilmchenBackupKeeper? = null,
    val backupPickerStart: Uri? = null,
    hasRotationVector: Boolean = false,
    sweepAvailable: Boolean = false,
    private val captures: CaptureSource? = null,
    initialSettings: StoredSettings = settingsStore.load(),
) : ViewModel() {

    val filmchen: FilmchenController? = filmchenFactory?.invoke(viewModelScope)?.also { it.start() }

    init {
        if (filmchen != null && exporter != null) {
            viewModelScope.launch {
                // Wait until manifests are loaded so a pending export is never dropped against an empty pre-load list.
                filmchen.state.first { it.loaded }
                // Track in-flight attempts: a failed recordExport removes itself so a retry can succeed.
                val inFlight = mutableSetOf<Any>()
                exporter.results.collect { outcomes ->
                    outcomes.filter(inFlight::add).forEach { outcome ->
                        filmchen.recordExport(
                            folder = outcome.folder,
                            cuts = outcome.cuts,
                            record = outcome.record,
                            deleteClips = outcome.deleteClips,
                            onSaved = {
                                viewModelScope.launch(Dispatchers.IO) { exporter.recorded(outcome) }
                            },
                            onFinished = { ok ->
                                if (!ok) inFlight.remove(outcome)
                            },
                        )
                    }
                }
            }
        }
    }

    private val _filmchenEditor = MutableStateFlow<EditorRequest?>(null)

    /** The editor of a Filmchen lies over the camera or the gallery; closing it leads back there. */
    val filmchenEditor: StateFlow<EditorRequest?> = _filmchenEditor

    private val _helpOpen = MutableStateFlow(false)

    /** Info & Hilfe shows instead of the camera (#138). */
    val helpOpen: StateFlow<Boolean> = _helpOpen

    private val local = MutableStateFlow(
        LocalState(
            seenResultSeq = engine.state.value.resultSeq,
            seenRejectionSeq = engine.state.value.rejectionSeq,
            seenTriggerSeq = engine.state.value.triggerSeq,
            timerSeconds = initialSettings.timerSeconds,
            grid = initialSettings.grid,
            hasLightSensor = hasLightSensor,
            hasRotationVector = hasRotationVector,
            sweepAvailable = sweepAvailable,
        ),
    )

    private val ambientLux = MutableSharedFlow<Float>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The running self-timer, the mode and lens it was started on and what it does at the end. */
    private var countdownJob: Job? = null
    private var countdownMode: CaptureMode? = null
    private var countdownLens: LensFacing? = null
    private var countdownAction: CameraAction? = null

    /** Runs while a time lapse with a limit records, see [watchTimeLapseLimit]. */
    private var lapseStopJob: Job? = null

    /** Astro flow before the exposure (#224): stillness filter and the countdown job. */
    private val astroMotion = AstroMotionFilter()
    private var astroCountdownJob: Job? = null
    private var astroShakeSent = false
    private var astroExposureActive = false

    /** Start of the running night photo, for the short lock that swallows a double tap. */
    private var nightStartedAt: Long? = null

    val previewReading = engine.previewReading

    val uiState: StateFlow<CameraScreenState> =
        combine(engine.state, engine.capabilities, local, ::buildScreenState).stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = buildScreenState(engine.state.value, engine.capabilities.value, local.value),
        )

    /** Debounced persistence for continuous exposure/warmth slider drags; discrete settings save at once. */
    private var lastSavedSettings = currentSettings()
    private var settingsSaveJob: Job? = null

    init {
        viewModelScope.launch {
            engine.state.collect {
                onEngineState(it)
                stopCountdownIfInterrupted(it)
                watchTimeLapseLimit(it)
            }
        }
        val uiSettings = local.distinctUntilChanged { a, b ->
            a.timerSeconds == b.timerSeconds && a.grid == b.grid
        }
        val cameraSettings = engine.state.distinctUntilChanged { a, b ->
            a.settings == b.settings && a.exposureEv == b.exposureEv && a.warmth == b.warmth
        }
        viewModelScope.launch {
            // Only signal changes here. Materialize StoredSettings once when the drag settles.
            combine(cameraSettings, uiSettings) { _, _ -> Unit }.collect {
                val camera = engine.state.value
                val ui = local.value
                val saved = lastSavedSettings
                settingsSaveJob?.cancel()
                settingsSaveJob = null
                if (camera.settings != saved.camera || ui.timerSeconds != saved.timerSeconds || ui.grid != saved.grid) {
                    saveCurrentSettings()
                } else if (camera.exposureEv != saved.exposureEv || camera.warmth != saved.warmth) {
                    settingsSaveJob = viewModelScope.launch {
                        delay(SETTINGS_SAVE_DEBOUNCE_MS)
                        settingsSaveJob = null
                        saveCurrentSettings()
                    }
                }
            }
        }
        if (filmchen != null && backup != null) {
            // Slider changes do not belong in a Filmchen-Sicherung.
            val captureSettings = engine.state.map { it.settings }.distinctUntilChanged()
            val settings = combine(captureSettings, uiSettings) { camera, ui ->
                encode(StoredSettings(camera, ui.timerSeconds, ui.grid))
            }
            backup.start(viewModelScope, filmchen, settings) { applySettings(decode(it::get)) }
        }
        findLastSaved()
    }

    /** The settings of a Filmchen-Sicherung taken over after a reinstall; saved like any change. */
    private fun applySettings(settings: StoredSettings) {
        val camera = settings.camera
        engine.dispatch(CameraAction.SetPhotoAspect(camera.photoAspect))
        engine.dispatch(CameraAction.SetPhotoResolution(camera.photoResolution))
        engine.dispatch(CameraAction.RestoreSettings(camera.light, camera.videoQuality))
        engine.dispatch(CameraAction.SetBubbleSize(camera.bubbleSize))
        // The looks first: a style that is not among them would be stepped past.
        engine.dispatch(CameraAction.SetBubbleLooks(camera.bubbleLooks))
        engine.dispatch(CameraAction.SetBubbleStyle(camera.bubbleStyle))
        engine.dispatch(CameraAction.SetBubbleBorderColor(camera.bubbleBorderColor))
        setTimer(settings.timerSeconds)
        setGrid(settings.grid)
    }

    /** Turns the ambient light into [CameraAction.SetSceneDark] while the light sensor runs. */
    private var sceneLightJob: Job? = null

    /**
     * The light sensor starts (app in the foreground): a fresh [sceneDark], so its first reading counts at once
     * after a return to the app too, and no settle or hold from before the stop carries over.
     */
    fun startSceneLight() {
        sceneLightJob?.cancel()
        // Level, not edge: a dark/bright change that has to wait (a photo is saved, a countdown runs, both would
        // break with the rebind) is reconsidered when either blocker clears.
        sceneLightJob = viewModelScope.launch {
            val scene = engine.state.distinctUntilChanged { a, b ->
                a.sceneDark == b.sceneDark && a.photosInProgress == b.photosInProgress
            }
            val idle = local.map { it.countdown == null }.distinctUntilChanged()
            combine(ambientLux.sceneDark(), scene, idle) { dark, camera, countdownIdle ->
                dark.takeIf { it != camera.sceneDark && camera.photosInProgress == 0 && countdownIdle }
            }
                .filterNotNull()
                .collect { engine.dispatch(CameraAction.SetSceneDark(it)) }
        }
    }

    /** The light sensor stops (app in the background); the scene stays as last measured. */
    fun stopSceneLight() {
        sceneLightJob?.cancel()
        sceneLightJob = null
    }

    /** One ambient light reading in lux, between [startSceneLight] and [stopSceneLight]; drives auto night. */
    fun onAmbientLight(lux: Float) {
        ambientLux.tryEmit(lux)
    }

    /** Derives feedback from the engine's counters; successes only update the thumbnail. */
    private fun onEngineState(state: CameraUiState) = local.update { s ->
        var next = s
        val capture = state.astroCapture
        if (capture != null) {
            if (!astroExposureActive) {
                astroExposureActive = true
                astroCountdownJob?.cancel()
                astroCountdownJob = null
                astroShakeSent = false
                next = next.copy(astroStage = AstroStage.IDLE, astroCountdown = null)
            }
        } else if (astroExposureActive) {
            astroExposureActive = false
            astroShakeSent = false
            astroMotion.reset()
            next = next.copy(astroStage = AstroStage.IDLE, astroCountdown = null)
        } else if (next.astroStage != AstroStage.IDLE && (!state.astroMode || state.mode != CaptureMode.PHOTO || state.dual)) {
            cancelAstroCountdown()
            astroMotion.reset()
            next = next.copy(astroStage = AstroStage.IDLE, astroCountdown = null)
        }
        if (state.isRecording && s.recordingStartedAt == null) next = next.copy(recordingStartedAt = clock())
        if (!state.isRecording && s.recordingStartedAt != null) {
            next = next.copy(recordingStartedAt = null, recordingStoppedAt = null, recordingPausedAt = null)
        }
        if (state.isRecording && state.isPaused && s.recordingPausedAt == null) next = next.copy(recordingPausedAt = clock())
        if (state.isRecording && !state.isPaused && s.recordingPausedAt != null) {
            next = next.copy(
                recordingStartedAt = next.recordingStartedAt?.plus(clock() - s.recordingPausedAt),
                recordingPausedAt = null,
            )
        }
        if (state.isStopping && s.recordingStoppedAt == null) next = next.copy(recordingStoppedAt = clock())
        if (!state.nightCaptureRunning) nightStartedAt = null
        // The pause timer holds for one resume only (#197): recording again or stopped, it is off.
        if (!state.isPaused && s.pauseTimerSeconds != 0) next = next.copy(pauseTimerSeconds = 0)
        val videoMode = !state.dual && ControlMap.world(ScreenMode.of(state.mode, dual = false)) == CaptureWorld.VIDEO
        if (videoMode && state.mode != s.lastVideoMode) {
            next = next.copy(lastVideoMode = state.mode)
        }

        if (state.resultSeq != s.seenResultSeq) {
            next = next.copy(seenResultSeq = state.resultSeq)
            val result = state.lastResult
            if (result is CameraResult.Saved) {
                next = next.copy(lastSaved = SavedMedia(result.uri, result.mode, result.subfolder), lastSavedAt = wallClock())
            }
            if (result is CameraResult.Saved && result.shakeWarning) next = next.withMessage(MessageKind.ASTRO_SHAKE)
            if (result != null) messageFor(result)?.let { next = next.withMessage(it) }
        }
        if (state.triggerSeq != s.seenTriggerSeq) {
            next = next.copy(
                seenTriggerSeq = state.triggerSeq,
                cue = state.lastTrigger?.let { ShutterCue(state.triggerSeq, it) },
            )
        }
        if (state.rejectionSeq != s.seenRejectionSeq) {
            next = next.copy(seenRejectionSeq = state.rejectionSeq)
            state.lastRejection?.let { next = next.withMessage(messageFor(it)) }
        }
        next
    }

    private fun LocalState.withMessage(kind: MessageKind) =
        copy(message = UiMessage(messageCount + 1, kind), messageCount = messageCount + 1)

    /** The UI shows the message [id]; a newer message stays. */
    fun onMessageShown(id: Long) = local.update { if (it.message?.id == id) it.copy(message = null) else it }

    /** The UI played the cue [id]; a newer cue stays. */
    fun onCueHandled(id: Long) = local.update { if (it.cue?.id == id) it.copy(cue = null) else it }

    /**
     * [afterRequest] is true once the system dialog ran; only then does a missing grant with
     * no rationale mean "blocked for good" instead of "not asked yet".
     */
    fun onPermissionsChecked(camera: PermissionCheck, mic: PermissionCheck, afterRequest: Boolean) =
        local.update {
            val requested = it.requestedBefore || afterRequest
            it.copy(
                requestedBefore = requested,
                access = resolveAccess(camera, requested),
                micAccess = resolveAccess(mic, requested),
            )
        }

    /**
     * [snapshot] is the dual camera's photo, [streaming] holds a rebind back, [beforeRebind] precedes its
     * black preview (may suspend), see [CameraAction.BindPreview].
     */
    fun bind(
        surfaceProvider: Preview.SurfaceProvider,
        owner: LifecycleOwner,
        snapshot: (() -> PreviewSnapshot?)? = null,
        streaming: (() -> Boolean)? = null,
        preparePreview: ((dual: Boolean, slowMotion: Boolean) -> Unit)? = null,
        beforeRebind: (suspend () -> Unit)? = null,
    ) = engine.dispatch(CameraAction.BindPreview(surfaceProvider, owner, snapshot, streaming, preparePreview, beforeRebind))

    fun unbind() = engine.dispatch(CameraAction.UnbindPreview)

    /** The regular session remains detached until the guided screen leaves composition. */
    private val _guided = MutableStateFlow<ScreenMode?>(null)
    val guided: StateFlow<ScreenMode?> = _guided
    val capabilities get() = engine.capabilities

    fun onScanAvailable(available: Boolean) {
        local.update { it.copy(scanAvailable = available) }
    }

    fun openScans() {
        _gallery.value = GalleryRequest(null, scansTab = true)
    }

    fun closeGuided() {
        dropGuidedWish()
        _guided.value = null
    }

    /** A guided mode tapped while the camera still binds: opens once it is bound, the last mode tapped wins. */
    private var guidedWish: Job? = null

    private fun dropGuidedWish() {
        guidedWish?.cancel()
        local.update { it.copy(guidedWish = null) }
    }

    /** [taken] in epoch milliseconds. Stitching takes a while, a photo taken since then stays in front. */
    fun panoramaSaved(uri: String, taken: Long) = local.update {
        if (taken < it.lastSavedAt) it else it.copy(lastSaved = SavedMedia(uri, CaptureMode.PHOTO), lastSavedAt = taken)
    }

    /** Sphere or panorama to look around in, opened from the gallery or the notification. */
    private val _sphere = MutableStateFlow<String?>(null)
    val sphere: StateFlow<String?> = _sphere

    fun showSphere(uri: String?) { _sphere.value = uri }

    /**
     * Dual camera on or off first: it may change the capture mode (from slow motion to video). Where that is
     * rejected (recording, photo in progress) or waits for a running bind, the mode stays too, so the screen never
     * lands in a mix of both.
     * Night mode is a photo of its own: it turns dual off itself, so a rejection leaves dual on; any other mode ends
     * it (CameraStateReducer: SelectMode).
     */
    fun selectMode(mode: ScreenMode) {
        dropGuidedWish()
        if (mode.guided || mode == ScreenMode.SCAN) {
            if (_guided.value == null && engine.state.value.binding == BindingStatus.BINDING) {
                local.update { it.copy(guidedWish = mode) }
                guidedWish = viewModelScope.launch {
                    if (engine.state.first { it.binding != BindingStatus.BINDING }.binding == BindingStatus.BOUND) openGuided(mode)
                    local.update { it.copy(guidedWish = null) }
                }
            } else {
                openGuided(mode)
            }
            return
        }
        closeGuided()
        if (mode.astro) return engine.dispatch(CameraAction.SetAstroMode(true))
        if (mode.night) return engine.dispatch(CameraAction.SetNightMode(true))
        engine.dispatch(CameraAction.SetDual(mode.dual))
        if (engine.state.value.dual == mode.dual) engine.dispatch(CameraAction.SelectMode(mode.capture))
    }

    private fun openGuided(mode: ScreenMode) {
        val camera = engine.state.value
        val state = currentScreenState()
        if (state.modeBarVisible && mode in state.worldModes && camera.photosInProgress == 0 &&
            (_guided.value != null || camera.binding == BindingStatus.BOUND)
        ) _guided.value = mode
    }

    /**
     * Mode bar: a capture mode. The dual camera stays on where it can (photo and video); slow motion and time lapse
     * turn it off.
     */
    fun selectBarMode(mode: ScreenMode) {
        if (mode.guided || mode == ScreenMode.SCAN) return selectMode(mode)
        val dual = engine.state.value.dual
        selectMode(
            ScreenMode.entries.firstOrNull {
                it.capture == mode.capture && it.dual == dual && it.night == mode.night && it.astro == mode.astro
            } ?: mode,
        )
    }

    /** Panorama or 360° in the sheet of „Pano/360°“ (#335); kept until the process ends. */
    fun chooseGuided(kind: ScreenMode) {
        local.update { it.copy(guidedKind = kind) }
        selectMode(kind)
    }

    /** Dual switch in the rail: photo and video stay what they are, slow motion and time lapse go to video. */
    fun toggleDual() = setDual(!engine.state.value.dual)

    fun setDual(on: Boolean) = engine.dispatch(CameraAction.SetDual(on))

    /**
     * Foto/Video switch: photo, or the video mode used last (video if it is gone, e.g. on the other lens). The
     * dual camera stays on, it is in both worlds.
     */
    fun selectWorld(world: CaptureWorld) {
        if (engine.state.value.dual) {
            return selectMode(if (world == CaptureWorld.PHOTO) ScreenMode.DUAL_PHOTO else ScreenMode.DUAL_VIDEO)
        }
        // Straight from the engine: the screen state may lag one frame behind a lens switch.
        val last = local.value.lastVideoMode
        val available = CameraStateReducer.supports(last, engine.state.value.lens, engine.capabilities.value)
        val target = when (world) {
            CaptureWorld.PHOTO -> CaptureMode.PHOTO
            CaptureWorld.VIDEO -> if (available) last else CaptureMode.VIDEO
        }
        selectMode(ScreenMode.of(target, dual = false))
    }

    /** The selfie bubble came to rest in [corner]. */
    fun moveBubble(corner: BubbleCorner) = engine.dispatch(CameraAction.SetBubbleCorner(corner))

    /** A pinch on the selfie bubble chose [size]. */
    fun resizeBubble(size: BubbleSize) = engine.dispatch(CameraAction.SetBubbleSize(size))

    /** The arrows of the selected selfie bubble chose [style]. */
    fun styleBubble(style: BubbleStyle) = engine.dispatch(CameraAction.SetBubbleStyle(style))

    /** The settings sheet ticked [looks] for the arrows of the selfie bubble to step through. */
    fun setBubbleLooks(looks: Set<BubbleStyle>) = engine.dispatch(CameraAction.SetBubbleLooks(looks))

    /** The settings sheet chose the border [color] of the selfie bubble. */
    fun setBubbleBorderColor(color: BubbleBorderColor) = engine.dispatch(CameraAction.SetBubbleBorderColor(color))

    /** The selfie bubble is on its way, centered at ([x], [y]) in viewfinder fractions. */
    fun dragBubble(x: Float, y: Float) = engine.dispatch(CameraAction.MoveBubble(x, y))

    /**
     * With a self-timer a press starts the countdown (photo and video alike, #180), a press during it cancels it.
     * During a night photo a press cancels it (after a short lock against a double tap). Otherwise photo: capture;
     * video, slow motion and time lapse: start, or stop while recording (never delayed).
     */
    fun onShutter() {
        // The camera screen still shows for a moment while a guided series is about to replace it.
        if (_guided.value != null) return
        val state = engine.state.value
        if (state.mode == CaptureMode.PHOTO && state.astroMode && !state.dual) return onAstroShutter()
        if (state.nightCaptureRunning) {
            val started = nightStartedAt
            if (started == null || clock() - started >= NIGHT_CANCEL_LOCK_MS) {
                nightStartedAt = null
                engine.dispatch(CameraAction.CancelNight)
            }
            return
        }
        if (countdownJob != null) return cancelCountdown()
        val seconds = local.value.timerSeconds
        if (seconds > 0 && !state.isRecording && uiState.value.shutterEnabled) {
            return startCountdown(seconds, state.mode, state.lens, if (state.mode == CaptureMode.PHOTO) CameraAction.CapturePhoto else CameraAction.StartRecording)
        }
        dispatchShutter(
            when {
                state.mode == CaptureMode.PHOTO -> CameraAction.CapturePhoto
                state.isRecording -> CameraAction.StopRecording
                else -> CameraAction.StartRecording
            },
        )
    }

    private fun dispatchShutter(action: CameraAction) {
        engine.dispatch(action)
        if (action == CameraAction.CapturePhoto && engine.state.value.nightCaptureRunning) nightStartedAt = clock()
    }

    /**
     * The photo button while recording (#195): a photo now, the clip goes on. Never the self-timer, and a countdown
     * to resume (#197) keeps running, unlike [onShutter].
     */
    fun onVideoPhoto() = engine.dispatch(CameraAction.CapturePhoto)

    /**
     * Pauses the running video recording, or continues a paused one; with a pause timer (#197) after its countdown.
     * During that countdown the button cancels it, like the cross in the shutter.
     */
    fun onPauseResume() {
        val state = engine.state.value
        if (countdownJob != null) return cancelCountdown()
        val seconds = local.value.pauseTimerSeconds
        if (state.isPaused && seconds > 0) return startCountdown(seconds, state.mode, state.lens, CameraAction.ResumeRecording)
        engine.dispatch(if (state.isPaused) CameraAction.ResumeRecording else CameraAction.PauseRecording)
    }

    private fun startCountdown(seconds: Int, mode: CaptureMode, lens: LensFacing, action: CameraAction) {
        countdownMode = mode
        countdownLens = lens
        countdownAction = action
        countdownJob = viewModelScope.launch {
            for (left in seconds downTo 1) {
                local.update { it.copy(countdown = left) }
                delay(COUNTDOWN_TICK_MS)
            }
            countdownJob = null
            // Capture first: with the countdown gone a waiting auto night switch rebinds at once, the photo
            // must be pending by then (the switch then waits for it). Any change of mode stopped the countdown.
            dispatchShutter(action)
            local.update { it.copy(countdown = null) }
        }
    }

    /** Stops a running self-timer; also when the app leaves the foreground (the camera stays bound then). */
    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        local.update { it.copy(countdown = null) }
    }

    /**
     * Shutter in astro mode (#224): starts the stillness wait, cancels it during wait/countdown, or stops a running
     * exposure (the X before the first frame aborts without saving, the stop square after it saves).
     */
    private fun onAstroShutter() {
        val localState = local.value
        if (localState.astroStage != AstroStage.IDLE || localState.astroCountdown != null) {
            cancelAstroCountdown()
            astroMotion.reset()
            local.update { it.copy(astroStage = AstroStage.IDLE, astroCountdown = null) }
            return
        }
        val capture = engine.state.value.astroCapture
        if (capture != null) {
            if (capture.saving) return
            engine.dispatch(CameraAction.StopAstro)
            return
        }
        if (engine.state.value.binding != BindingStatus.BOUND || !uiState.value.shutterEnabled) return
        astroMotion.reset()
        astroShakeSent = false
        local.update { it.copy(astroStage = AstroStage.WAITING, astroCountdown = null) }
    }

    private fun cancelAstroCountdown() {
        astroCountdownJob?.cancel()
        astroCountdownJob = null
    }

    /**
     * Sensor reading for the astro mode (#224): [omega] is the gyroscope magnitude in rad/s, [accel] the deviation
     * of the accelerometer magnitude from 1 g. Drives the stillness wait, the countdown reset and the shake warning.
     */
    fun onAstroMotion(omega: Float, accel: Float) {
        val now = clock()
        val reading = astroMotion.update(omega, accel, now)
        when (local.value.astroStage) {
            AstroStage.WAITING -> if (astroMotion.ready(reading)) startAstroCountdown()
            AstroStage.COUNTDOWN -> if (reading.moving) backToAstroWaiting()
            AstroStage.IDLE -> {
                val capture = engine.state.value.astroCapture
                if (capture != null && !capture.saving && reading.shaking != astroShakeSent) {
                    astroShakeSent = reading.shaking
                    engine.dispatch(CameraAction.AstroShake(reading.shaking))
                }
            }
        }
    }

    private fun startAstroCountdown() {
        if (local.value.astroStage != AstroStage.WAITING) return
        cancelAstroCountdown()
        local.update { it.copy(astroStage = AstroStage.COUNTDOWN, astroCountdown = ASTRO_COUNTDOWN_SECONDS) }
        astroCountdownJob = viewModelScope.launch {
            for (left in ASTRO_COUNTDOWN_SECONDS downTo 1) {
                if (left != ASTRO_COUNTDOWN_SECONDS) local.update { it.copy(astroCountdown = left) }
                delay(COUNTDOWN_TICK_MS)
            }
            astroCountdownJob = null
            if (local.value.astroStage == AstroStage.COUNTDOWN) {
                local.update { it.copy(astroStage = AstroStage.IDLE, astroCountdown = null) }
                engine.dispatch(CameraAction.StartAstro)
            }
        }
    }

    private fun backToAstroWaiting() {
        cancelAstroCountdown()
        if (local.value.astroStage != AstroStage.COUNTDOWN) return
        local.update { it.copy(astroStage = AstroStage.WAITING, astroCountdown = null) }
    }

    /** The app went to the background or left astro: drop a running wait/countdown without touching the camera. */
    fun cancelAstroFlow() {
        cancelAstroCountdown()
        astroMotion.reset()
        astroShakeSent = false
        val capture = engine.state.value.astroCapture
        if (capture != null && !capture.saving) engine.dispatch(CameraAction.CancelAstro)
        local.update { it.copy(astroStage = AstroStage.IDLE, astroCountdown = null) }
    }

    /**
     * Anything that rebinds or ends the session (mode, lens, double tap, night fallback, error) stops it;
     * auto night waits for the countdown instead. A countdown to resume (#197) also ends with the pause.
     */
    private fun stopCountdownIfInterrupted(state: CameraUiState) {
        if (countdownJob == null) return
        val resumeGone = countdownAction == CameraAction.ResumeRecording && (!state.isPaused || state.isStopping)
        if (state.mode != countdownMode || state.binding != BindingStatus.BOUND || state.lens != countdownLens || resumeGone) {
            cancelCountdown()
        }
    }

    fun setTimer(seconds: Int) {
        if (seconds in TIMER_SECONDS) local.update { it.copy(timerSeconds = seconds) }
    }

    /** Only while paused: the reset when recording goes on lives in [onEngineState]. */
    fun setPauseTimer(seconds: Int) {
        if (seconds in TIMER_SECONDS && engine.state.value.isPaused) local.update { it.copy(pauseTimerSeconds = seconds) }
    }

    fun setGrid(on: Boolean) = local.update { it.copy(grid = on) }

    fun setPhotoAspect(aspect: PhotoAspect) = engine.dispatch(CameraAction.SetPhotoAspect(aspect))
    fun setPhotoResolution(resolution: PhotoResolution) = engine.dispatch(CameraAction.SetPhotoResolution(resolution))

    fun setLight(light: LightMode) = engine.dispatch(CameraAction.SetLight(light))

    /**
     * Night choice of the night tile (#218): Off turns auto night off, Auto turns it on (both leave night mode back to
     * photo), Max selects night mode; Astro is a grey placeholder and changes nothing.
     */
    fun selectNightSetting(setting: NightSetting) {
        val state = engine.state.value
        val nightMode = state.nightMode
        val astroMode = state.astroMode
        when (setting) {
            NightSetting.OFF -> {
                if (astroMode) engine.dispatch(CameraAction.SetAstroMode(false))
                engine.dispatch(CameraAction.SetLight(LightMode.OFF))
                if (nightMode) engine.dispatch(CameraAction.SetNightMode(false))
            }
            NightSetting.AUTO -> {
                if (astroMode) engine.dispatch(CameraAction.SetAstroMode(false))
                engine.dispatch(CameraAction.SetLight(LightMode.AUTO_NIGHT))
                if (nightMode) engine.dispatch(CameraAction.SetNightMode(false))
            }
            NightSetting.MAX -> engine.dispatch(CameraAction.SetNightMode(true))
            NightSetting.ASTRO -> if (!astroMode) engine.dispatch(CameraAction.SetAstroMode(true))
        }
    }

    fun setVideoQuality(quality: VideoQuality) = engine.dispatch(CameraAction.SetVideoQuality(quality))

    fun setTorch(enabled: Boolean) = engine.dispatch(CameraAction.SetTorch(enabled))

    /**
     * The light button: the flash for a back photo, else the torch, which on the front lens and in the dual camera
     * also lights the screen as ring light (see [RailState.light]).
     */
    fun toggleLight() {
        val state = engine.state.value
        if (state.mode == CaptureMode.PHOTO && !state.dual && engine.capabilities.value.forFacing(state.lens)?.hasFlashUnit == true) {
            setLight(if (state.settings.light == LightMode.FLASH) LightMode.OFF else LightMode.FLASH)
        } else {
            setTorch(!state.torch)
        }
    }

    /** The night button; flash and auto night are one choice, so night on turns the flash off and the other way round. */
    fun toggleNight() =
        setLight(if (engine.state.value.settings.light == LightMode.AUTO_NIGHT) LightMode.OFF else LightMode.AUTO_NIGHT)

    fun switchLens() = selectLens(if (engine.state.value.lens == LensFacing.BACK) LensFacing.FRONT else LensFacing.BACK)

    fun selectLens(lens: LensFacing) = engine.dispatch(CameraAction.SelectLens(lens))

    /** Tap on the viewfinder; [point] comes from the preview view and already accounts for crop and mirroring. */
    fun focusAt(point: MeteringPoint, x: Float = 0.5f, y: Float = 0.5f) = engine.dispatch(CameraAction.FocusAt(point, x, y))

    /** Double tap on the viewfinder: the lens button, except while it is disabled (slow-motion recording, one lens). */
    fun onViewfinderDoubleTap() {
        if (uiState.value.canSwitchLens) switchLens()
    }

    /** Brightness slider: exposure compensation index, the engine clamps to the range. */
    fun setExposure(index: Int) = engine.dispatch(CameraAction.SetExposure(index))

    /** The badge's reset: brightness and warm/cold back to neutral (#112). */
    fun resetAdjustments() = engine.dispatch(CameraAction.ResetAdjustments)

    /** Warm/cold slider, -1 to 1, rounded to [WARMTH_STEPS] steps per side: fewer camera requests while dragging. */
    fun setWarmth(warmth: Float) =
        engine.dispatch(CameraAction.SetWarmth((warmth * WARMTH_STEPS).roundToInt() / WARMTH_STEPS.toFloat()))

    fun setZoom(ratio: Float) = engine.dispatch(CameraAction.SetZoom(ratio))

    fun setSlowMotionRate(fps: Int) = engine.dispatch(CameraAction.SetSlowMotionRate(fps))

    /**
     * Turns one [dial] of the next time lapse (#217, #219, #377). The only way in for speed and times: with two given times
     * the speed follows, so they must never be set apart. Fixed while it records.
     */
    internal fun setTimeLapse(dial: LapseDial, value: Long?) {
        val state = engine.state.value
        if (state.isRecording) return
        val next = LapseSetting(state.timeLapseFactor, local.value.timeLapseLimit).with(dial, value)
        local.update { it.copy(timeLapseLimit = next.limit) }
        if (next.factor != state.timeLapseFactor) engine.dispatch(CameraAction.SetTimeLapseFactor(next.factor))
    }

    /**
     * Stops a time lapse at its limit (#219). Only recorded time counts: a pause ends the wait, going on starts a new
     * one from the start time [onEngineState] has moved by then. Not left to CameraX, whose own limit is checked per
     * frame, at 1800x once a minute.
     */
    private fun watchTimeLapseLimit(state: CameraUiState) {
        val target = local.value.timeLapseLimit?.recordingMs(state.timeLapseFactor)?.plus(LAPSE_START_MS)
        if (target == null || state.mode != CaptureMode.TIME_LAPSE || !state.isRecording || state.isPaused || state.isStopping) {
            lapseStopJob?.cancel()
            lapseStopJob = null
            return
        }
        if (lapseStopJob != null) return
        lapseStopJob = viewModelScope.launch {
            while (true) {
                val left = target - (clock() - (local.value.recordingStartedAt ?: return@launch))
                if (left <= 0) break
                delay(left)
            }
            // Not the shutter's own way: with a countdown running a press would only cancel that.
            engine.dispatch(CameraAction.StopRecording)
        }
    }

    /** Zoom when the running pinch started, null without one. */
    private var pinchStart: Float? = null

    /** [factor] is the scale change of one pinch step. It counts double, as in the old app (#269): 0.5x to 30x in few moves. */
    fun pinchZoom(factor: Float) {
        val zoom = engine.state.value.zoomRatio
        if (pinchStart == null) pinchStart = zoom
        setZoom(zoom * factor * factor)
    }

    fun endPinch() {
        val start = pinchStart ?: return
        pinchStart = null
        ZoomStops.pinchSnap(start, engine.state.value.zoomRatio, uiState.value.zoomRange)?.let(::setZoom)
    }

    /** Raw `OrientationEventListener` angle; only a change of the snapped quarter turn reaches the camera. */
    fun onDeviceOrientation(sensorDegrees: Int) {
        val current = local.value.snappedDegrees
        val snapped = DeviceRotation.snap(sensorDegrees, current)
        if (snapped == current) return
        local.update { it.copy(snappedDegrees = snapped) }
        engine.dispatch(CameraAction.SetTargetRotation(DeviceRotation.surfaceRotation(snapped)))
    }

    /** Window rotation (`Surface.ROTATION_*`), reported after a configuration change. */
    fun onDisplayRotation(rotation: Int) = local.update { it.copy(displayRotation = rotation) }

    /**
     * The thumbnail of [uri] could not be loaded because the medium is gone (deleted in the gallery): drop it,
     * so no dead link stays clickable, and the next one takes its place. A newer capture is kept.
     */
    fun onThumbnailMissing(uri: String) {
        local.update { if (it.lastSaved?.uri == uri) it.copy(lastSaved = null) else it }
        findLastSaved()
    }

    /** An empty thumbnail shows the newest capture in the media store; one taken meanwhile stays. */
    private fun findLastSaved() {
        if (captures == null || local.value.lastSaved != null) return
        viewModelScope.launch {
            val newest = captures.latest() ?: return@launch
            // Every video counts as VIDEO here, the thumbnail and the gallery make no difference.
            val media = SavedMedia(newest.uri, if (newest.photo) CaptureMode.PHOTO else CaptureMode.VIDEO, found = true)
            local.update { if (it.lastSaved == null) it.copy(lastSaved = media, lastSavedAt = newest.takenMs) else it }
        }
    }

    private val _gallery = MutableStateFlow<GalleryRequest?>(null)

    /** The gallery shows instead of the camera (#117). */
    val gallery: StateFlow<GalleryRequest?> = _gallery
    val galleryCaptures: Flow<List<Capture>> = captures?.all ?: emptyFlow()
    val galleryTrash: Flow<List<Capture>> = captures?.trash ?: emptyFlow()

    /** A tap on the thumbnail while a photo is being saved: opens once it is, see [openGallery]. */
    private var galleryWish: Job? = null

    /**
     * The thumbnail's tap: the gallery at the last capture, or its overview while there is none. A clip of a Filmchen
     * opens in the editor there. Leaving the camera would fail a photo still being saved, so that one comes first and is
     * the capture then shown. [filmchenTab]: at the overview's tab with the Filmchen instead.
     */
    fun openGallery(filmchenTab: Boolean = false) {
        if (galleryWish?.isActive == true) return
        galleryWish = viewModelScope.launch {
            withTimeoutOrNull(GALLERY_WAIT_MS) { engine.state.first { it.photosInProgress == 0 } } ?: return@launch
            val last = local.value.lastSaved?.takeUnless { filmchenTab }
            val folder = last?.let { filmchenOf(it) }
            // Something else started while it waited.
            if (currentScreenState().thumbnailLeaves) return@launch
            if (last != null && folder != null) openFilmchenEditor(folder, last.uri) else _gallery.value = GalleryRequest(last?.uri, filmchenTab)
        }
    }

    /** The folder of the Filmchen [media] is in. A clip just taken may still be joining it. */
    private suspend fun filmchenOf(media: SavedMedia): String? {
        val controller = filmchen ?: return null
        return withTimeoutOrNull(GALLERY_WAIT_MS) {
            controller.state.first { controller.filmchenOf(media.uri) != null || (it.loaded && media.subfolder == null) }
            controller.filmchenOf(media.uri)?.folder
        }
    }

    fun showFilmchenTab(show: Boolean) = _gallery.update { it?.copy(filmchenTab = show, scansTab = false) }

    /** Moves captures of the gallery to the system's trash or back, also if the gallery closes meanwhile. Returns the ones that moved. */
    suspend fun setTrashed(uris: List<String>, trashed: Boolean): List<String> = viewModelScope.async {
        val moved = captures?.setTrashed(uris, trashed).orEmpty()
        if (moved.isEmpty()) return@async moved
        // The newest may be another one now. The gallery only opens with every photo saved, so nothing newer gets lost.
        local.update { it.copy(lastSaved = null) }
        findLastSaved()
        moved
    }.await()

    /** Deletes captures in the system's trash for good, also if the gallery closes meanwhile. Returns the ones that are gone. */
    suspend fun deleteForGood(uris: List<String>): List<String> = viewModelScope.async { captures?.delete(uris).orEmpty() }.await()

    /** "Edit" of a video in the gallery (#389), with the [range] chosen there (#222). */
    fun openVideoEditor(capture: Capture, range: SpeedRange? = null) {
        val source = VideoSource(
            capture.uri, capture.name, capture.takenMs, inProjectFolder = capture.filmchen != null, slowMotion = capture.slowMotion, timeLapse = capture.timeLapse,
        )
        _filmchenEditor.value = EditorRequest("", video = VideoDraft.of(source, capture.durationMs, range))
    }

    /** The editor's save of a single video: it stays in memory, here. */
    fun updateDraft(next: Filmchen) = _filmchenEditor.update { request ->
        request?.video?.let { request.copy(video = it.copy(current = next)) } ?: request
    }

    /**
     * "Add to project" worked: the project's editor takes the video's place, at its piece, unless that one was closed meanwhile.
     * [adding]: it was made only to add more, so it asks right away what comes next, and [backToVideo] can undo it.
     */
    fun addedToProject(folder: String, adding: Boolean = false) {
        val video = _filmchenEditor.value?.video ?: return
        afterPhotos { _filmchenEditor.value = EditorRequest(folder, video.source.uri, adding = adding, madeFrom = video.takeIf { adding }) }
    }

    /** The open project is gone again: back to the video it was made from, else to the gallery. */
    fun backToVideo() {
        val video = _filmchenEditor.value?.madeFrom ?: return closeFilmchenEditor()
        _filmchenEditor.value = EditorRequest("", video = video)
    }

    /**
     * The video is saved as [uri]: its editor closes and the gallery shows the new file. [replaced]: the original is
     * gone, so the thumbnail looks for the newest capture again.
     */
    fun videoSaved(uri: String, replaced: Boolean) {
        if (_filmchenEditor.value?.video != null) {
            _filmchenEditor.value = null
            _gallery.update { (it ?: GalleryRequest(null)).copy(show = uri) }
        }
        if (replaced) {
            local.update { it.copy(lastSaved = null) }
            findLastSaved()
        }
    }

    fun galleryShown() = _gallery.update { it?.copy(show = null) }

    fun closeGallery() {
        _gallery.value = null
        findLastSaved()
    }

    /** Back to the camera from the gallery and the editor, e.g. to continue filming. */
    fun backToCamera() {
        _filmchenEditor.value = null
        closeGallery()
    }

    /** [at]: the clip to begin at. */
    fun openFilmchenEditor(folder: String, at: String? = null) = afterPhotos { _filmchenEditor.value = EditorRequest(folder, at) }

    /** Back leads to the gallery: as it was left, or to all captures if the editor was opened from the camera. */
    fun closeFilmchenEditor() {
        if (_gallery.value == null) _gallery.value = GalleryRequest(null)
        _filmchenEditor.value = null
    }

    /** The „?“ in the band over the viewfinder; only where it shows ([CameraScreenState.showHelp]). */
    fun openHelp() {
        if (currentScreenState().showHelp) afterPhotos { _helpOpen.value = true }
    }

    private var leaving: Job? = null

    /**
     * Runs [leave], which takes the viewfinder away: at once, or once the photos on their way are saved, because
     * closing the camera drops them. The last tap wins; a result that never comes holds it only [PHOTO_WAIT_MS].
     */
    internal fun afterPhotos(leave: () -> Unit) {
        leaving?.cancel()
        if (engine.state.value.photosInProgress == 0) return leave()
        leaving = viewModelScope.launch {
            withTimeoutOrNull(PHOTO_WAIT_MS) { engine.state.first { it.photosInProgress == 0 } }
            leave()
        }
    }

    fun closeHelp() {
        _helpOpen.value = false
    }

    /**
     * The screen state right now. [uiState] follows a frame later; the agent control (#151) checks a second step
     * right after the first.
     */
    fun currentScreenState(): CameraScreenState = buildScreenState(engine.state.value, engine.capabilities.value, local.value)

    /**
     * The camera's own state right now: the agent control (#151) reports a refused command by its `rejectionSeq`, and
     * binding, camera error and last refusal in `status` (#188).
     */
    fun cameraState(): CameraUiState = engine.state.value

    private fun currentSettings(): StoredSettings {
        val camera = engine.state.value
        val ui = local.value
        return StoredSettings(camera.settings, ui.timerSeconds, ui.grid, camera.exposureEv, camera.warmth)
    }

    private fun saveCurrentSettings() {
        val next = currentSettings()
        if (next == lastSavedSettings) return
        settingsStore.save(next)
        lastSavedSettings = next
    }

    /** Read the live values even if the settings collector is still queued when the scope is cancelled. */
    fun flushPendingSettings() {
        settingsSaveJob?.cancel()
        settingsSaveJob = null
        saveCurrentSettings()
    }

    override fun onCleared() {
        flushPendingSettings()
        onRelease()
    }
}

/**
 * The editor of the Filmchen [folder] is open, first at the clip [at]; [adding]: with the choice of what to add. With
 * [video] it edits that single gallery video instead ([folder] is empty then). [madeFrom]: the video the project was just
 * made from to add more, back leads there as long as nothing was.
 */
data class EditorRequest(
    val folder: String,
    val at: String? = null,
    val video: VideoDraft? = null,
    val adding: Boolean = false,
    val madeFrom: VideoDraft? = null,
)

/**
 * The gallery is open, first at the capture [start]; null = at the overview. [filmchenTab]: its tab with the Filmchen.
 * [show]: a video just saved, which it turns to once.
 */
data class GalleryRequest(val start: String?, val filmchenTab: Boolean = false, val show: String? = null, val scansTab: Boolean = false)

/** A photo is usually saved within a second; past this the tap has long been forgotten. */
private const val GALLERY_WAIT_MS = 5_000L
