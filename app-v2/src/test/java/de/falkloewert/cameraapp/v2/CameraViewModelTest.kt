package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import android.content.SharedPreferences
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraEngine
import de.falkloewert.cameraapp.core.camera.CameraError
import de.falkloewert.cameraapp.core.camera.CameraErrorCode
import de.falkloewert.cameraapp.core.camera.CameraEvent
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.media.gallery.CaptureSource
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraViewModelTest {

    private val engine = FakeCameraEngine()
    private val scheduler = TestCoroutineScheduler()
    private var now = 10_000L
    private var releases = 0
    private lateinit var vm: CameraViewModel

    private val state get() = vm.uiState.value
    private val allowed = PermissionCheck(granted = true, showRationale = false)
    private fun denied(rationale: Boolean) = PermissionCheck(granted = false, showRationale = rationale)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        vm = newViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel() = CameraViewModel(engine, clock = { now }, onRelease = { releases++ })

    /** Permissions granted and the preview bound, the state of a normal session. */
    private fun startSession() {
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)
        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
    }

    private object NoLifecycle : LifecycleOwner {
        override val lifecycle: Lifecycle get() = throw UnsupportedOperationException("not used in JVM tests")
    }

    @Test
    fun leavingTheViewfinderWaitsForThePhotoOnItsWay() {
        startSession()
        engine.holdPhotos = true
        engine.dispatch(CameraAction.CapturePhoto)

        vm.openFilmchenEditor("2026-12-07")
        vm.openHelp()

        // Closing the camera now would drop the photo.
        assertNull(vm.filmchenEditor.value)
        assertFalse(vm.helpOpen.value)

        engine.finishPhoto()

        // The last tap wins.
        assertTrue(vm.helpOpen.value)
        assertNull(vm.filmchenEditor.value)
    }

    @Test
    fun aPhotoThatNeverAnswersDoesNotLockTheViewfinder() {
        startSession()
        engine.holdPhotos = true
        engine.dispatch(CameraAction.CapturePhoto)

        vm.openFilmchenEditor("2026-12-07")
        scheduler.advanceTimeBy(PHOTO_WAIT_MS + 1)
        scheduler.runCurrent()

        assertNotNull(vm.filmchenEditor.value)
    }

    // Start and lifecycle

    @Test
    fun startsUnknownAndNotShootable() {
        assertEquals(CameraAccess.UNKNOWN, state.access)
        assertEquals(CaptureMode.PHOTO, state.mode)
        assertFalse(state.shutterEnabled)
        assertNull(state.message)
        assertNull(state.lastSaved)
    }

    @Test
    fun bindingMakesTheShutterAvailable() {
        startSession()

        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
        assertTrue(state.shutterEnabled)
        assertEquals(CameraAccess.GRANTED, state.access)
    }

    @Test
    fun unbindReleasesTheCameraButNotTheEngine() {
        startSession()
        vm.unbind()

        assertEquals(CameraAction.UnbindPreview, engine.actions.last())
        assertEquals(0, releases)
    }

    @Test
    fun clearingTheViewModelReleasesTheEngineOnce() {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = newViewModel() as T
        }
        ViewModelProvider(store, factory)[CameraViewModel::class.java]

        store.clear()
        store.clear()

        assertEquals(1, releases)
    }

    /** A tap while the camera binds is not lost (#283): it opens once bound, a later mode replaces it. */
    @Test
    fun guidedModeTappedDuringABindOpensOnceBound() {
        val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
        fun binding() = FakeCameraEngine(
            caps.copy(cameras = caps.cameras.map { it.copy(shortTangent = .5) }),
            CameraUiState(binding = BindingStatus.BINDING),
        )
        val camera = binding()
        vm = CameraViewModel(camera, hasRotationVector = true)
        vm.selectBarMode(ScreenMode.PANORAMA)
        assertNull(vm.guided.value)
        // The mode bar already marks it (#328), nothing else does.
        assertEquals(ScreenMode.PANORAMA, state.barMode)
        assertEquals(ScreenMode.PHOTO, state.screenMode)
        // Any accepted action lets the fake finish the bind.
        camera.dispatch(CameraAction.SetTargetRotation(1))
        assertEquals(ScreenMode.PANORAMA, vm.guided.value)
        assertEquals(ScreenMode.PHOTO, state.barMode)

        vm = CameraViewModel(binding(), hasRotationVector = true)
        vm.selectBarMode(ScreenMode.PANORAMA)
        vm.selectBarMode(ScreenMode.VIDEO)
        assertNull(vm.guided.value)
        assertEquals(ScreenMode.VIDEO, state.barMode)

        // Dual has no series: the wish must not leave the bar without a marked mode.
        vm = CameraViewModel(binding(), hasRotationVector = true)
        vm.selectBarMode(ScreenMode.PANORAMA)
        vm.setDual(true)
        assertTrue(state.barMode in state.worldModes || state.barMode.dual)
    }

    @Test
    fun guidedSelectionSurvivesPreviewDetachmentAndRestoresStandardControls() {
        val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
        val camera = FakeCameraEngine(caps.copy(cameras = caps.cameras.map { it.copy(shortTangent = .5) }))
        vm = CameraViewModel(camera, hasRotationVector = true)
        startSession()
        vm.setTimer(3)
        vm.onShutter()
        vm.selectBarMode(ScreenMode.PANORAMA)
        assertNull(vm.guided.value)
        vm.onShutter()
        vm.selectBarMode(ScreenMode.PANORAMA)
        vm.unbind()
        assertEquals(ScreenMode.PANORAMA, vm.guided.value)
        vm.selectBarMode(ScreenMode.SPHERE)
        assertEquals(ScreenMode.SPHERE, vm.guided.value)
        // Only the choice in the sheet is remembered, the entry of the bar opens it again (#335).
        vm.chooseGuided(ScreenMode.SPHERE)
        assertEquals(ScreenMode.SPHERE, vm.guided.value)
        assertEquals(ScreenMode.SPHERE, state.modeOfBarItem(ScreenMode.PANORAMA.modeBarId()))
        val later = System.currentTimeMillis() + 60_000
        vm.panoramaSaved("content://test/1", later)
        assertEquals("content://test/1", state.lastSaved?.uri)
        // Taken earlier, stitched later: the newer one stays in front.
        vm.panoramaSaved("content://test/0", later - 1)
        assertEquals("content://test/1", state.lastSaved?.uri)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertNull(vm.guided.value)
        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
        assertEquals(ScreenMode.VIDEO, state.screenMode)
        assertEquals(3, state.rail.timer)
    }

    @Test fun scanHandsOffOnlyAfterPendingPhotosAndRestoresPhotoSettings() {
        startSession()
        vm.onScanAvailable(true)
        engine.holdPhotos = true
        vm.onShutter()
        vm.selectBarMode(ScreenMode.SCAN)
        assertNull(vm.guided.value)
        engine.finishPhoto()
        vm.setTimer(3)
        vm.selectBarMode(ScreenMode.SCAN)
        vm.unbind()
        assertEquals(ScreenMode.SCAN, vm.guided.value)
        vm.onShutter()
        assertNull(state.countdown)
        vm.openScans()
        assertTrue(vm.gallery.value!!.scansTab)
        vm.showFilmchenTab(true)
        assertFalse(vm.gallery.value!!.scansTab)
        vm.closeGallery()
        vm.selectBarMode(ScreenMode.PHOTO)
        startSession()
        assertNull(vm.guided.value)
        assertEquals(ScreenMode.PHOTO, state.screenMode)
        assertEquals(3, state.rail.timer)
    }

    // Modes and lens

    @Test
    fun modeSwitchReachesTheEngineAndTheShutterFollows() {
        startSession()

        vm.selectMode(ScreenMode.VIDEO)
        assertEquals(CaptureMode.VIDEO, state.mode)
        assertEquals(ShutterButtonState.VideoIdle, state.shutter)

        vm.selectMode(ScreenMode.SLOW_MOTION)
        assertEquals(CaptureMode.SLOW_MOTION, state.mode)

        vm.selectMode(ScreenMode.PHOTO)
        assertEquals(ShutterButtonState.PhotoIdle, state.shutter)
    }

    @Test
    fun slowMotionIsMissingOnTheFrontCameraAndAFallbackToVideoHappens() {
        startSession()
        vm.selectMode(ScreenMode.SLOW_MOTION)

        vm.switchLens()

        assertEquals(LensFacing.FRONT, engine.state.value.lens)
        assertEquals(CaptureMode.VIDEO, state.mode)
        assertFalse(ScreenMode.SLOW_MOTION in state.modes)
    }

    @Test
    fun lensSwitchTogglesBetweenBackAndFront() {
        startSession()

        vm.switchLens()
        vm.switchLens()

        val lenses = engine.actions.filterIsInstance<CameraAction.SelectLens>().map { it.facing }
        assertEquals(listOf(LensFacing.FRONT, LensFacing.BACK), lenses)
    }

    @Test
    fun doubleTapOnTheViewfinderSwitchesTheLens() {
        startSession()

        vm.onViewfinderDoubleTap()
        assertEquals(LensFacing.FRONT, engine.state.value.lens)

        vm.onViewfinderDoubleTap()
        assertEquals(LensFacing.BACK, engine.state.value.lens)
    }

    @Test
    fun doubleTapDoesNothingWhileSlowMotionRecordingAndShowsNoMessage() {
        startSession()
        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.onShutter()

        vm.onViewfinderDoubleTap()

        assertEquals(LensFacing.BACK, engine.state.value.lens)
        assertTrue(engine.actions.none { it is CameraAction.SelectLens })
        assertNull(state.message)
    }

    // Focus

    @Test
    fun tapFocusReachesTheEngineOnlyWhenBound() {
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
        assertFalse(state.canFocus)

        startSession()
        assertTrue(state.canFocus)
        vm.focusAt(point)

        assertEquals(CameraAction.FocusAt(point), engine.actions.last())
        assertNull(state.message)
    }

    @Test
    fun focusOnADeadViewfinderIsSilent() {
        startSession()
        engine.simulateCameraUnavailable(CameraErrorCode.CAMERA_IN_USE)

        assertFalse(state.canFocus)
        vm.focusAt(SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f))

        assertNull(state.message)
    }

    // Viewfinder shape

    @Test
    fun viewfinderIsPortraitThreeByFourInPhotoAndNineBySixteenInVideo() {
        startSession()
        assertEquals(3f / 4f, state.viewfinderAspect, 0f)

        vm.selectMode(ScreenMode.VIDEO)
        assertEquals(9f / 16f, state.viewfinderAspect, 0f)

        vm.selectMode(ScreenMode.SLOW_MOTION)
        assertEquals(9f / 16f, state.viewfinderAspect, 0f)
    }

    // Shutter feedback

    @Test
    fun photoShutterQueuesOneCueUntilItIsHandled() {
        startSession()
        assertNull(state.cue)

        vm.onShutter()

        val cue = state.cue!!
        assertEquals(ShutterTrigger.PHOTO, cue.trigger)
        vm.onCueHandled(cue.id)
        assertNull(state.cue)
    }

    @Test
    fun staleAckKeepsANewerCue() {
        startSession()
        vm.onShutter()
        val first = state.cue!!
        vm.onShutter()

        vm.onCueHandled(first.id)

        assertNotEquals(first.id, state.cue!!.id)
        assertEquals(ShutterTrigger.PHOTO, state.cue!!.trigger)
    }

    @Test
    fun recordingGivesAStartCueAndAStopCueWhenTheClipIsClosed() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)

        vm.onShutter()
        assertEquals(ShutterTrigger.RECORDING_START, state.cue!!.trigger)
        vm.onCueHandled(state.cue!!.id)

        vm.onShutter()
        assertEquals(ShutterTrigger.RECORDING_STOP, state.cue!!.trigger)
    }

    @Test
    fun rejectedShutterGivesNoCue() {
        // Not bound yet: the engine rejects the capture.
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)
        vm.onShutter()
        assertNull(state.cue)
    }

    @Test
    fun cueFromBeforeTheViewModelWasCreatedIsNotReplayed() {
        engine.dispatch(CameraAction.BindPreview(Preview.SurfaceProvider { }, NoLifecycle))
        engine.dispatch(CameraAction.CapturePhoto)

        vm = newViewModel()

        assertNull(state.cue)
    }

    // Shutter

    @Test
    fun photoShutterSavesAndSetsTheThumbnailWithoutAMessage() {
        startSession()

        vm.onShutter()

        assertEquals(CameraAction.CapturePhoto, engine.actions.last())
        assertEquals(SavedMedia("content://fake/photo/1", CaptureMode.PHOTO), state.lastSaved)
        assertNull(state.message)
    }

    /** A night capture that stays pending until it is canceled; a cancel rebinds the night session. */
    private class NightCaptureEngine : CameraEngine {
        private val _capabilities = MutableStateFlow(FakeCameraEngine.DEFAULT_CAPABILITIES)
        private val _state = MutableStateFlow(
            CameraUiState(
                binding = BindingStatus.BOUND,
                mode = CaptureMode.PHOTO,
                nightMode = true,
                boundNight = true,
                zoomRange = ZoomRange(0.5f, 30f),
            ),
        )
        override val capabilities: StateFlow<CameraCapabilities> = _capabilities
        override val state: StateFlow<CameraUiState> = _state
        val actions = mutableListOf<CameraAction>()

        override fun dispatch(action: CameraAction) {
            actions += action
            val reduction = CameraStateReducer.reduce(_state.value, action, _capabilities.value)
            _state.value = reduction.state
            if (reduction.accepted && action == CameraAction.CancelNight) {
                _state.value = CameraStateReducer.reduce(
                    _state.value,
                    CameraEvent.Bound(ZoomRange(0.5f, 30f), night = true),
                )
            }
        }
    }

    @Test
    fun nightPhotoCancelsAfterAShortLockAndSavesNothing() {
        val nightEngine = NightCaptureEngine()
        val model = CameraViewModel(nightEngine, clock = { now })
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)

        model.onShutter()
        assertTrue(nightEngine.state.value.nightCaptureRunning)
        assertTrue(model.uiState.value.holdStill)
        assertEquals(ShutterButtonState.PhotoIdle, model.uiState.value.shutter)
        assertTrue(model.uiState.value.shutterEnabled)

        // A quick second tap right after the press is swallowed, not a cancel.
        model.onShutter()
        assertTrue(nightEngine.state.value.nightCaptureRunning)
        assertTrue(nightEngine.actions.none { it == CameraAction.CancelNight })

        now += NIGHT_CANCEL_LOCK_MS
        model.onShutter()
        assertFalse(nightEngine.state.value.nightCaptureRunning)
        assertFalse(model.uiState.value.holdStill)
        assertTrue(nightEngine.actions.contains(CameraAction.CancelNight))
        assertNull(model.uiState.value.lastSaved)
        assertNull(model.uiState.value.message)
    }

    // Self-timer (#159, #180)

    /** Lets [seconds] of the countdown pass; the last tick ends exactly at the end, so the current tasks run too. */
    private fun waitFor(seconds: Int) {
        scheduler.advanceTimeBy(seconds * 1000L)
        scheduler.runCurrent()
    }

    @Test
    fun timerDelaysTheStartOfARecordingInEveryVideoMode() {
        startSession()
        vm.setTimer(3)
        for (mode in listOf(ScreenMode.VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE)) {
            val starts = engine.actions.count { it == CameraAction.StartRecording }
            vm.selectMode(mode)
            assertEquals("$mode", mode.capture, engine.state.value.mode)

            vm.onShutter()
            assertEquals("$mode", 3, state.countdown)
            assertFalse("$mode", state.isRecording)
            assertEquals("$mode", starts, engine.actions.count { it == CameraAction.StartRecording })

            waitFor(2)
            assertEquals("$mode", 1, state.countdown)
            assertFalse("$mode", state.isRecording)

            waitFor(1)
            assertTrue("$mode", state.isRecording)
            assertNull("$mode", state.countdown)
            assertEquals("$mode", starts + 1, engine.actions.count { it == CameraAction.StartRecording })

            // Stopping is never delayed, so the next mode starts from rest.
            vm.onShutter()
            assertFalse("$mode", state.isRecording)
        }
    }

    @Test
    fun theShutterCancelsTheVideoCountdownWithoutRecording() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.setTimer(5)
        vm.onShutter()
        waitFor(2)

        vm.onShutter()
        waitFor(10)

        assertNull(state.countdown)
        assertFalse(state.isRecording)
        assertTrue(engine.actions.none { it == CameraAction.StartRecording })
    }

    @Test
    fun aRunningRecordingStopsAtOnceWhateverTheTimerSays() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        assertTrue(state.isRecording)
        vm.setTimer(10)

        vm.onShutter()

        assertNull(state.countdown)
        assertFalse(state.isRecording)
        assertEquals(CameraAction.StopRecording, engine.actions.last())
    }

    @Test
    fun lensOrModeChangeAndLeavingTheAppCancelTheVideoCountdown() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.setTimer(3)

        vm.onShutter()
        vm.switchLens()
        assertNull(state.countdown)
        // Slow motion has no front camera: back first.
        vm.switchLens()

        vm.onShutter()
        assertEquals(3, state.countdown)
        vm.selectMode(ScreenMode.SLOW_MOTION)
        assertNull(state.countdown)

        vm.onShutter()
        vm.cancelCountdown()
        assertNull(state.countdown)

        waitFor(10)
        assertTrue(engine.actions.none { it == CameraAction.StartRecording })
    }

    @Test
    fun timerStillTakesThePhotoNotARecording() {
        startSession()
        vm.setTimer(3)

        vm.onShutter()
        assertEquals(3, state.countdown)
        assertTrue(engine.actions.none { it == CameraAction.CapturePhoto })

        waitFor(3)
        assertEquals(CameraAction.CapturePhoto, engine.actions.last())
        assertTrue(engine.actions.none { it == CameraAction.StartRecording })
        assertNull(state.countdown)
    }

    @Test
    fun videoShutterStartsAndStopsWithTheRunningTimeNoted() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)

        vm.onShutter()
        assertTrue(state.isRecording)
        assertEquals(ShutterButtonState.VideoRecording, state.shutter)
        assertEquals(10_000L, state.recordingStartedAt)
        assertTrue(state.canSwitchLens)

        // Double tap switches the lens mid-clip; the timer runs on.
        vm.onViewfinderDoubleTap()
        assertEquals(CameraAction.SelectLens(LensFacing.FRONT), engine.actions.last())
        assertTrue(state.isRecording)
        assertEquals(10_000L, state.recordingStartedAt)

        now = 14_500L
        vm.onShutter()
        assertEquals(CameraAction.StopRecording, engine.actions.last())
        assertFalse(state.isRecording)
        assertNull(state.recordingStartedAt)
        assertEquals(SavedMedia("content://fake/video/1", CaptureMode.VIDEO), state.lastSaved)
        assertNull(state.message)
    }

    @Test
    fun pauseTakesTheThumbnailPlaceAndTheTimerCountsRecordedTimeOnly() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        assertFalse(state.showPause)

        vm.onShutter()
        assertTrue(state.showPause)
        assertFalse(state.isPaused)

        now = 13_000L
        vm.onPauseResume()
        assertEquals(CameraAction.PauseRecording, engine.actions.last())
        assertTrue(state.isPaused)
        // The timer stands at 3 s while paused.
        assertEquals(13_000L, state.recordingStoppedAt)

        now = 20_000L
        vm.onPauseResume()
        assertEquals(CameraAction.ResumeRecording, engine.actions.last())
        assertFalse(state.isPaused)
        assertNull(state.recordingStoppedAt)
        // 7 s of pause moved the start, so the timer goes on from 3 s.
        assertEquals(17_000L, state.recordingStartedAt)

        vm.onShutter()
        assertFalse(state.showPause)
        assertFalse(state.isPaused)
    }

    @Test
    fun thePauseTimerDelaysOneResumeAndIsOffAgainAfterwards() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        // Only a paused recording offers it.
        vm.setPauseTimer(3)
        assertNull(state.rail.pauseTimer)
        vm.onPauseResume()
        assertEquals(0, state.rail.pauseTimer)

        vm.setPauseTimer(3)
        assertEquals(3, state.rail.pauseTimer)
        vm.onPauseResume()
        assertEquals(3, state.countdown)
        assertTrue(state.isPaused)
        assertNull(state.rail.pauseTimer)
        // What recording took away stays away, nothing comes back dimmed.
        assertFalse(state.dimmed)
        assertEquals(CameraAction.PauseRecording, engine.actions.last())

        waitFor(3)
        assertNull(state.countdown)
        assertFalse(state.isPaused)
        assertTrue(state.isRecording)
        assertEquals(CameraAction.ResumeRecording, engine.actions.last())

        // The next pause starts without it, the self-timer is untouched.
        vm.onPauseResume()
        assertEquals(0, state.rail.pauseTimer)
        vm.onPauseResume()
        assertFalse(state.isPaused)
    }

    @Test
    fun aPhotoWhileFilmingLeavesTheClipTheTimerAndAResumeCountdownRunning() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.setTimer(3)
        vm.onShutter()
        waitFor(3)
        assertTrue(state.isRecording)
        val startedAt = state.recordingStartedAt
        assertEquals(true, state.videoPhoto)

        // #195: no self-timer for it, the clip and its clock go on, the photo is saved like any photo.
        vm.onVideoPhoto()
        assertNull(state.countdown)
        assertTrue(state.isRecording)
        assertEquals(startedAt, state.recordingStartedAt)
        assertEquals(CaptureMode.PHOTO, state.lastSaved?.mode)
        assertEquals(ShutterTrigger.VIDEO_PHOTO, state.cue?.trigger)

        // Paused too; a countdown to resume (#197) keeps running, unlike a tap on the shutter.
        vm.onPauseResume()
        vm.setPauseTimer(5)
        vm.onPauseResume()
        assertEquals(5, state.countdown)
        val saved = state.lastSaved
        vm.onVideoPhoto()
        assertEquals(5, state.countdown)
        assertTrue(state.isPaused)
        assertNotEquals(saved, state.lastSaved)

        vm.onShutter()
        vm.onShutter()
        assertFalse(state.isRecording)
        assertEquals(CaptureMode.VIDEO, state.lastSaved?.mode)
        assertNull(state.videoPhoto)
    }

    @Test
    fun crossOrPauseButtonCancelTheResumeCountdownAndStoppingTurnsThePauseTimerOff() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        vm.onPauseResume()
        vm.setPauseTimer(5)

        vm.onPauseResume()
        waitFor(2)
        vm.onShutter()
        waitFor(10)
        assertNull(state.countdown)
        assertTrue(state.isRecording)
        assertTrue(state.isPaused)
        assertEquals(5, state.rail.pauseTimer)

        vm.onPauseResume()
        waitFor(1)
        vm.onPauseResume()
        waitFor(10)
        assertNull(state.countdown)
        assertTrue(state.isPaused)
        assertFalse(engine.actions.contains(CameraAction.ResumeRecording))

        vm.onShutter()
        assertFalse(state.isRecording)
        vm.onShutter()
        vm.onPauseResume()
        assertEquals(0, state.rail.pauseTimer)
    }

    @Test
    fun slowMotionShowsNoPause() {
        startSession()
        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.onShutter()
        assertTrue(state.isRecording)
        assertFalse(state.showPause)
    }

    /** Lets the virtual clock and the ViewModel's own go on together. */
    private fun pass(ms: Long) {
        now += ms
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    @Test
    fun aTimeLapseStopsAtItsLimitAndAPauseDoesNotCount() {
        startSession()
        vm.selectMode(ScreenMode.TIME_LAPSE)
        vm.setTimeLapse(LapseDial.CLIP, 5_000) // 25 s at 5x
        assertEquals(25_000L, state.speedPill?.stopsAfterMs)
        vm.onShutter()
        assertTrue(state.showPause)
        pass(10_000)
        vm.onPauseResume()
        assertTrue(state.isPaused)
        pass(60_000)
        assertTrue(state.isRecording)
        vm.onPauseResume()
        pass(14_900)
        assertTrue(state.isRecording)
        // Fixed while it records, like the speed.
        vm.setTimeLapse(LapseDial.CLIP, null)
        vm.setTimeLapse(LapseDial.SPEED, null)
        assertEquals(TimeLapseLimit.Clip(5_000), state.timeLapseLimit)

        // Half a second more: the clip starts a little after the clock.
        pass(600)
        assertFalse(state.isRecording)
        assertEquals(CameraAction.StopRecording, engine.actions.last())
        assertEquals(CaptureMode.TIME_LAPSE, state.lastSaved?.mode)
        // The next one ends the same way, a video does not.
        vm.onShutter()
        pass(25_500)
        assertFalse(state.isRecording)
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        pass(60_000)
        assertTrue(state.isRecording)
    }

    @Test
    fun withTwoGivenTimesTheEngineGetsTheSpeedAndTheRecordingItsEnd() {
        startSession()
        vm.selectMode(ScreenMode.TIME_LAPSE)
        vm.setTimeLapse(LapseDial.SPEED, null)
        vm.setTimeLapse(LapseDial.RECORDING, 60_000)
        vm.setTimeLapse(LapseDial.CLIP, 25_000)
        assertEquals(2.4, engine.state.value.timeLapseFactor, 0.0)
        assertEquals(60_000L, state.speedPill?.stopsAfterMs)
        vm.onShutter()
        pass(59_900)
        assertTrue(state.isRecording)
        pass(600)
        assertFalse(state.isRecording)
    }

    @Test
    fun withoutALimitAndAfterAnEarlyStopNothingStopsLater() {
        startSession()
        vm.selectMode(ScreenMode.TIME_LAPSE)
        vm.setTimeLapse(LapseDial.RECORDING, 60_000)
        vm.onShutter()
        pass(30_000)
        vm.onShutter()
        vm.setTimeLapse(LapseDial.RECORDING, null)
        vm.onShutter()
        pass(3_600_000)
        assertTrue(state.isRecording)
    }

    @Test
    fun slowMotionShutterRecordsLikeVideo() {
        startSession()
        vm.selectMode(ScreenMode.SLOW_MOTION)

        vm.onShutter()
        vm.onShutter()

        assertEquals(SavedMedia("content://fake/video/1", CaptureMode.SLOW_MOTION), state.lastSaved)
    }

    @Test
    fun recordingEndedByTheLifecycleKeepsTheClipAndSaysSo() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()

        engine.simulateLifecycleStop()

        assertFalse(state.isRecording)
        assertEquals(MessageKind.RECORDING_INTERRUPTED, state.message?.kind)
        assertEquals(CaptureMode.VIDEO, state.lastSaved?.mode)
    }

    // Feedback

    @Test
    fun failedPhotoShowsAMessageAndKeepsTheOldThumbnail() {
        startSession()
        vm.onShutter()
        engine.nextFailure = CameraError(CameraErrorCode.CAPTURE_FAILED, "disk full")

        vm.onShutter()

        assertEquals(MessageKind.PHOTO_FAILED, state.message?.kind)
        assertEquals("content://fake/photo/1", state.lastSaved?.uri)
    }

    @Test
    fun failedRecordingShowsAMessage() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        engine.nextFailure = CameraError(CameraErrorCode.RECORDING_FAILED)

        vm.onShutter()

        assertEquals(MessageKind.RECORDING_FAILED, state.message?.kind)
        assertNull(state.lastSaved)
    }

    @Test
    fun rejectedActionsBecomeMessages() {
        startSession()
        vm.switchLens()

        // Slow motion is unsupported on the front lens: the engine rejects, the user is told.
        vm.selectMode(ScreenMode.SLOW_MOTION)

        assertEquals(MessageKind.UNSUPPORTED, state.message?.kind)
        assertEquals(CaptureMode.PHOTO, state.mode)
    }

    @Test
    fun shutterBeforeTheCameraIsBoundIsRejectedWithAMessage() {
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)

        vm.onShutter()

        assertEquals(MessageKind.NOT_READY, state.message?.kind)
        assertNull(state.lastSaved)
    }

    @Test
    fun repeatedIdenticalRejectionsStayDistinctMessages() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()
        vm.selectMode(ScreenMode.PHOTO)
        val first = state.message
        vm.selectMode(ScreenMode.PHOTO)
        val second = state.message

        assertEquals(MessageKind.NOT_READY, first?.kind)
        assertEquals(MessageKind.NOT_READY, second?.kind)
        assertNotEquals(first?.id, second?.id)
    }

    @Test
    fun shownMessageIsClearedButANewerOneSurvivesAStaleAck() {
        startSession()
        vm.onShutter()
        engine.nextFailure = CameraError(CameraErrorCode.CAPTURE_FAILED)
        vm.onShutter()
        val old = checkNotNull(state.message)
        engine.nextFailure = CameraError(CameraErrorCode.CAPTURE_FAILED)
        vm.onShutter()
        val newer = checkNotNull(state.message)

        vm.onMessageShown(old.id)
        assertEquals(newer, state.message)

        vm.onMessageShown(newer.id)
        assertNull(state.message)
    }

    @Test
    fun failedBindShowsTheNoticeWithoutASnackbarAndRetryRecovers() {
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)
        engine.nextFailure = CameraError(CameraErrorCode.BIND_FAILED, "boom")

        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
        assertEquals(ViewfinderNotice.BIND_FAILED, state.notice)
        assertNull(state.message)
        assertFalse(state.shutterEnabled)

        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
        assertNull(state.notice)
        assertTrue(state.shutterEnabled)
    }

    @Test
    fun cameraInUseIsShownAsNoticeAndClearsWhenTheCameraRecovers() {
        startSession()

        engine.simulateCameraUnavailable(CameraErrorCode.CAMERA_IN_USE)
        assertEquals(ViewfinderNotice.CAMERA_IN_USE, state.notice)
        assertFalse(state.shutterEnabled)
        assertNull(state.message)

        engine.simulateCameraRecovered()
        assertNull(state.notice)
        assertTrue(state.shutterEnabled)
    }

    @Test
    fun missingThumbnailMediumDropsTheLastCapture() {
        startSession()
        vm.onShutter()

        vm.onThumbnailMissing("content://fake/photo/1")

        assertNull(state.lastSaved)
    }

    @Test
    fun missingThumbnailOfAnOlderCaptureKeepsTheNewerOne() {
        startSession()
        vm.onShutter()
        vm.onShutter()

        vm.onThumbnailMissing("content://fake/photo/1")

        assertEquals("content://fake/photo/2", state.lastSaved?.uri)
    }

    // Gallery (#117)

    /** What lies in the media store, newest first; [answers] false = the query still runs. */
    private class FakeCaptures(var stored: List<Capture>, answers: Boolean = true) : CaptureSource {
        val answers = MutableStateFlow(answers)
        override val all get() = flowOf(stored)
        override suspend fun latest(): Capture? {
            answers.first { it }
            return stored.firstOrNull { it.uri !in inTrash }
        }

        private val inTrash = mutableSetOf<String>()
        override val trash get() = flowOf(stored.filter { it.uri in inTrash })
        override suspend fun delete(uris: List<String>) = uris
        var refuses = emptySet<String>()
        override suspend fun setTrashed(uris: List<String>, trashed: Boolean): List<String> {
            val moved = uris - refuses
            if (trashed) inTrash += moved else inTrash -= moved.toSet()
            return moved
        }
    }

    private fun stored(id: Int, photo: Boolean = true) = Capture("content://stored/$id", photo, takenMs = id * 1000L, durationMs = 0, name = "FK_$id")

    @Test
    fun theThumbnailFindsTheLastCaptureAtTheStartAndDoesNotFlyIn() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(stored(2, photo = false), stored(1))))

        assertEquals(SavedMedia("content://stored/2", CaptureMode.VIDEO, found = true), state.lastSaved)
        // A finished panorama of before stays behind it, a later one comes in front.
        vm.panoramaSaved("content://test/old", 1500)
        assertEquals("content://stored/2", state.lastSaved?.uri)
        vm.panoramaSaved("content://test/new", 2500)
        assertEquals("content://test/new", state.lastSaved?.uri)
    }

    @Test
    fun aPhotoTakenWhileTheLastCaptureIsLookedUpStays() {
        val captures = FakeCaptures(listOf(stored(1)), answers = false)
        vm = CameraViewModel(engine, captures = captures)
        startSession()
        vm.onShutter()

        captures.answers.value = true

        assertEquals(SavedMedia("content://fake/photo/1", CaptureMode.PHOTO), state.lastSaved)
    }

    @Test
    fun theNextCaptureTakesTheThumbnailOfADeletedOne() {
        val captures = FakeCaptures(listOf(stored(2), stored(1)))
        vm = CameraViewModel(engine, captures = captures)

        captures.stored = listOf(stored(1))
        vm.onThumbnailMissing("content://stored/2")
        assertEquals("content://stored/1", state.lastSaved?.uri)

        captures.stored = emptyList()
        vm.onThumbnailMissing("content://stored/1")
        assertNull(state.lastSaved)
    }

    @Test
    fun theThumbnailFollowsTheTrashAndTheUndo() = runTest {
        val captures = FakeCaptures(listOf(stored(3), stored(2), stored(1)))
        vm = CameraViewModel(engine, captures = captures)
        val newest = listOf("content://stored/3", "content://stored/2")

        assertEquals(newest, vm.setTrashed(newest, trashed = true))
        assertEquals("content://stored/1", state.lastSaved?.uri)

        assertEquals(newest, vm.setTrashed(newest, trashed = false))
        assertEquals("content://stored/3", state.lastSaved?.uri)

        // Only some of them went.
        captures.refuses = setOf("content://stored/2")
        assertEquals(newest.take(1), vm.setTrashed(newest, trashed = true))
        assertEquals("content://stored/2", state.lastSaved?.uri)

        captures.refuses += "content://stored/1"
        assertEquals(emptyList<String>(), vm.setTrashed(listOf("content://stored/1"), trashed = true))
        assertEquals("content://stored/2", state.lastSaved?.uri)
    }

    @Test
    fun theThumbnailOpensTheGalleryAtTheLastCaptureOrItsOverview() {
        val captures = FakeCaptures(emptyList())
        vm = CameraViewModel(engine, captures = captures)
        startSession()

        vm.openGallery()
        assertEquals(GalleryRequest(null), vm.gallery.value)
        vm.closeGallery()
        assertNull(vm.gallery.value)

        vm.onShutter()
        vm.openGallery()
        assertEquals(GalleryRequest("content://fake/photo/1"), vm.gallery.value)
    }

    @Test
    fun theEditorLeadsBackToTheGallery() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(stored(1))))
        startSession()

        vm.openFilmchenEditor("2026-12-25")
        vm.closeFilmchenEditor()
        assertNull(vm.filmchenEditor.value)
        assertEquals("from the camera to all captures", GalleryRequest(null), vm.gallery.value)
        vm.closeGallery()

        vm.openGallery()
        vm.showFilmchenTab(true)
        vm.openFilmchenEditor("2026-12-25")
        vm.closeFilmchenEditor()
        assertEquals(GalleryRequest("content://stored/1", filmchenTab = true), vm.gallery.value)

        vm.openFilmchenEditor("2026-12-25")
        vm.backToCamera()
        assertNull(vm.filmchenEditor.value)
        assertNull("continue filming", vm.gallery.value)
    }

    // One gallery video (#389).

    private fun galleryVideo(id: Int) = stored(id, photo = false)

    @Test
    fun theVideoEditorHoldsItsDraftAndClosesBackToTheGalleryAsItWas() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openGallery()
        val before = vm.gallery.value

        vm.openVideoEditor(galleryVideo(1))
        val draft = checkNotNull(vm.filmchenEditor.value?.video)
        assertEquals("content://stored/1", draft.current.clips.single().uri)
        assertEquals("", draft.current.folder)

        vm.updateDraft(FilmchenEdit.setMuted(draft.current, "p1", true))
        assertTrue(vm.filmchenEditor.value?.video?.current?.clips?.single()?.muted == true)
        assertEquals(draft.original, vm.filmchenEditor.value?.video?.original)

        vm.closeFilmchenEditor()
        assertNull(vm.filmchenEditor.value)
        assertEquals(before, vm.gallery.value)
    }

    @Test
    fun theRangeChosenInTheGalleryComesAlongAndIsNoChangeYet() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openVideoEditor(galleryVideo(1), SpeedRange(1_000, 3_000, 4.0))

        val draft = checkNotNull(vm.filmchenEditor.value?.video)
        assertEquals(SpeedRange(1_000, 3_000, 4.0), draft.current.clips.single().speedRange)
        assertEquals(draft.original, draft.current)
    }

    @Test
    fun aSavedVideoShowsInTheGalleryAndAReplacedOneLeavesTheThumbnail() {
        val captures = FakeCaptures(listOf(galleryVideo(1)))
        vm = CameraViewModel(engine, captures = captures)
        startSession()
        vm.openGallery()
        vm.openVideoEditor(galleryVideo(1))

        captures.stored = listOf(galleryVideo(2))
        vm.videoSaved("content://stored/2", replaced = true)

        assertNull(vm.filmchenEditor.value)
        assertEquals("content://stored/2", vm.gallery.value?.show)
        assertEquals("content://stored/2", state.lastSaved?.uri)
        vm.galleryShown()
        assertNull(vm.gallery.value?.show)
    }

    @Test
    fun anExportThatEndsWithoutTheVideoEditorLeavesTheGalleryAlone() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openFilmchenEditor("2026-12-25")

        vm.videoSaved("content://stored/2", replaced = false)
        vm.addedToProject("2026-12-07")

        assertEquals("2026-12-25", vm.filmchenEditor.value?.folder)
        assertNull(vm.gallery.value)
    }

    @Test
    fun addToProjectOpensThatProjectInPlaceOfTheVideo() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openVideoEditor(galleryVideo(1))

        vm.addedToProject("2026-12-07")

        assertEquals(EditorRequest("2026-12-07", "content://stored/1"), vm.filmchenEditor.value)
    }

    @Test
    fun aVideoMadeAProjectByThePlusAsksRightAwayWhatToAdd() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openVideoEditor(galleryVideo(1))

        vm.addedToProject("2026-12-07", adding = true)

        val made = vm.filmchenEditor.value!!
        assertEquals(EditorRequest("2026-12-07", "content://stored/1", adding = true, madeFrom = made.madeFrom), made)
    }

    @Test
    fun backFromAProjectJustMadeByThePlusLeadsToTheVideoWithItsCut() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(galleryVideo(1))))
        startSession()
        vm.openVideoEditor(galleryVideo(1))
        val draft = vm.filmchenEditor.value!!.video!!
        vm.updateDraft(draft.current.copy(format = "1:1"))

        vm.addedToProject("2026-12-07", adding = true)
        vm.backToVideo()
        assertEquals("1:1", vm.filmchenEditor.value!!.video!!.current.format)
        assertEquals(draft.original, vm.filmchenEditor.value!!.video!!.original)

        // Chosen in "Add to project" it is where the video should go: back leads to the gallery.
        vm.addedToProject("2026-12-07")
        vm.backToVideo()
        assertNull(vm.filmchenEditor.value)
        assertNotNull(vm.gallery.value)
    }

    @Test
    fun theGalleryWaitsForThePhotoBeingSaved() {
        val camera = PendingPhotos()
        vm = CameraViewModel(camera, captures = FakeCaptures(listOf(stored(1))))
        startSession()

        vm.onShutter()
        assertEquals(1, camera.state.value.photosInProgress)
        vm.openGallery()
        assertNull("leaving the camera now would lose the photo", vm.gallery.value)

        camera.save("content://fake/photo/9")
        assertEquals(GalleryRequest("content://fake/photo/9"), vm.gallery.value)
    }

    @Test
    fun theGalleryStaysAwayWhenThePhotoTakesTooLong() {
        val camera = PendingPhotos()
        vm = CameraViewModel(camera, captures = FakeCaptures(listOf(stored(1))))
        startSession()
        vm.onShutter()
        vm.openGallery()

        scheduler.advanceTimeBy(6_000)
        camera.save("content://fake/photo/9")

        assertNull(vm.gallery.value)
    }

    @Test
    fun noGalleryOverARecording() {
        vm = CameraViewModel(engine, captures = FakeCaptures(listOf(stored(1))))
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()

        vm.openGallery()

        assertNull(vm.gallery.value)
    }

    /** A photo stays in progress until [save]. */
    private class PendingPhotos : CameraEngine {
        private val _state = MutableStateFlow(CameraUiState())
        override val state: StateFlow<CameraUiState> = _state
        override val capabilities: StateFlow<CameraCapabilities> = MutableStateFlow(FakeCameraEngine.DEFAULT_CAPABILITIES)

        override fun dispatch(action: CameraAction) {
            _state.value = CameraStateReducer.reduce(_state.value, action, capabilities.value).state
            if (_state.value.binding == BindingStatus.BINDING) {
                _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Bound(ZoomRange.FIXED))
            }
        }

        fun save(uri: String) {
            _state.value = CameraStateReducer.reduce(_state.value, CameraEvent.Finished(CameraResult.Saved(uri, CaptureMode.PHOTO)))
        }
    }

    @Test
    fun recordingCanBeStoppedAfterTheCameraDiedUnderIt() {
        startSession()
        vm.selectMode(ScreenMode.VIDEO)
        vm.onShutter()

        engine.simulateCameraUnavailable(CameraErrorCode.CAMERA_IN_USE)
        assertTrue(state.shutterEnabled)

        vm.onShutter()
        assertEquals(CameraAction.StopRecording, engine.actions.last())
        assertFalse(state.isRecording)
        assertFalse(state.shutterEnabled)
    }

    // Permissions

    @Test
    fun firstCheckWithoutGrantAsksThenRetryThenSettings() {
        vm.onPermissionsChecked(denied(false), denied(false), afterRequest = false)
        assertEquals(CameraAccess.ASK, state.access)

        vm.onPermissionsChecked(denied(true), denied(true), afterRequest = true)
        assertEquals(CameraAccess.RETRY, state.access)

        vm.onPermissionsChecked(denied(false), denied(false), afterRequest = true)
        assertEquals(CameraAccess.SETTINGS, state.access)
    }

    @Test
    fun aPermanentDenialStaysAfterTheNextPlainCheck() {
        vm.onPermissionsChecked(denied(false), denied(false), afterRequest = true)

        // E.g. back from the settings screen without having changed anything.
        vm.onPermissionsChecked(denied(false), denied(false), afterRequest = false)

        assertEquals(CameraAccess.SETTINGS, state.access)
    }

    @Test
    fun grantingInTheSettingsOpensTheCamera() {
        vm.onPermissionsChecked(denied(false), denied(false), afterRequest = true)

        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)

        assertEquals(CameraAccess.GRANTED, state.access)
    }

    @Test
    fun microphoneIsOptional() {
        vm.onPermissionsChecked(allowed, denied(true), afterRequest = true)
        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
        vm.selectMode(ScreenMode.VIDEO)

        assertEquals(CameraAccess.GRANTED, state.access)
        assertEquals(CameraAccess.RETRY, state.micAccess)
        assertTrue(state.showMicHint)
        assertTrue(state.shutterEnabled)

        vm.onShutter()
        assertTrue(state.isRecording)
    }

    // Zoom and rotation

    @Test
    fun zoomChipSelectionAndPinchReachTheEngine() {
        startSession()

        vm.setZoom(2f)
        assertEquals(2f, engine.state.value.zoomRatio)
        assertEquals(2f, state.zoomChips.single { it.active }.ratio)

        // A pinch counts double; the exact value stands in the nearest stop.
        vm.pinchZoom(1.5f)
        assertEquals(4.5f, engine.state.value.zoomRatio)
        assertEquals(ZoomChip(5f, active = true, shown = 4.5f), state.zoomChips.single { it.active })
        assertEquals(4, state.zoomChips.size)
    }

    @Test
    fun aPinchThatComesToRestNearOneXSnapsToItOnlyWhenItEnds() {
        startSession()
        vm.setZoom(2f)
        vm.pinchZoom(0.7211f)
        assertEquals(1.04f, engine.state.value.zoomRatio, 0.001f)
        vm.endPinch()
        assertEquals(1f, engine.state.value.zoomRatio)

        // Leaving 1x slowly is not pulled back.
        vm.pinchZoom(1.03f)
        vm.endPinch()
        assertEquals(1.0609f, engine.state.value.zoomRatio, 0.001f)
        vm.endPinch()
        assertEquals(1.0609f, engine.state.value.zoomRatio, 0.001f)
    }

    @Test
    fun slowMotionOffersNoZoomBelowOneX() {
        startSession()
        vm.setZoom(0.5f)
        assertEquals(listOf(0.5f, 1f, 2f, 5f), state.zoomChips.map { it.ratio })

        vm.selectMode(ScreenMode.SLOW_MOTION)

        assertEquals(1f, engine.state.value.zoomRatio)
        assertEquals(listOf(1f, 2f, 5f), state.zoomChips.map { it.ratio })
        assertEquals(1f, state.zoomChips.single { it.active }.ratio)
        vm.pinchZoom(0.1f)
        assertEquals(1f, engine.state.value.zoomRatio)
        vm.pinchZoom(100f)
        assertEquals(30f, engine.state.value.zoomRatio)
    }

    @Test
    fun pinchBeyondTheRangeIsClampedByTheEngine() {
        startSession()

        vm.pinchZoom(100f)
        assertEquals(30f, engine.state.value.zoomRatio)

        vm.pinchZoom(0.0001f)
        assertEquals(0.5f, engine.state.value.zoomRatio)
    }

    @Test
    fun quarterTurnSetsTheTargetRotationAndTheGlyphAngle() {
        startSession()

        vm.onDeviceOrientation(90)

        assertEquals(Surface.ROTATION_270, engine.state.value.targetRotation)
        assertEquals(270f, state.glyphRotation)

        vm.onDeviceOrientation(0)
        assertEquals(Surface.ROTATION_0, engine.state.value.targetRotation)
        assertEquals(0f, state.glyphRotation)
    }

    @Test
    fun displayRotationShiftsTheGlyphsButNotTheCameraRotation() {
        startSession()

        vm.onDeviceOrientation(90)
        vm.onDisplayRotation(Surface.ROTATION_270)

        assertEquals(0f, state.glyphRotation)
        assertEquals(Surface.ROTATION_270, engine.state.value.targetRotation)
    }

    @Test
    fun jitterInsideTheHysteresisDoesNotReachTheCamera() {
        startSession()
        vm.onDeviceOrientation(90)
        val before = engine.actions.size

        vm.onDeviceOrientation(100)
        vm.onDeviceOrientation(75)
        vm.onDeviceOrientation(-1)

        assertEquals(before, engine.actions.size)
        assertEquals(270f, state.glyphRotation)
    }

    // Feature 10: brightness and warmth at the focus ring

    @Test
    fun slidersAppearOnlyWhereTheSessionOffersThem() {
        assertNull(state.exposure)
        assertNull(state.warmth)

        startSession()
        assertEquals(ExposureSlider(0, -12, 12), state.exposure)
        assertEquals(0f, state.warmth)

        vm.selectMode(ScreenMode.SLOW_MOTION)
        assertEquals(ExposureSlider(0, -12, 12), state.exposure)
        assertNull(state.warmth)

        vm.selectMode(ScreenMode.PHOTO)
        vm.switchLens()
        assertNull(state.warmth)
    }

    @Test
    fun sliderValuesLastAcrossTapsAndModesUntilReset() {
        startSession()
        vm.setExposure(4)
        vm.setWarmth(0.33f)
        assertEquals(4, state.exposure?.index)
        assertEquals(0.35f, state.warmth!!, 1e-6f)

        vm.focusAt(SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f))
        assertEquals(4, state.exposure?.index)
        assertEquals(0.35f, state.warmth!!, 1e-6f)
        assertNull(state.message)

        vm.selectMode(ScreenMode.VIDEO)
        assertEquals(4, state.exposure?.index)
        assertEquals(0.35f, state.warmth!!, 1e-6f)

        vm.resetAdjustments()
        assertEquals(0, state.exposure?.index)
        assertEquals(0f, state.warmth)
        assertNull(state.adjustmentBadge)
    }

    @Test
    fun badgeShowsOnlyWhatTheSessionTakes() {
        startSession()
        assertNull(state.adjustmentBadge)

        vm.setExposure(6)
        vm.setWarmth(0.5f)
        val badge = state.adjustmentBadge!!
        assertEquals(1f, badge.exposureEv!!, 1e-6f)
        assertEquals(0.5f, badge.warmth!!, 0f)

        // Slow motion takes no warm/cold: the wish stays, the badge shows brightness only.
        vm.selectMode(ScreenMode.SLOW_MOTION)
        assertEquals(1f, state.adjustmentBadge!!.exposureEv!!, 1e-6f)
        assertNull(state.adjustmentBadge!!.warmth)
        vm.selectMode(ScreenMode.PHOTO)
        assertEquals(0.5f, state.adjustmentBadge!!.warmth!!, 0f)
    }

    @Test
    fun brightnessAndWarmthComeBackAfterAnAppStart() {
        val restarted = FakeCameraEngine(initialState = CameraUiState(exposureEv = 0.5f, warmth = 0.25f))
        val model = CameraViewModel(restarted, clock = { now }, onRelease = { releases++ })
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)
        model.bind(Preview.SurfaceProvider { }, NoLifecycle)
        assertEquals(3, model.uiState.value.exposure?.index)
        assertEquals(0.25f, model.uiState.value.warmth!!, 0f)
        assertEquals(0.5f, model.uiState.value.adjustmentBadge!!.exposureEv!!, 1e-6f)
    }

    @Test
    fun brightnessAndWarmthAreSavedWithTheSettings() {
        val store = SettingsStore.InMemory()
        val model = CameraViewModel(engine, settingsStore = store, clock = { now }, onRelease = { releases++ })
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)
        model.bind(Preview.SurfaceProvider { }, NoLifecycle)
        model.setExposure(4)
        model.setWarmth(-0.5f)
        scheduler.advanceTimeBy(SETTINGS_SAVE_DEBOUNCE_MS)
        scheduler.runCurrent()
        assertEquals(4f / 6, store.load().exposureEv, 1e-6f)
        assertEquals(-0.5f, store.load().warmth, 0f)
        model.resetAdjustments()
        scheduler.advanceTimeBy(SETTINGS_SAVE_DEBOUNCE_MS)
        scheduler.runCurrent()
        assertEquals(0f, store.load().exposureEv, 0f)
        assertEquals(0f, store.load().warmth, 0f)
    }

    @Test
    fun startupLoadsSettingsOnceAndReusesProvidedInitialSettings() {
        var loads = 0
        val stored = StoredSettings(timerSeconds = 5, grid = true)
        val counting = object : SettingsStore {
            override fun load(): StoredSettings {
                loads++
                return stored
            }

            override fun save(settings: StoredSettings) = Unit
        }

        val defaultLoaded = CameraViewModel(engine, settingsStore = counting, clock = { now })
        assertEquals(1, loads)
        assertEquals(5, defaultLoaded.uiState.value.rail.timer)
        assertTrue(defaultLoaded.uiState.value.showGrid)

        val reused = CameraViewModel(engine, settingsStore = counting, clock = { now }, initialSettings = stored)
        assertEquals(1, loads)
        assertEquals(5, reused.uiState.value.rail.timer)
        assertTrue(reused.uiState.value.showGrid)
    }

    @Test
    fun preferencesSettingsStoreCachesLoadAndSkipsRedundantSave() {
        val values = mutableMapOf("timer_seconds" to "3", "grid" to "true")
        var reads = 0
        var edits = 0
        val fakePrefs = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = values
            override fun getString(key: String?, defValue: String?): String? {
                reads++
                return values[key] ?: defValue
            }
            override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
            override fun getInt(key: String?, defValue: Int) = defValue
            override fun getLong(key: String?, defValue: Long) = defValue
            override fun getFloat(key: String?, defValue: Float) = defValue
            override fun getBoolean(key: String?, defValue: Boolean) = defValue
            override fun contains(key: String?) = key in values
            override fun edit(): SharedPreferences.Editor {
                edits++
                val pending = mutableMapOf<String, String>()
                return object : SharedPreferences.Editor {
                    override fun putString(key: String?, value: String?) = apply { if (key != null && value != null) pending[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = this
                    override fun putLong(key: String?, value: Long) = this
                    override fun putFloat(key: String?, value: Float) = this
                    override fun putBoolean(key: String?, value: Boolean) = this
                    override fun remove(key: String?) = this
                    override fun clear() = this
                    override fun commit(): Boolean {
                        values.putAll(pending)
                        return true
                    }
                    override fun apply() {
                        values.putAll(pending)
                    }
                }
            }
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        }

        val store = PreferencesSettingsStore(fakePrefs)
        val first = store.load()
        val readsAfterFirstLoad = reads
        assertTrue(readsAfterFirstLoad > 0)
        assertEquals(3, first.timerSeconds)
        assertTrue(first.grid)

        // Second load hits the in-memory cache without touching SharedPreferences.
        assertEquals(first, store.load())
        assertEquals(readsAfterFirstLoad, reads)

        // Saving identical settings is a no-op.
        store.save(first)
        assertEquals(0, edits)

        // Saving changed settings writes once and updates the cache.
        val updated = first.copy(timerSeconds = 10)
        store.save(updated)
        assertEquals(1, edits)
        assertEquals(updated, store.load())
        assertEquals(readsAfterFirstLoad, reads)
    }

    @Test
    fun sliderDragsAreDebouncedAndFlushedOnDiscreteChangeOrClear() {
        val saved = mutableListOf<StoredSettings>()
        val store = object : SettingsStore {
            private var current = StoredSettings()
            override fun load() = current
            override fun save(settings: StoredSettings) {
                current = settings
                saved += settings
            }
        }
        val vmStore = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                CameraViewModel(engine, settingsStore = store, clock = { now }, onRelease = { releases++ }) as T
        }
        val model = ViewModelProvider(vmStore, factory)[CameraViewModel::class.java]
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)
        model.bind(Preview.SurfaceProvider { }, NoLifecycle)

        // Rapid drag ticks within the debounce window trigger no immediate writes.
        model.setExposure(1)
        scheduler.advanceTimeBy(50L)
        model.setExposure(2)
        scheduler.advanceTimeBy(50L)
        model.setExposure(4)
        model.setWarmth(0.3f)
        assertEquals(0, saved.size)

        // After the debounce interval elapses, one coalesced write persists the final values.
        scheduler.advanceTimeBy(SETTINGS_SAVE_DEBOUNCE_MS)
        scheduler.runCurrent()
        assertEquals(1, saved.size)
        assertEquals(4f / 6, saved.last().exposureEv, 1e-6f)
        assertEquals(0.3f, saved.last().warmth, 1e-6f)

        // Dragging away and returning to the last saved value before debounce elapses writes nothing.
        model.setExposure(6)
        scheduler.advanceTimeBy(50L)
        model.setExposure(4)
        scheduler.advanceTimeBy(SETTINGS_SAVE_DEBOUNCE_MS)
        scheduler.runCurrent()
        assertEquals(1, saved.size)

        // A discrete setting change saves immediately together with any pending slider change.
        model.setWarmth(-0.4f)
        assertEquals(1, saved.size)
        model.setGrid(true)
        assertEquals(2, saved.size)
        assertTrue(saved.last().grid)
        assertEquals(-0.4f, saved.last().warmth, 1e-6f)

        // Clearing the ViewModel flushes a pending slider change immediately.
        model.setExposure(-3)
        assertEquals(2, saved.size)
        vmStore.clear()
        assertEquals(3, saved.size)
        assertEquals(-3f / 6, saved.last().exposureEv, 1e-6f)
    }

    @Test
    fun clearingBeforeTheCollectorRunsPersistsTheFinalSliderPosition() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val store = SettingsStore.InMemory()
        val vmStore = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                CameraViewModel(engine, settingsStore = store, clock = { now }) as T
        }
        val model = ViewModelProvider(vmStore, factory)[CameraViewModel::class.java]
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)
        model.bind(Preview.SurfaceProvider { }, NoLifecycle)
        model.setWarmth(0.2f)
        scheduler.runCurrent()
        model.setWarmth(-0.5f)
        model.setExposure(3)
        vmStore.clear() // No dispatcher turn between the last slider ticks and onCleared.

        assertEquals(-0.5f, store.load().warmth, 1e-6f)
        assertEquals(0.5f, store.load().exposureEv, 1e-6f)
        scheduler.advanceUntilIdle()
        assertEquals(-0.5f, store.load().warmth, 1e-6f)
    }

    @Test
    fun warmthIsRoundedToSliderStepsSoTinyMovesSendNothing() {
        startSession()
        vm.setWarmth(0.01f)
        assertEquals(CameraAction.SetWarmth(0f), engine.actions.last())
        assertEquals(0f, state.warmth)
    }

    @Test
    fun timerStandsStillWhileTheStoppedClipIsSaved() {
        // The fake finishes synchronously; this engine shows the time between stop and saved file.
        val engineState = MutableStateFlow(
            CameraUiState(binding = BindingStatus.BOUND, mode = CaptureMode.TIME_LAPSE, isRecording = true),
        )
        val slowEngine = object : CameraEngine {
            override val capabilities = MutableStateFlow(FakeCameraEngine.DEFAULT_CAPABILITIES)
            override val state = engineState
            override fun dispatch(action: CameraAction) = Unit
        }
        val model = CameraViewModel(slowEngine, clock = { now })
        model.onPermissionsChecked(allowed, allowed, afterRequest = false)
        assertEquals(10_000L, model.uiState.value.recordingStartedAt)

        now = 40_000L
        engineState.value = engineState.value.copy(isStopping = true)
        assertEquals(40_000L, model.uiState.value.recordingStoppedAt)
        assertTrue(model.uiState.value.isStopping)
        assertFalse(model.uiState.value.shutterEnabled)

        now = 50_000L
        engineState.value = engineState.value.copy(isRecording = false, isStopping = false)
        assertNull(model.uiState.value.recordingStoppedAt)
        assertNull(model.uiState.value.recordingStartedAt)
        assertTrue(model.uiState.value.shutterEnabled)
    }

    // Foto/Video switch

    @Test
    fun worldSwitchReturnsToTheLastVideoMode() {
        startSession()
        assertEquals(CaptureWorld.PHOTO, state.world)
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), state.worldModes)

        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(CaptureMode.VIDEO, state.mode)
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE), state.worldModes)

        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.selectWorld(CaptureWorld.PHOTO)
        assertEquals(CaptureMode.PHOTO, state.mode)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(CaptureMode.SLOW_MOTION, state.mode)
    }

    @Test
    fun worldSwitchFallsBackToVideoWhereTheLastModeIsMissing() {
        startSession()
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.selectWorld(CaptureWorld.PHOTO)
        vm.switchLens() // front: no slow motion
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(CaptureMode.VIDEO, state.mode)
        assertNull(state.message)
    }

    // Astro mode (#224)

    private fun selectAstro() {
        startSession()
        vm.selectMode(ScreenMode.ASTRO)
        assertEquals(ScreenMode.ASTRO, state.screenMode)
    }

    /** Feeds quiet samples until the motion filter has decayed and confirmed rest, starting the countdown. */
    private fun restIntoCountdown() {
        repeat(30) {
            now += 50
            vm.onAstroMotion(0f, 0f)
        }
        assertEquals(ASTRO_COUNTDOWN_SECONDS, state.astroCountdown)
    }

    /** Rests until the countdown starts and runs it so the astro exposure starts. */
    private fun startAstroExposure() {
        vm.onShutter()
        assertTrue(state.astroWaiting)
        restIntoCountdown()
        waitFor(ASTRO_COUNTDOWN_SECONDS)
        assertNotNull(state.astroCapture)
        assertTrue(engine.actions.contains(CameraAction.StartAstro))
    }

    @Test
    fun astroIsChosenFromTheNightSettingAndLeavesBackToPhoto() {
        startSession()
        vm.selectNightSetting(NightSetting.ASTRO)

        assertEquals(ScreenMode.ASTRO, state.screenMode)
        assertEquals(NightSetting.ASTRO, state.nightChoice)
        assertEquals(true, state.nightPill?.astro)
        assertEquals(NightSetting.ASTRO, state.nightChoice)

        vm.selectNightSetting(NightSetting.AUTO)
        assertEquals(ScreenMode.PHOTO, state.screenMode)
        assertFalse(engine.state.value.astroMode)
        assertEquals(LightMode.AUTO_NIGHT, engine.state.value.settings.light)
    }

    @Test
    fun astroWaitsForRestAndResetsTheCountdownOnMovement() {
        selectAstro()
        vm.onShutter()
        assertTrue(state.astroWaiting)
        assertFalse(state.worldSwitchVisible)
        assertFalse(state.modeBarVisible)
        assertTrue(state.zoomChips.isEmpty())
        assertTrue(state.shutterEnabled)

        // Still resting: the countdown starts after the confirm time.
        restIntoCountdown()
        assertFalse(state.astroWaiting)

        // Moving during the countdown sends it back to waiting, nothing starts.
        now += 100
        vm.onAstroMotion(0.8f, 0f)
        assertNull(state.astroCountdown)
        assertTrue(state.astroWaiting)
        waitFor(3)
        assertFalse(engine.actions.contains(CameraAction.StartAstro))

        // Resting again restarts the countdown and then starts the exposure.
        restIntoCountdown()
        waitFor(ASTRO_COUNTDOWN_SECONDS)
        assertNotNull(state.astroCapture)
        assertTrue(state.astroCapture!!.preview == null)
        assertFalse(state.astroRunning && state.astroWaiting)
    }

    @Test
    fun astroShutterCancelsTheWaitAndTheFirstFrameTurnsXIntoStop() {
        selectAstro()
        vm.onShutter()
        assertTrue(state.astroWaiting)
        // A second tap while waiting cancels the whole flow without touching the camera.
        vm.onShutter()
        assertFalse(state.astroWaiting)

        startAstroExposure()
        val progress = 60_000L
        engine.simulateAstroProgress(elapsedMs = 1_000, totalMs = progress, framesDone = 1)
        assertEquals(1, state.astroCapture?.framesDone)
        assertEquals(AstroNotice.Tip(0), state.astroNotice)
        assertEquals(ShutterButtonState.PhotoStop, state.shutter)
        assertEquals(1f / 60f, state.astroCapture!!.progress, 0.001f)

        engine.simulateAstroProgress(elapsedMs = 2_000, totalMs = progress, framesDone = 2)
        assertEquals(2, state.astroCapture?.framesDone)

        // The stop square ends the exposure and saves the stack.
        vm.onShutter()
        assertEquals(CameraAction.StopAstro, engine.actions.last())
        assertNull(state.astroCapture)
        assertEquals("content://fake/photo/1", state.lastSaved?.uri)
        assertEquals(ShutterTrigger.PHOTO, state.cue?.trigger)
        assertNull(state.message)
    }

    @Test
    fun xBeforeTheFirstFrameAbortsWithoutSaving() {
        selectAstro()
        startAstroExposure()
        assertEquals(0, state.astroCapture?.framesDone)

        vm.onShutter()

        assertEquals(CameraAction.StopAstro, engine.actions.last())
        assertNull(state.astroCapture)
        assertNull(state.lastSaved)
        assertEquals(0, engine.state.value.photosInProgress)
        assertTrue(state.shutterEnabled)
    }

    @Test
    fun astroShakeShowsTheWarningAndOneSavedHint() {
        selectAstro()
        startAstroExposure()
        engine.simulateAstroProgress(elapsedMs = 1_000, totalMs = 60_000, framesDone = 1)

        // A few strong samples cross the smoothed shake threshold.
        repeat(6) {
            now += 50
            vm.onAstroMotion(1.2f, 0f)
        }
        assertEquals(true, engine.state.value.astroCapture?.shaking)
        assertEquals(AstroNotice.SHAKE, state.astroNotice)

        engine.simulateAstroFinish(shakeWarning = true)
        assertEquals(MessageKind.ASTRO_SHAKE, state.message?.kind)
        assertNull(state.astroCapture)
        val id = state.message!!.id
        vm.onMessageShown(id)
        assertNull(state.message)
    }

    @Test
    fun leavingAstroDropsTheStillnessWait() {
        selectAstro()
        vm.onShutter()
        assertTrue(state.astroWaiting)

        vm.selectNightSetting(NightSetting.AUTO)

        assertEquals(ScreenMode.PHOTO, state.screenMode)
        assertFalse(state.astroWaiting)
        assertFalse(engine.actions.contains(CameraAction.StartAstro))
    }
}
