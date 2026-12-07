package de.falkloewert.cameraapp.v2

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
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
    fun dualFollowsPhotoAndVideoOnlyWhereTheDeviceRunsBothCameras() {
        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.DUAL_PHOTO), state.worldModes)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(
            listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE),
            state.worldModes,
        )
        val single = FakeCameraEngine()
        assertFalse(
            buildScreenState(single.state.value, single.capabilities.value, LocalState()).modes.any { it.dual },
        )
    }

    @Test
    fun dualShowsTheBubbleAndKeepsItAcrossTheWorldSwitch() {
        assertNull(state.bubbleCorner)
        vm.selectMode(ScreenMode.DUAL_PHOTO)
        assertEquals(ScreenMode.DUAL_PHOTO, state.screenMode)
        assertEquals(BubbleCorner.TOP_RIGHT, state.bubbleCorner)
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
        vm.selectMode(ScreenMode.VIDEO)
        assertNull(state.bubbleCorner)
        // Back in photo the plain photo mode, the dual camera came from the mode bar, not from the switch.
        vm.selectWorld(CaptureWorld.PHOTO)
        assertEquals(ScreenMode.PHOTO, state.screenMode)
    }

    @Test
    fun dualFromSlowMotionAndBack() {
        vm.selectMode(ScreenMode.SLOW_MOTION)
        vm.selectMode(ScreenMode.DUAL_VIDEO)
        assertEquals(CaptureMode.VIDEO, state.mode)
        assertTrue(engine.state.value.dual)
        vm.selectMode(ScreenMode.TIME_LAPSE)
        assertEquals(ScreenMode.TIME_LAPSE, state.screenMode)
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
        // The frame zooms by a crop now: no zoom-out, up to 2x.
        assertEquals(listOf(1f, 2f), state.zoomChips.map { it.ratio })
        vm.setZoom(2f)
        assertEquals(2f, engine.state.value.zoomRatio, 0f)
        vm.onShutter()
        assertFalse(engine.state.value.liveSwapped)
        assertTrue(state.zoomChips.isNotEmpty())
        assertTrue(engine.state.value.dual)
    }

    @Test
    fun aRejectedDualSwitchKeepsTheModeToo() {
        vm.selectMode(ScreenMode.DUAL_VIDEO)
        vm.onShutter()
        vm.selectMode(ScreenMode.PHOTO)
        assertEquals(ScreenMode.DUAL_VIDEO, state.screenMode)
    }

    @Test
    fun dualOffersNoNightLightOrWarmth() {
        vm.selectMode(ScreenMode.DUAL_PHOTO)
        val sheet = checkNotNull(state.settings)
        assertNull(sheet.light)
        assertTrue(sheet.timer != null && sheet.photoAspect != null)
        assertNull(state.warmth)
    }
}
