package de.falkloewert.cameraapp.v2.agent

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.v2.CameraViewModel
import de.falkloewert.cameraapp.v2.CaptureWorld
import de.falkloewert.cameraapp.v2.PermissionCheck
import de.falkloewert.cameraapp.v2.ScreenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentControlTest {

    private val engine = FakeCameraEngine(FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true))
    private lateinit var vm: CameraViewModel
    private lateinit var agent: AgentControl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = CameraViewModel(engine)
        agent = AgentControl(vm)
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

    private fun run(cmd: String, value: String? = null) = agent.handle(cmd, value)

    @Test
    fun modeNightFromVideoTapsTheSwitchThenTheModeBarLikeAPerson() {
        vm.selectWorld(CaptureWorld.VIDEO)
        assertEquals(CaptureMode.VIDEO, engine.state.value.mode)

        val answer = run("modus", "nacht")

        assertTrue(answer.json, answer.ok)
        assertEquals(ScreenMode.NIGHT, vm.currentScreenState().screenMode)
        assertTrue(run("status").json, run("status").json.contains("\"modus\":\"nacht\""))
    }

    @Test
    fun aModeTheLensCannotDoLeavesTheWorldAlone() {
        run("kamera", "vorne")
        run("modus", "video")

        val answer = run("modus", "nacht")

        assertFalse(answer.ok)
        assertEquals(CaptureMode.VIDEO, engine.state.value.mode)
    }

    @Test
    fun theSameModeTwiceChangesNothing() {
        run("modus", "zeitraffer")
        val actions = engine.actions.size

        assertTrue(run("modus", "zeitraffer").ok)
        assertEquals(actions, engine.actions.size)
    }

    @Test
    fun whileRecordingNeitherModeNorPageChangeAndTheClipRunsOn() {
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.onShutter()
        assertTrue(engine.state.value.isRecording)

        val mode = run("modus", "foto")
        val page = run("seite", "hilfe")

        assertFalse(mode.ok)
        assertTrue(mode.json, mode.json.contains("nicht-verfuegbar"))
        assertFalse(page.ok)
        assertFalse(vm.helpOpen.value)
        assertTrue("the recording must go on", engine.state.value.isRecording)
        assertFalse(engine.actions.contains(CameraAction.UnbindPreview))
    }

    @Test
    fun dualOnTwiceStaysOn() {
        run("dual", "an")
        run("dual", "an")

        assertTrue(engine.state.value.dual)
        assertTrue(run("dual", "aus").ok)
        assertFalse(engine.state.value.dual)
    }

    @Test
    fun timerInPhotoAndVideoWithOneValueAndOnlyItsStepsButNotWhileRecording() {
        assertTrue(run("timer", "3").ok)
        assertEquals(3, vm.currentScreenState().rail.timer)
        assertFalse(run("timer", "4").ok)

        // #180: the same value in video, and settable there.
        run("modus", "video")
        assertEquals(3, vm.currentScreenState().rail.timer)
        assertTrue(run("timer", "5").ok)
        run("modus", "foto")
        assertEquals(5, vm.currentScreenState().rail.timer)

        run("modus", "video")
        assertTrue(run("timer", "0").ok)
        assertTrue(run("ausloesen").ok)
        assertTrue(engine.state.value.isRecording)
        assertFalse(run("timer", "10").ok)
        assertEquals(null, vm.currentScreenState().rail.timer)
    }

    @Test
    fun lensAndShutterGoThroughTheButtonsFunctions() {
        assertTrue(run("kamera", "vorne").ok)
        assertEquals(LensFacing.FRONT, engine.state.value.lens)
        assertTrue(run("kamera", "vorne").ok)

        val photos = engine.actions.count { it == CameraAction.CapturePhoto }
        assertTrue(run("ausloesen").ok)
        assertEquals(photos + 1, engine.actions.count { it == CameraAction.CapturePhoto })
    }

    @Test
    fun theHelpPageBlocksCameraCommandsAndSaysWhereItIs() {
        assertTrue(run("seite", "hilfe").ok)
        assertTrue(vm.helpOpen.value)

        val shot = run("ausloesen")
        assertFalse(shot.ok)
        assertTrue(shot.json, shot.json.contains("hilfe"))
        assertTrue(run("status").json.contains("\"seite\":\"hilfe\""))

        assertTrue(run("seite", "kamera").ok)
        assertFalse(vm.helpOpen.value)
    }

    @Test
    fun unknownCommandsAndValuesListWhatExists() {
        val command = run("tanzen")
        val value = run("modus", "pro")

        assertFalse(command.ok)
        assertTrue(command.json, command.json.contains("\"befehle\":[\"status\""))
        assertFalse(value.ok)
        assertTrue(value.json, value.json.contains("\"werte\":[\"foto\",\"nacht\""))
    }

    @Test
    fun statusIsValidFlatJson() {
        val status = run("status").json

        assertTrue(status, status.startsWith("{\"ok\":true,\"seite\":\"kamera\",\"modus\":\"foto\",\"welt\":\"foto\""))
        assertTrue(status, status.contains("\"kamera\":\"hinten\""))
        assertTrue(status, status.contains("\"aufnahme\":false"))
        assertTrue(status, status.contains("\"bereit\":true"))
        assertTrue(status, status.endsWith("\"filmchen\":null}"))
    }

    @Test
    fun jsonEscapesQuotesAndControlCharacters() {
        assertEquals("{\"a\":\"x\\\"y\\\\z\\n\\u0001\",\"b\":[\"c\"],\"n\":null}", json("a" to "x\"y\\z\n\u0001", "b" to listOf("c"), "n" to null))
    }
}
