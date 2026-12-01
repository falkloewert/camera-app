package de.falkloewert.cameraapp.v2

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.FlashMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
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

/** Settings sheet: rows per mode and lens, the self-timer, and what survives a restart. */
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

    @Test
    fun photoOffersTimerAspectAndFlash() {
        val rows = sheet(bound())!!
        assertEquals(TIMER_SECONDS, rows.timer!!.options)
        assertEquals(PhotoAspect.entries, rows.photoAspect!!.options)
        assertEquals(FlashMode.entries, rows.flash!!.options)
        assertNull(rows.videoQuality)
        assertNull(rows.torch)
    }

    @Test
    fun videoOffersQualityFromFhdUpAndTorch() {
        val rows = sheet(bound(CaptureMode.VIDEO))!!
        assertEquals(listOf(VideoQuality.FHD, VideoQuality.UHD), rows.videoQuality!!.options)
        assertEquals(VideoQuality.UHD, rows.videoQuality!!.selected)
        assertEquals(listOf(false, true), rows.torch!!.options)
        assertNull(rows.timer)
        assertNull(rows.flash)
    }

    @Test
    fun slowMotionOffersOnlyTheTorchAndTimeLapseBoth() {
        val slow = sheet(bound(CaptureMode.SLOW_MOTION))!!
        assertNull(slow.videoQuality)
        assertNotNull(slow.torch)
        val lapse = sheet(bound(CaptureMode.TIME_LAPSE))!!
        assertNotNull(lapse.videoQuality)
        assertNotNull(lapse.torch)
    }

    @Test
    fun aLensWithoutFlashOffersNeitherFlashNorTorch() {
        assertNull(sheet(bound(lens = LensFacing.FRONT))!!.flash)
        // FHD only from FHD up: no choice, no row; nothing left to set in video, so no button either.
        val video = buildScreenState(bound(CaptureMode.VIDEO, LensFacing.FRONT), caps, granted)
        assertNull(video.settings)
        assertFalse(video.canOpenSettings)
    }

    @Test
    fun nightDisablesTheFlashRowOnlyWhereItRuns() {
        val night = bound().copy(nightMode = true, boundNight = true, settings = CaptureSettings(flash = FlashMode.ON))
        assertFalse(sheet(night)!!.flash!!.enabled)
        assertEquals(FlashMode.OFF, sheet(night)!!.flash!!.selected)
        // A session that fell back from night flashes, so the row is open.
        assertTrue(sheet(night.copy(boundNight = false))!!.flash!!.enabled)
        // While binding, the wish decides.
        assertFalse(sheet(night.copy(binding = BindingStatus.BINDING, boundNight = false))!!.flash!!.enabled)
        assertTrue(sheet(night.copy(nightMode = false, boundNight = false))!!.flash!!.enabled)
        assertEquals(FlashMode.ON, sheet(night.copy(nightMode = false, boundNight = false))!!.flash!!.selected)
    }

    @Test
    fun whileRecordingOnlyTheTorchCanChange() {
        val rows = sheet(bound(CaptureMode.VIDEO, recording = true))!!
        assertNull(rows.videoQuality)
        assertNotNull(rows.torch)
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
        assertEquals(0, vm.uiState.value.timerSeconds)
    }

    // Lasting settings

    @Test
    fun changesAreSavedButNotTheTorch() {
        val store = SettingsStore.InMemory()
        val vm = session(store)
        vm.setTimer(10)
        vm.setFlash(FlashMode.AUTO)
        vm.setPhotoAspect(PhotoAspect.RATIO_16_9)
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.setVideoQuality(VideoQuality.FHD)
        vm.setTorch(true)
        assertEquals(StoredSettings(CaptureSettings(PhotoAspect.RATIO_16_9, FlashMode.AUTO, VideoQuality.FHD), 10), store.load())
    }

    @Test
    fun theTimerComesBackFromTheStore() {
        val vm = session(SettingsStore.InMemory(StoredSettings(timerSeconds = 5)))
        assertEquals(5, vm.uiState.value.timerSeconds)
        assertEquals(5, vm.uiState.value.settings!!.timer!!.selected)
    }

    @Test
    fun storeEncodingRoundTripsAndToleratesUnknownValues() {
        val settings = StoredSettings(CaptureSettings(PhotoAspect.RATIO_16_9, FlashMode.ON, VideoQuality.UHD), 3)
        val encoded = encode(settings)
        assertEquals(settings, decode { encoded[it] })
        assertEquals(StoredSettings(), decode { null })
        val broken = mapOf("timer_seconds" to "7", "photo_aspect" to "RATIO_1_1", "flash" to "ON", "video_quality" to "")
        assertEquals(StoredSettings(CaptureSettings(flash = FlashMode.ON)), decode { broken[it] })
    }
}
