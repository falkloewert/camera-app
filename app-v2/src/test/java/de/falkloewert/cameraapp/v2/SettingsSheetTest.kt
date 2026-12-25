package de.falkloewert.cameraapp.v2

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Settings sheet: rows per mode and lens, the self-timer, auto night, and what survives a restart. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsSheetTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private val granted = LocalState(access = CameraAccess.GRANTED, micAccess = CameraAccess.GRANTED)
    private val scheduler = TestCoroutineScheduler()

    private fun bound(
        mode: CaptureMode = CaptureMode.PHOTO,
        lens: LensFacing = LensFacing.BACK,
        recording: Boolean = false,
    ) = CameraUiState(binding = BindingStatus.BOUND, mode = mode, lens = lens, zoomRange = ZoomRange(0.5f, 30f), isRecording = recording)

    private fun sheet(state: CameraUiState, local: LocalState = granted) = buildScreenState(state, caps, local).settings

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))

    @After
    fun tearDown() = Dispatchers.resetMain()

    // Rows per mode and lens

    private fun rail(state: CameraUiState, local: LocalState = granted) = buildScreenState(state, caps, local).rail

    @Test
    fun photoSheetHasOnlyTheAspectAndTheRailTheRest() {
        val rows = sheet(bound())!!
        assertEquals(PhotoAspect.entries, rows.photoAspect!!.options)
        assertNull(rows.videoQuality)
        // Auto night is the default wish: night on, flash off, one field for both.
        assertEquals(RailState(LightKind.FLASH, lightOn = false, night = true, dual = null, timer = 0, grid = false), rail(bound()))
    }

    @Test
    fun theSizeRowOffersWhatTheLensHasForTheRatioAndKeepsTheWish() {
        val rows = sheet(bound())!!.photoResolution!!
        assertEquals(PhotoResolution.entries, rows.row.options)
        assertEquals(mapOf(PhotoResolution.FULL to 12, PhotoResolution.SAVING to 8), rows.megapixels)
        // 16:9 has nothing clearly smaller: one value, and the wish for the small size stays stored.
        val wide = bound().copy(settings = CaptureSettings(photoAspect = PhotoAspect.RATIO_16_9, photoResolution = PhotoResolution.SAVING))
        val row = sheet(wide)!!.photoResolution!!
        assertEquals(listOf(PhotoResolution.FULL), row.row.options)
        assertEquals(PhotoResolution.FULL, row.row.selected)
        // Auto night in the dark takes the night session's own size: the row stays, grey.
        assertFalse(sheet(bound().copy(sceneDark = true))!!.photoResolution!!.row.enabled)
        // Not in the video modes, not in dual.
        assertNull(sheet(bound(CaptureMode.VIDEO))!!.photoResolution)
        assertNull(sheet(bound().copy(dual = true))!!.photoResolution)
    }

    @Test
    fun videoSheetOffersQualityFromFhdUpAndTheRailTheTorch() {
        val rows = sheet(bound(CaptureMode.VIDEO))!!
        assertEquals(listOf(VideoQuality.FHD, VideoQuality.UHD), rows.videoQuality!!.options)
        assertEquals(VideoQuality.UHD, rows.videoQuality!!.selected)
        assertNull(rows.photoAspect)
        val rail = rail(bound(CaptureMode.VIDEO).copy(torch = true))
        assertEquals(LightKind.TORCH, rail.light)
        assertTrue(rail.lightOn)
        // No night video (dropped, #126); the timer is there in video too (#180, off until set).
        assertNull(rail.night)
        assertEquals(0, rail.timer)
        assertEquals(false, rail.grid)
    }

    @Test
    fun slowMotionHasNoSheetButTheTorchAndTimeLapseBoth() {
        val slow = buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, granted)
        assertNull(slow.settings)
        assertFalse(slow.canOpenSettings)
        assertEquals(LightKind.TORCH, slow.rail.light)
        assertNotNull(sheet(bound(CaptureMode.TIME_LAPSE))!!.videoQuality)
        assertEquals(LightKind.TORCH, rail(bound(CaptureMode.TIME_LAPSE)).light)
    }

    @Test
    fun theFrontLensLightsWithTheScreen() {
        // The fake front lens has neither night nor a flash unit: photo and clip get the ring light, no flash.
        val front = rail(bound(lens = LensFacing.FRONT))
        assertEquals(LightKind.RING, front.light)
        assertNull(front.night)
        val video = bound(CaptureMode.VIDEO, LensFacing.FRONT).copy(torch = true)
        assertEquals(LightKind.RING, rail(video).light)
        assertTrue(buildScreenState(video, caps, granted).ringLight)
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO).copy(torch = true), caps, granted).ringLight)
        // FHD only from FHD up: no choice, no row; nothing left to set in video, so no button either.
        val noChoice = buildScreenState(bound(CaptureMode.VIDEO, LensFacing.FRONT), caps, granted)
        assertNull(noChoice.settings)
        assertFalse(noChoice.canOpenSettings)
    }

    @Test
    fun autoNightNeedsALightSensorAndALensThatKeepsNight() {
        val noSensor = rail(bound(), granted.copy(hasLightSensor = false))
        assertNull(noSensor.night)
        assertEquals(LightKind.FLASH, noSensor.light)
        assertNull(rail(bound().copy(nightRefused = setOf(LensFacing.BACK))).night)
    }

    @Test
    fun whileRecordingOnlyTheTorchStaysUnderTheLensSwitch() {
        assertNull(sheet(bound(CaptureMode.VIDEO, recording = true)))
        // The lens switch moves up into the rail while filming (#195).
        assertEquals(RailState(LightKind.TORCH, lensSwitch = true), rail(bound(CaptureMode.VIDEO, recording = true)))
        // A countdown or a night shot runs: nothing in the rail changes it.
        assertEquals(RailState(), rail(bound(), granted.copy(countdown = 3)))
        assertEquals(RailState(), rail(bound().copy(nightCaptureRunning = true, photosInProgress = 1)))
    }

    @Test
    fun aModeKeepsWhatItRulesOutGreyAtItsPlace() {
        val dualCaps = caps.copy(supportsDual = true)
        fun railOf(state: CameraUiState, c: CameraCapabilities = dualCaps, local: LocalState = granted) = buildScreenState(state, c, local).rail
        // Night mode: flash and dual grey (#160); their own fields stay null, so neither a tap nor the agent switches them.
        val night = railOf(bound().copy(nightMode = true))
        assertEquals(RailLock(ScreenMode.NIGHT, setOf(Control.LIGHT, Control.DUAL), LightKind.FLASH), night.locked)
        assertNull(night.light)
        assertNull(night.dual)
        // The grey light is what the lens would light with: the ring light in front, so the reason names that.
        assertEquals(LightKind.RING, railOf(bound(lens = LensFacing.FRONT).copy(nightMode = true)).locked?.light)
        // Dual photo: auto night grey, but only where the lens keeps night; video rules nothing out.
        assertEquals(RailLock(ScreenMode.DUAL_PHOTO, setOf(Control.NIGHT)), railOf(bound().copy(dual = true)).locked)
        assertNull(railOf(bound().copy(dual = true, nightRefused = setOf(LensFacing.BACK))).locked)
        assertNull(railOf(bound(CaptureMode.VIDEO).copy(dual = true)).locked)
        // Without a dual camera there is no dual to grey; counting down, grey goes like the rest of the rail.
        assertEquals(setOf(Control.LIGHT), railOf(bound().copy(nightMode = true), caps).locked?.controls)
        assertNull(railOf(bound().copy(nightMode = true), local = granted.copy(countdown = 3)).locked)
    }

    @Test
    fun theNightButtonShowsTheWishAndTheShutterWhetherNightRuns() {
        assertFalse(buildScreenState(bound(), caps, granted).nightShutter)
        val running = buildScreenState(bound().copy(boundNight = true), caps, granted)
        assertEquals(true, running.rail.night)
        assertTrue(running.nightShutter)
        assertFalse(buildScreenState(bound().copy(boundNight = true, binding = BindingStatus.BINDING), caps, granted).nightShutter)
    }

    @Test
    fun theModeBarOffersNightNextToPhotoWhereTheLensDoesNight() {
        val vm = session()
        vm.selectWorld(CaptureWorld.PHOTO)
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), vm.uiState.value.worldModes)
        vm.selectBarMode(ScreenMode.NIGHT)
        assertTrue(engine.state.value.nightMode)
        assertEquals(ScreenMode.NIGHT, vm.uiState.value.screenMode)
        // Night always: no flash and no auto night button, the shutter shows the moon.
        assertNull(vm.uiState.value.rail.light)
        assertNull(vm.uiState.value.rail.night)
        assertTrue(vm.uiState.value.nightShutter)
        vm.selectBarMode(ScreenMode.PHOTO)
        assertFalse(engine.state.value.nightMode)
        assertEquals(ScreenMode.PHOTO, vm.uiState.value.screenMode)
    }

    @Test
    fun flashOnTurnsNightOffAndTheOtherWayRound() {
        val vm = session()
        vm.selectWorld(CaptureWorld.PHOTO)
        assertEquals(true, vm.uiState.value.rail.night)
        vm.toggleLight()
        assertTrue(vm.uiState.value.rail.lightOn)
        assertEquals(false, vm.uiState.value.rail.night)
        vm.toggleNight()
        assertFalse(vm.uiState.value.rail.lightOn)
        assertEquals(true, vm.uiState.value.rail.night)
        vm.toggleNight()
        assertEquals(LightMode.OFF, engine.state.value.settings.light)
    }

    @Test
    fun theRingLightIsTheTorchWishAlsoForAFrontPhoto() {
        val vm = session()
        vm.switchLens()
        val wish = engine.state.value.settings.light
        vm.toggleLight()
        assertTrue(engine.state.value.torch)
        assertEquals(wish, engine.state.value.settings.light)
        assertTrue(vm.uiState.value.rail.lightOn)
        assertTrue(vm.uiState.value.ringLight)
        // It stays on into video, the torch wish carries over.
        vm.selectWorld(CaptureWorld.VIDEO)
        assertTrue(vm.uiState.value.ringLight)
    }

    @Test
    fun theLightButtonIsTheTorchInVideo() {
        val vm = session()
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.toggleLight()
        assertTrue(engine.state.value.torch)
        assertEquals(LightMode.AUTO_NIGHT, engine.state.value.settings.light)
        vm.toggleLight()
        assertFalse(engine.state.value.torch)
    }

    @Test
    fun theTimerTakesEachChoiceAndTheGridSwitches() {
        val vm = session()
        val seen = (TIMER_SECONDS.drop(1) + 0 + 7).map { vm.setTimer(it); vm.uiState.value.rail.timer }
        // 7 is no choice and leaves the timer off.
        assertEquals(TIMER_SECONDS.drop(1) + 0 + 0, seen)
        assertFalse(vm.uiState.value.showGrid)
        vm.setGrid(true)
        assertTrue(vm.uiState.value.showGrid)
        assertEquals(true, vm.uiState.value.rail.grid)
    }

    @Test
    fun noSettingsDuringCountdownOrNightShot() {
        assertTrue(buildScreenState(bound(), caps, granted).canOpenSettings)
        assertFalse(buildScreenState(bound(), caps, granted.copy(countdown = 3)).canOpenSettings)
        assertFalse(buildScreenState(bound().copy(nightCaptureRunning = true, photosInProgress = 1), caps, granted).canOpenSettings)
    }

    @Test
    fun viewfinderFollowsTheFrameTheSessionDelivers() {
        val wide = bound().copy(settings = CaptureSettings(photoAspect = PhotoAspect.RATIO_16_9))
        assertEquals(9f / 16f, buildScreenState(wide.copy(binding = BindingStatus.BINDING), caps, granted).viewfinderAspect, 0f)
        assertEquals(9f / 16f, buildScreenState(wide.copy(boundPhotoAspect = PhotoAspect.RATIO_16_9), caps, granted).viewfinderAspect, 0f)
        // The session fell back to 4:3: the viewfinder shows what the file will contain, also while it rebinds.
        val fellBack = wide.copy(boundPhotoAspect = PhotoAspect.RATIO_4_3)
        assertEquals(3f / 4f, buildScreenState(fellBack, caps, granted).viewfinderAspect, 0f)
        assertEquals(3f / 4f, buildScreenState(fellBack.copy(binding = BindingStatus.BINDING), caps, granted).viewfinderAspect, 0f)
    }

    // Self-timer

    private val engine = FakeCameraEngine()

    private fun session(store: SettingsStore = SettingsStore.InMemory()) = CameraViewModel(engine, settingsStore = store).apply {
        onPermissionsChecked(PermissionCheck(true, false), PermissionCheck(true, false), afterRequest = false)
        bind(Preview.SurfaceProvider { }, NoLifecycle)
        startSceneLight()
    }

    private object NoLifecycle : LifecycleOwner {
        override val lifecycle: Lifecycle get() = throw UnsupportedOperationException("not used in JVM tests")
    }

    private val photos get() = engine.actions.count { it == CameraAction.CapturePhoto }

    @Test
    fun timerCountsDownThenTakesThePhoto() {
        val vm = session()
        vm.setTimer(3)
        vm.onShutter()
        assertEquals(3, vm.uiState.value.countdown)
        assertEquals(0, photos)
        // advanceTimeBy runs what is due before the target, not at it.
        scheduler.advanceTimeBy(2_001)
        assertEquals(1, vm.uiState.value.countdown)
        scheduler.advanceTimeBy(1_000)
        assertNull(vm.uiState.value.countdown)
        assertEquals(1, photos)
    }

    @Test
    fun shutterDuringTheCountdownCancelsIt() {
        val vm = session()
        vm.setTimer(5)
        vm.onShutter()
        vm.onShutter()
        scheduler.advanceTimeBy(10_000)
        assertNull(vm.uiState.value.countdown)
        assertEquals(0, photos)
    }

    @Test
    fun lensSwitchModeChangeOrLeavingTheAppCancelTheCountdown() {
        val vm = session()
        vm.setTimer(3)
        for (interrupt in listOf<() -> Unit>(vm::onViewfinderDoubleTap, { vm.selectWorld(CaptureWorld.VIDEO) }, vm::cancelCountdown)) {
            vm.selectWorld(CaptureWorld.PHOTO)
            vm.onShutter()
            interrupt()
            scheduler.advanceTimeBy(10_000)
            assertNull(vm.uiState.value.countdown)
        }
        assertEquals(0, photos)
    }

    @Test
    fun withoutTimerThePhotoIsImmediate() {
        session().onShutter()
        assertEquals(1, photos)
    }

    @Test
    fun timerOutsideTheChoiceIsIgnored() {
        val vm = session()
        vm.setTimer(7)
        assertEquals(0, vm.uiState.value.rail.timer)
    }

    // Lasting settings

    @Test
    fun changesAreSavedButNotTheTorch() {
        val store = SettingsStore.InMemory()
        val vm = session(store)
        vm.setTimer(10)
        vm.setLight(LightMode.FLASH)
        vm.setPhotoAspect(PhotoAspect.RATIO_16_9)
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.setVideoQuality(VideoQuality.FHD)
        vm.setTorch(true)
        vm.setGrid(true)
        assertEquals(StoredSettings(CaptureSettings(PhotoAspect.RATIO_16_9, light = LightMode.FLASH, videoQuality = VideoQuality.FHD), 10, grid = true), store.load())
    }

    @Test
    fun theTimerAndTheGridComeBackFromTheStore() {
        val vm = session(SettingsStore.InMemory(StoredSettings(timerSeconds = 5, grid = true)))
        assertEquals(5, vm.uiState.value.rail.timer)
        assertTrue(vm.uiState.value.showGrid)
    }

    @Test
    fun storeEncodingRoundTripsAndToleratesUnknownValues() {
        val settings = StoredSettings(CaptureSettings(PhotoAspect.RATIO_16_9, PhotoResolution.SAVING, LightMode.OFF, VideoQuality.UHD), 3, grid = true)
        val encoded = encode(settings)
        assertEquals(settings, decode { encoded[it] })
        assertEquals(StoredSettings(), decode { null })
        // The flash of an older version is no light choice: auto night as on a fresh start.
        val broken = mapOf("timer_seconds" to "7", "photo_aspect" to "RATIO_1_1", "flash" to "ON", "light" to "FLASH", "video_quality" to "", "grid" to "yes")
        assertEquals(StoredSettings(CaptureSettings(light = LightMode.FLASH)), decode { broken[it] })
        assertEquals(LightMode.AUTO_NIGHT, decode { mapOf("flash" to "ON")[it] }.camera.light)
    }

    @Test
    fun brightnessAndWarmthRoundTripAndBadValuesFallBack() {
        val settings = StoredSettings(exposureEv = -0.667f, warmth = 0.35f)
        val encoded = encode(settings)
        assertEquals(settings, decode { encoded[it] })
        assertEquals(StoredSettings(warmth = 1f), decode { mapOf("warmth" to "7.5")[it] })
        // Brightness never beyond two stops, and no junk.
        assertEquals(2f, decode { mapOf("exposure_ev" to "40")[it] }.exposureEv, 0f)
        assertEquals(0f, decode { mapOf("exposure_ev" to "-Infinity")[it] }.exposureEv, 0f)
        assertEquals(StoredSettings(), decode { mapOf("warmth" to "NaN", "exposure_ev" to "x")[it] })
        assertEquals(StoredSettings(), decode { mapOf("exposure_ev" to "NaN")[it] })
        // An index saved by an earlier build means nothing without a camera's step: dropped, not read as EV.
        assertEquals(StoredSettings(), decode { mapOf("exposure_index" to "4")[it] })
    }

    @Test
    fun bubbleSettingsRoundTripAndUnknownBubbleValuesFallBackOneByOne() {
        val bubble = CaptureSettings(
            bubbleSize = BubbleSize.SMALL,
            bubbleStyle = BubbleStyle.ROUNDED,
            bubbleLooks = setOf(BubbleStyle.ROUNDED, BubbleStyle.SQUARE_PLAIN),
            bubbleBorderColor = BubbleBorderColor.VIOLET,
        )
        val encoded = encode(StoredSettings(bubble))
        assertEquals(StoredSettings(bubble), decode { encoded[it] })
        // Names from a newer app version drop out; what is left stays, the rest takes the defaults.
        val newer = mapOf(
            "bubble_size" to "HUGE",
            "bubble_style" to "STAR",
            "bubble_looks" to "STAR,SQUARE_PLAIN,CAPSULE_PLAIN",
            "bubble_border" to "ORANGE",
        )
        val decoded = decode { newer[it] }.camera
        assertEquals(BubbleSize.MEDIUM, decoded.bubbleSize)
        assertEquals(setOf(BubbleStyle.SQUARE_PLAIN, BubbleStyle.CAPSULE_PLAIN), decoded.bubbleLooks)
        // The unknown look is no ticked one: the first ticked after the default capsule shows.
        assertEquals(BubbleStyle.CAPSULE_PLAIN, decoded.bubbleStyle)
        assertEquals(BubbleBorderColor.WHITE, decoded.bubbleBorderColor)
        // No known look left (or none stored) ticks all of them; a stored look outside the ticked ones moves on.
        assertEquals(BubbleStyle.entries.toSet(), decode { mapOf("bubble_looks" to "STAR", "bubble_style" to "ROUNDED")[it] }.camera.bubbleLooks)
        assertEquals(BubbleStyle.ROUNDED, decode { mapOf("bubble_looks" to "STAR", "bubble_style" to "ROUNDED")[it] }.camera.bubbleStyle)
        assertEquals(
            BubbleStyle.SQUARE_PLAIN,
            decode { mapOf("bubble_looks" to "SQUARE_PLAIN", "bubble_style" to "ROUNDED")[it] }.camera.bubbleStyle,
        )
    }

    @Test
    fun theBubbleLooksSizeAndBorderAreSavedAndComeBackAfterARestart() {
        val store = SettingsStore.InMemory()
        val vm = session(store)
        vm.resizeBubble(BubbleSize.LARGE)
        vm.styleBubble(BubbleStyle.SQUARE_PLAIN)
        vm.setBubbleLooks(setOf(BubbleStyle.SQUARE_PLAIN, BubbleStyle.ROUNDED))
        vm.setBubbleBorderColor(BubbleBorderColor.GREEN)
        val saved = store.load().camera
        assertEquals(BubbleSize.LARGE, saved.bubbleSize)
        assertEquals(BubbleStyle.SQUARE_PLAIN, saved.bubbleStyle)
        assertEquals(setOf(BubbleStyle.SQUARE_PLAIN, BubbleStyle.ROUNDED), saved.bubbleLooks)
        assertEquals(BubbleBorderColor.GREEN, saved.bubbleBorderColor)
        // The next start builds the engine from the store (MainActivity) and the other settings stay as they were.
        vm.setTimer(5)
        val restarted = FakeCameraEngine(initialState = CameraUiState(settings = store.load().camera))
        assertEquals(BubbleSize.LARGE, restarted.state.value.bubbleSize)
        assertEquals(BubbleStyle.SQUARE_PLAIN, restarted.state.value.bubbleStyle)
        assertEquals(5, store.load().timerSeconds)
        assertEquals(LightMode.AUTO_NIGHT, store.load().camera.light)
    }

    @Test
    fun theBubbleRowsBelongToTheDualModesAndStayLiveWhileRecording() {
        assertNull(sheet(bound())!!.bubbleLooks)
        assertNull(sheet(bound())!!.bubbleBorder)
        assertNull(sheet(bound(CaptureMode.VIDEO))!!.bubbleBorder)
        val dual = bound().copy(dual = true)
        val rows = sheet(dual)!!
        assertEquals(BubbleStyle.entries, rows.bubbleLooks!!.options)
        assertEquals(BubbleStyle.entries.toSet(), rows.bubbleLooks!!.selected)
        assertEquals(BubbleBorderColor.entries, rows.bubbleBorder!!.options)
        assertEquals(BubbleBorderColor.WHITE, rows.bubbleBorder!!.selected)
        // Dual video while recording: the bubble rows stay, nothing else.
        val recording = sheet(bound(CaptureMode.VIDEO, recording = true).copy(dual = true))!!
        assertNotNull(recording.bubbleLooks)
        assertNotNull(recording.bubbleBorder)
        assertNull(recording.videoQuality)
        // Only looks without a border: the color would change nothing, so its row is gone.
        val noBorder = dual.copy(settings = dual.settings.copy(bubbleLooks = BubbleStyle.entries.filterNot { it.border }.toSet()))
        assertNotNull(sheet(noBorder)!!.bubbleLooks)
        assertNull(sheet(noBorder)!!.bubbleBorder)
    }

    // Auto night: ambient light to dark/bright

    private val darkScene get() = engine.state.value.sceneDark

    @Test
    fun theFirstReadingCountsAtOnce() {
        val vm = session()
        vm.onAmbientLight(1f)
        assertTrue(darkScene)
        // Auto night is the default: the photo session runs night, and the shutter says so.
        assertTrue(engine.state.value.boundNight)
        assertTrue(vm.uiState.value.nightShutter)
    }

    @Test
    fun aChangeCountsOnceItSettledAndAnyNoiseInsideTheBandKeepsIt() {
        val vm = session()
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS)
        vm.onAmbientLight(1f)
        scheduler.advanceTimeBy(SCENE_SETTLE_MS - 200)
        vm.onAmbientLight(2f)
        vm.onAmbientLight(5f) // between the thresholds (3..8 lux): still dark
        assertFalse(darkScene)
        scheduler.advanceTimeBy(201)
        assertTrue(darkScene)
    }

    @Test
    fun aLitRoomEndsNight() {
        val vm = session()
        vm.onAmbientLight(1f)
        assertTrue(darkScene)
        // Room light on the rear sensor dips just under 40 lux; that used to stay inside the band.
        vm.onAmbientLight(39f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS + SCENE_SETTLE_MS + 1)
        assertFalse(darkScene)
    }

    @Test
    fun eveningRoomLightEndsNightQuickly() {
        val vm = session()
        vm.onAmbientLight(1f)
        assertTrue(darkScene)
        // Cozy evening indoor light (~8-12 lux on the Pixel rear sensor) must exit night well under 2 seconds.
        vm.onAmbientLight(10f)
        val exitMs = SCENE_HOLD_MS + SCENE_SETTLE_MS + 1
        assertTrue("Expected exit well under 2 s, was $exitMs ms", exitMs < 2_000L)
        scheduler.advanceTimeBy(exitMs)
        assertFalse(darkScene)
    }

    @Test
    fun aShortFlickerDoesNotSwitch() {
        val vm = session()
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS)
        vm.onAmbientLight(2f)
        scheduler.advanceTimeBy(500)
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(10_000)
        assertFalse(darkScene)
    }

    @Test
    fun afterAChangeTheSceneHoldsBeforeSwitchingBack() {
        val vm = session()
        vm.onAmbientLight(2f)
        assertTrue(darkScene)
        // The brighter night preview lights the sensor: no way back before the hold ends.
        vm.onAmbientLight(100f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS - 1)
        assertTrue(darkScene)
        scheduler.advanceTimeBy(SCENE_SETTLE_MS + 1)
        assertFalse(darkScene)
    }

    @Test
    fun theSwitchWaitsForTheCountdownAndThePendingPhoto() {
        val vm = session()
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS)
        vm.setTimer(3)
        vm.onShutter()
        vm.onAmbientLight(2f)
        scheduler.advanceTimeBy(SCENE_SETTLE_MS + 1)
        // Night would rebind and break the countdown.
        assertFalse(darkScene)
        assertEquals(3, vm.uiState.value.countdown)
        scheduler.advanceTimeBy(3_000 - SCENE_SETTLE_MS)
        // The photo is taken before night rebinds: a rebind first would reject it (the fake binds at once, so
        // only the order shows it).
        assertEquals(1, photos)
        assertTrue(darkScene)
        val sent = engine.actions
        assertTrue(sent.indexOf(CameraAction.CapturePhoto) < sent.indexOf(CameraAction.SetSceneDark(true)))
        assertNull(engine.state.value.lastRejection)
    }

    @Test
    fun aReturnToTheAppCountsTheFirstReadingAtOnceAgain() {
        val vm = session()
        vm.onAmbientLight(200f)
        vm.stopSceneLight()
        // In the background nothing is measured; back in the app it is dark.
        vm.startSceneLight()
        vm.onAmbientLight(2f)
        assertTrue(darkScene)
    }

    @Test
    fun aFlickerStartsNoHold() {
        val vm = session()
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(SCENE_HOLD_MS)
        vm.onAmbientLight(2f)
        scheduler.advanceTimeBy(500)
        vm.onAmbientLight(200f)
        scheduler.advanceTimeBy(SCENE_SETTLE_MS + 1)
        // A real change right after the flicker counts after the settle time, not after another hold.
        vm.onAmbientLight(2f)
        scheduler.advanceTimeBy(SCENE_SETTLE_MS + 1)
        assertTrue(darkScene)
    }
}
