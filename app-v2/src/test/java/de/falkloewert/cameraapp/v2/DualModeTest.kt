package de.falkloewert.cameraapp.v2

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DualModeTest {

    private val engine = FakeCameraEngine(FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true))
    private lateinit var vm: CameraViewModel
    private val state get() = vm.uiState.value

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = CameraViewModel(engine)
        val allowed = PermissionCheck(granted = true, showRationale = false)
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)
        vm.bind(Preview.SurfaceProvider { }, NoLifecycle)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private object NoLifecycle : LifecycleOwner {
        override val lifecycle: Lifecycle get() = throw UnsupportedOperationException("not used in JVM tests")
    }

    @Test
    fun dualIsASwitchInTheRailNotAModeOfTheBar() {
        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.NIGHT, ScreenMode.ASTRO, ScreenMode.LONG_EXPOSURE), state.worldModes)
        assertEquals(false, state.rail.dual)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE), state.worldModes)
        assertEquals(false, state.rail.dual)
        val single = FakeCameraEngine()
        assertNull(buildScreenState(single.state.value, single.capabilities.value, LocalState()).rail.dual)
    }

    @Test
    fun dualStaysOnAcrossTheWorldSwitchAndTheBarMarksPhotoOrVideo() {
        assertNull(state.bubbleCorner)
        vm.toggleDual()
        assertEquals(ScreenMode.DUAL_PHOTO, state.screenMode)
        assertEquals(true, state.rail.dual)
        assertEquals(ScreenMode.PHOTO.modeBarId(), state.screenMode.modeBarId())
        assertEquals(BubbleCorner.TOP_LEFT, state.bubbleCorner)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
        assertEquals(ScreenMode.VIDEO.modeBarId(), state.screenMode.modeBarId())
        // A tap on the marked mode keeps dual; only the switch turns it off.
        vm.selectBarMode(ScreenMode.VIDEO)
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
        vm.selectWorld(CaptureWorld.PHOTO)
        assertEquals(ScreenMode.DUAL_PHOTO, state.screenMode)
        vm.toggleDual()
        assertEquals(ScreenMode.PHOTO, state.screenMode)
        assertNull(state.bubbleCorner)
    }

    @Test
    fun dualFromSlowMotionGoesToVideoAndSlowMotionTurnsItOff() {
        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.toggleDual()
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
        vm.selectBarMode(ScreenMode.TIME_LAPSE)
        assertEquals(ScreenMode.TIME_LAPSE, state.screenMode)
        assertEquals(false, state.rail.dual)
    }

    /** The buttons never wait for the camera (#283): mode and dual change together, at once. */
    @Test
    fun aDualModeDuringABindCountsAtOnce() {
        val binding = FakeCameraEngine(
            FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true),
            CameraUiState(binding = BindingStatus.BINDING, mode = CaptureMode.SLOW_MOTION),
        )
        CameraViewModel(binding).selectMode(ScreenMode.DUAL_VIDEO)
        assertEquals(CaptureMode.VIDEO, binding.state.value.mode)
        assertTrue(binding.state.value.dual)
    }

    @Test
    fun bubbleMovesAndSwapsWhileRecording() {
        vm.selectMode(ScreenMode.DUAL_VIDEO)
        vm.onShutter()
        assertTrue(state.isRecording)
        vm.moveBubble(BubbleCorner.BOTTOM_LEFT)
        assertEquals(BubbleCorner.BOTTOM_LEFT, state.bubbleCorner)
        assertEquals(BubbleSize.MEDIUM, state.bubbleSize)
        vm.resizeBubble(BubbleSize.LARGE)
        assertEquals(BubbleSize.LARGE, state.bubbleSize)
        vm.styleBubble(BubbleStyle.ROUNDED_PLAIN)
        assertEquals(BubbleStyle.ROUNDED_PLAIN, state.bubbleStyle)
        assertTrue(state.isRecording)
        assertTrue(state.canSwitchLens)
        vm.onViewfinderDoubleTap()
        assertEquals(LensFacing.FRONT, engine.state.value.lens)
        // The front camera in the frame zooms and focuses like alone (#302).
        assertEquals(listOf(1f, 2f), state.zoomChips.map { it.ratio })
        assertTrue(state.canFocus)
        vm.setZoom(2f)
        assertEquals(2f, engine.state.value.zoomRatio, 0f)
        vm.onShutter()
        assertEquals(LensFacing.FRONT, engine.state.value.lens)
        assertTrue(state.zoomChips.isNotEmpty())
        assertTrue(engine.state.value.dual)
    }

    @Test
    fun aRejectedDualSwitchKeepsTheModeToo() {
        vm.selectMode(ScreenMode.DUAL_VIDEO)
        vm.onShutter()
        vm.selectMode(ScreenMode.PHOTO)
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
        // While recording the rail has no dual switch.
        assertNull(state.rail.dual)
    }

    @Test
    fun dualOffersNoNightLightOrWarmth() {
        vm.selectMode(ScreenMode.DUAL_PHOTO)
        assertNull(state.rail.night)
        // The light is the ring around the viewfinder for the bubble, plus the torch for the frame (#123).
        assertEquals(LightKind.RING, state.rail.light)
        vm.toggleLight()
        assertTrue(state.ringLight)
        assertTrue(engine.state.value.torch)
        assertTrue(state.rail.timer != null && state.settings?.photoAspect != null)
        assertNull(state.warmth)
    }
}
