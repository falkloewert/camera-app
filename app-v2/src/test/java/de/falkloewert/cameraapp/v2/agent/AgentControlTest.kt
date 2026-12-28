package de.falkloewert.cameraapp.v2.agent

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CameraErrorCode
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.v2.CameraViewModel
import de.falkloewert.cameraapp.v2.CaptureWorld
import de.falkloewert.cameraapp.v2.PermissionCheck
import de.falkloewert.cameraapp.v2.ScreenMode
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.media.gallery.CaptureSource
import de.falkloewert.cameraapp.feature.filmchen.FilmchenController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AgentControlTest {

    @get:Rule
    val dir = TemporaryFolder()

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
    fun fotoTakesAPhotoOnlyWhileFilmingAndTheClipGoesOn() {
        // #195: not before the recording, there the button is the lens switch.
        vm.selectWorld(CaptureWorld.VIDEO)
        assertFalse(run("foto", null).ok)
        vm.onShutter()

        val photo = run("foto", null)

        assertTrue(photo.json, photo.ok)
        assertTrue("the recording must go on", engine.state.value.isRecording)
        assertEquals(CaptureMode.PHOTO, (engine.state.value.lastResult as CameraResult.Saved).mode)
        assertTrue(run("status", null).json.contains("\"foto\":true"))
        // The lens switch moved into the rail, `kamera` still reaches it.
        assertTrue(run("kamera", "vorne").ok)
        assertEquals(LensFacing.FRONT, engine.state.value.lens)
        assertTrue(engine.state.value.isRecording)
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
    fun theGalleryOpensLikeTheThumbnailAndClosesWithTheCameraPage() {
        vm = CameraViewModel(
            engine,
            captures = object : CaptureSource {
                override val all = emptyFlow<List<Capture>>()
                override suspend fun latest() = Capture("content://stored/1", photo = true, takenMs = 1, durationMs = 0, name = "FK_1")
                override suspend fun setTrashed(uris: List<String>, trashed: Boolean) = emptyList<String>()
                override val trash = emptyFlow<List<Capture>>()
                override suspend fun delete(uris: List<String>) = emptyList<String>()
            },
        )
        agent = AgentControl(vm)
        val allowed = PermissionCheck(granted = true, showRationale = false)
        vm.onPermissionsChecked(allowed, allowed, afterRequest = false)

        assertTrue(run("seite", "galerie").ok)
        assertEquals("content://stored/1", vm.gallery.value?.start)
        assertTrue(run("status").json.contains("\"seite\":\"galerie\""))
        assertFalse(run("ausloesen").ok)

        assertTrue(run("seite", "kamera").ok)
        assertEquals(null, vm.gallery.value)

        vm.openGallery(filmchenTab = true)
        assertTrue(run("status").json.contains("\"seite\":\"filmchen-liste\""))
        vm.showFilmchenTab(false)
        assertTrue(run("status").json.contains("\"seite\":\"galerie\""))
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

    /** Virtual time: every step runs at once and moves the clock on. */
    private class FakeTicker : AgentTicker {
        var time = 0L
        override fun now() = time
        override fun after(delayMs: Long, block: () -> Unit) {
            time += delayMs
            block()
        }
    }

    private val ticker = FakeTicker()

    private fun series(cmd: String, value: String?, times: Int, gap: Int = 150, open: () -> Boolean = { true }): AgentAnswer {
        var answer: AgentAnswer? = null
        agent.series(cmd, value, times, gap, ticker, open) { answer = it }
        return answer!!
    }

    private fun await(until: String?, max: Int, control: AgentControl = agent): AgentAnswer {
        var answer: AgentAnswer? = null
        control.await(until, max, ticker, { true }) { answer = it }
        return answer!!
    }

    @Test
    fun statusShowsBindingCameraErrorAndLastRefusalBeforeFilmchen() {
        val ok = run("status").json
        assertTrue(ok, ok.contains("\"bereit\":true,\"bindung\":\"BOUND\",\"kamerafehler\":null,\"ablehnung\":null,\"filmchen\""))

        engine.simulateCameraUnavailable(CameraErrorCode.CAMERA_ERROR)
        val broken = run("status").json

        assertTrue(broken, broken.contains("\"bindung\":\"UNAVAILABLE\",\"kamerafehler\":{\"code\":\"CAMERA_ERROR\",\"text\":null}"))
        assertTrue(broken, broken.contains("\"bereit\":false"))
    }

    @Test
    fun aRefusalStaysInTheStatusWithItsNumber() {
        vm.selectWorld(CaptureWorld.VIDEO)
        vm.onShutter()
        vm.setDual(true)
        val status = run("status").json

        val nr = engine.state.value.rejectionSeq
        assertTrue(status, status.contains("\"ablehnung\":{\"code\":\"NOT_READY\",\"text\":\"recording running\",\"nr\":$nr}"))
    }

    @Test
    fun dualToggleFlipsLikeTheSwitch() {
        assertTrue(run("dual", "wechseln").ok)
        assertTrue(engine.state.value.dual)
        assertTrue(run("dual", "wechseln").ok)
        assertFalse(engine.state.value.dual)
    }

    @Test
    fun tenFastDualTapsEndWhereTheSwitchSaysAndCountEveryTap() {
        val answer = series("dual", "wechseln", times = 10)

        assertTrue(answer.json, answer.ok)
        assertTrue(answer.json, answer.json.startsWith("{\"ok\":true,\"mal\":10,\"angenommen\":10,\"verschluckt\":0,\"status\":{\"seite\":\"kamera\""))
        assertTrue(answer.json, answer.json.contains("\"dual\":false"))
        assertFalse(engine.state.value.dual)
        assertEquals("9 gaps of 150 ms", 1350L, ticker.time)
    }

    @Test
    fun tapsTheButtonWouldNotTakeCountAsSwallowed() {
        run("modus", "nacht")

        val answer = series("dual", "wechseln", times = 3)

        assertTrue(answer.json, answer.json.contains("\"angenommen\":0,\"verschluckt\":3"))
        assertFalse(engine.state.value.dual)
    }

    @Test
    fun dualTapsWhileTheCameraBindsAllCount() {
        // Held in BINDING: the fake finishes binds at once, the real camera takes seconds; the switch flips at once (#283).
        val binding = FakeCameraEngine(
            FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true),
            CameraUiState(binding = BindingStatus.BINDING),
        )
        val stuck = CameraViewModel(binding)
        val allowed = PermissionCheck(granted = true, showRationale = false)
        stuck.onPermissionsChecked(allowed, allowed, afterRequest = false)
        val control = AgentControl(stuck)
        assertTrue(control.handle("dual", "wechseln").ok)
        assertTrue(binding.state.value.dual)

        var answer: AgentAnswer? = null
        control.series("dual", "wechseln", 4, 150, ticker, { true }) { answer = it }

        assertTrue(answer!!.json, answer!!.json.contains("\"angenommen\":4,\"verschluckt\":0"))
        assertTrue(binding.state.value.dual)
    }

    @Test
    fun aSeriesStopsWhenTheAppGoesAway() {
        var steps = 0
        val answer = series("dual", "wechseln", times = 5, open = { steps++ < 2 })

        assertEquals(AgentAnswer.notOpen, answer)
        assertEquals("two taps went through", 2, engine.actions.count { it is CameraAction.SetDual })
    }

    @Test
    fun aSeriesOfSomethingUnknownSaysSoAndTooLongSeriesAreRefused() {
        assertEquals("unbekannt", series("dual", "vielleicht", times = 3).fehler)
        assertEquals("ungueltig", series("dual", "wechseln", times = 0).fehler)
        assertEquals("ungueltig", series("dual", "wechseln", times = 51, gap = 0).fehler)
        assertEquals("ungueltig", series("dual", "wechseln", times = 10, gap = 1001).fehler)
        assertEquals(0, engine.actions.count { it is CameraAction.SetDual })
    }

    @Test
    fun waitAnswersAtOnceWhenReady() {
        val answer = await("bereit", 5000)

        assertTrue(answer.json, answer.json.startsWith("{\"ok\":true,\"gewartet\":0,\"status\":{"))
    }

    @Test
    fun waitGivesUpAfterMaxWithTheStatusThen() {
        val unbound = CameraViewModel(FakeCameraEngine())
        val answer = await("bereit", 300, AgentControl(unbound))

        assertEquals("zeitueberschreitung", answer.fehler)
        assertTrue(answer.json, answer.json.contains("\"gewartet\":300,\"status\":{"))
        assertTrue(answer.json, answer.json.contains("\"bindung\":\"UNBOUND\""))
        assertEquals(300L, ticker.time)
    }

    @Test
    fun waitKnowsReadyAndFreeAndAtMostNineSeconds() {
        val unknown = await("schoen", 1000)
        assertEquals("unbekannt", unknown.fehler)
        assertTrue(unknown.json, unknown.json.contains("\"werte\":[\"bereit\",\"frei\"]"))
        assertEquals("ungueltig", await("bereit", 10_000).fehler)
    }

    @Test
    fun lightNightAndGridSwitchLikeTheRailAndShowInTheStatus() {
        assertTrue(run("licht", "an").ok)
        assertEquals(LightMode.FLASH, engine.state.value.settings.light)
        assertTrue(run("status").json, run("status").json.contains("\"licht\":{\"art\":\"blitz\",\"an\":true},\"nachtautomatik\":false"))

        // Flash and auto night are one wish: night on turns the flash off, like the buttons.
        assertTrue(run("nachtautomatik", "wechseln").ok)
        assertEquals(LightMode.AUTO_NIGHT, engine.state.value.settings.light)
        assertTrue(run("nachtautomatik", "an").ok)
        assertEquals(LightMode.AUTO_NIGHT, engine.state.value.settings.light)

        assertTrue(run("raster", "an").ok)
        assertTrue(run("raster", "an").ok)
        assertTrue(vm.currentScreenState().showGrid)
        assertTrue(run("status").json.contains("\"raster\":true"))
        assertTrue(run("raster", "wechseln").ok)
        assertFalse(vm.currentScreenState().showGrid)

        assertEquals("unbekannt", run("licht", "hell").fehler)
    }

    @Test
    fun aLockedButtonSaysWhichModeLocksItAndChangesNothing() {
        run("modus", "nacht")
        val before = engine.state.value.settings.light

        val light = run("licht", "an")

        assertEquals("nicht-verfuegbar", light.fehler)
        assertTrue(light.json, light.json.contains("Licht ist im Modus Nacht gesperrt."))
        assertTrue(run("status").json.contains("\"licht\":null,\"nachtautomatik\":null"))
        assertEquals(before, engine.state.value.settings.light)
    }

    @Test
    fun zoomTakesOnlyTheStopsTheStatusLists() {
        assertTrue(run("status").json, run("status").json.contains("\"zoom\":1.0,\"zoomstufen\":[0.5,1.0,2.0,5.0]"))

        assertTrue(run("zoom", "2").ok)
        assertEquals(2f, engine.state.value.zoomRatio)
        assertTrue(run("zoom", "0.5").ok)
        assertEquals(0.5f, engine.state.value.zoomRatio)

        val between = run("zoom", "3")
        assertEquals("unbekannt", between.fehler)
        assertTrue(between.json, between.json.contains("\"werte\":[\"0.5\",\"1.0\""))
        assertEquals(0.5f, engine.state.value.zoomRatio)
    }

    @Test
    fun pauseOnlyWhileRecordingAVideo() {
        assertEquals("nicht-verfuegbar", run("pause", "an").fehler)

        run("modus", "video")
        run("ausloesen")
        assertTrue(run("pause", "an").ok)
        assertTrue(engine.state.value.isPaused)
        assertTrue(run("pause", "an").ok)
        assertTrue(engine.state.value.isPaused)
        assertTrue(run("pause", "wechseln").ok)
        assertFalse(engine.state.value.isPaused)
        assertTrue(engine.state.value.isRecording)
    }

    @Test
    fun thePauseTimerOnlyInAPauseAndItsCountdownCountsAsGoingOn() {
        run("modus", "video")
        run("ausloesen")
        assertEquals("nicht-verfuegbar", run("pausetimer", "3").fehler)
        run("pause", "an")
        assertTrue(run("pausetimer", "3").ok)
        assertTrue(run("status").json.contains("\"pausetimer\":3"))

        // „aus“ starts the countdown, a second „aus“ lets it run, „an“ cancels it like a tap.
        assertTrue(run("pause", "aus").ok)
        assertEquals(3, vm.currentScreenState().countdown)
        assertTrue(run("pause", "aus").ok)
        assertEquals(3, vm.currentScreenState().countdown)
        assertTrue(run("pause", "an").ok)
        assertNull(vm.currentScreenState().countdown)
        assertTrue(engine.state.value.isPaused)
        assertEquals(3, vm.currentScreenState().rail.pauseTimer)
    }

    @Test
    fun aToggleSeriesOfAnotherSwitchCountsWhatTheScreenTook() {
        val answer = series("raster", "wechseln", times = 3)

        assertTrue(answer.json, answer.json.contains("\"angenommen\":3,\"verschluckt\":0"))
        assertTrue(vm.currentScreenState().showGrid)
    }

    @Test
    fun nothingRunsAndFreeWhenIdle() {
        val status = run("status").json

        assertTrue(status, status.contains("\"pausiert\":false,\"foto\":null,\"beschaeftigt\":[],\"fortschritt\":null,\"frei\":true,\"bereit\":true"))
        assertTrue(await("frei", 5000).ok)
    }

    @Test
    fun theCountdownIsBusyAndWaitForFreeWaitsWhileReadyDoesNot() {
        run("timer", "3")
        run("ausloesen")
        assertEquals(3, vm.currentScreenState().countdown)

        assertTrue(run("status").json, run("status").json.contains("\"beschaeftigt\":[\"countdown\"],\"fortschritt\":null,\"frei\":false"))
        assertTrue(await("bereit", 300).ok)
        assertEquals("zeitueberschreitung", await("frei", 300).fehler)
    }

    @Test
    fun aNightPhotoIsReadyButNotFreeWithItsProgress() {
        // The Pixel case (#191): the shutter stays enabled through a night photo, mode bar and switch are gone.
        val night = FakeCameraEngine(
            FakeCameraEngine.DEFAULT_CAPABILITIES,
            CameraUiState(binding = BindingStatus.BOUND, photosInProgress = 1, nightCaptureRunning = true, captureProgress = 40),
        )
        val shooting = CameraViewModel(night)
        val allowed = PermissionCheck(granted = true, showRationale = false)
        shooting.onPermissionsChecked(allowed, allowed, afterRequest = false)
        val control = AgentControl(shooting)

        val status = control.handle("status", null).json

        assertTrue(status, status.contains("\"beschaeftigt\":[\"nachtfoto\"],\"fortschritt\":40,\"frei\":false,\"bereit\":true"))
        assertEquals("zeitueberschreitung", await("frei", 300, control).fehler)
        assertEquals("nicht-verfuegbar", control.handle("modus", "video").fehler)
        // The shutter cancels the night photo instead of saving it.
        assertTrue(control.handle("ausloesen", null).ok)
        assertFalse(night.state.value.nightCaptureRunning)
    }

    @Test
    fun theStrengthTakesTheChipsOfSlowMotionAndTimeLapse() {
        assertEquals("nicht-verfuegbar", run("staerke", "8").fehler)

        run("modus", "zeitlupe")
        assertTrue(run("status").json, run("status").json.contains("\"staerke\":{\"wert\":4,\"werte\":[4,8]}"))
        assertTrue(run("staerke", "4").ok)
        assertEquals(120, engine.state.value.slowMotionFps)

        run("modus", "zeitraffer")
        val factor = engine.state.value.timeLapseFactor
        val other = vm.currentScreenState().timeLapseFactors.first { it.toDouble() != factor }
        assertTrue(run("staerke", other.toString()).ok)
        assertEquals(other.toDouble(), engine.state.value.timeLapseFactor, 0.0)
        assertEquals("unbekannt", run("staerke", "7").fehler)
    }

    @Test
    fun aTimeLapseEndsAfterARecordingTimeOrAVideoLength() {
        assertEquals("nicht-verfuegbar", run("aufnahmedauer", "300").fehler)
        assertTrue(run("status").json.contains("\"laenge\":null"))

        run("modus", "zeitraffer")
        run("staerke", "30")
        assertTrue(run("status").json, run("status").json.contains("\"laenge\":{\"aufnahmedauer\":null,\"videolaenge\":null,\"gesetzt\":null}"))
        assertTrue(run("aufnahmedauer", "300").ok)
        assertTrue(run("status").json, run("status").json.contains("\"laenge\":{\"aufnahmedauer\":300.0,\"videolaenge\":10.0,\"gesetzt\":\"aufnahmedauer\"}"))
        assertTrue(run("videolaenge", "20").ok)
        assertTrue(run("status").json, run("status").json.contains("\"laenge\":{\"aufnahmedauer\":600.0,\"videolaenge\":20.0,\"gesetzt\":\"videolaenge\"}"))
        assertEquals("unbekannt", run("videolaenge", "7").fehler)
        assertTrue(run("videolaenge", "unbegrenzt").ok)
        assertTrue(run("status").json.contains("\"gesetzt\":null"))

        // Automatic speed: both times count, no limit is not among them.
        assertTrue(run("staerke", "auto").ok)
        assertTrue(run("aufnahmedauer", "420").ok)
        assertTrue(run("videolaenge", "25").ok)
        assertTrue(run("status").json, run("status").json.contains("\"laenge\":{\"aufnahmedauer\":420.0,\"videolaenge\":25.0,\"gesetzt\":\"beide\"}"))
        assertTrue(run("status").json, run("status").json.contains("\"staerke\":{\"wert\":16.8,\"auto\":true,"))
        assertEquals("nicht-verfuegbar", run("aufnahmedauer", "unbegrenzt").fehler)
        assertEquals("nicht-verfuegbar", run("videolaenge", "300").fehler)
        assertTrue(run("staerke", "30").ok)
        assertTrue(run("status").json, run("status").json.contains("\"staerke\":{\"wert\":30,\"auto\":false,"))
    }

    @Test
    fun brightnessAndWarmthLikeTheSlidersAndTheBadgeResetsBoth() {
        assertTrue(run("status").json, run("status").json.contains("\"helligkeit\":{\"wert\":0,\"min\":-12,\"max\":12},\"warm\":0.0"))

        assertTrue(run("helligkeit", "6").ok)
        assertTrue(run("warm", "0.5").ok)
        assertEquals("ungueltig", run("helligkeit", "13").fehler)
        assertEquals("ungueltig", run("warm", "2").fehler)
        assertTrue(run("status").json, run("status").json.contains("\"helligkeit\":{\"wert\":6,"))
        assertTrue(run("status").json.contains("\"warm\":0.5"))

        assertTrue(run("zuruecksetzen").ok)
        assertTrue(run("status").json, run("status").json.contains("\"helligkeit\":{\"wert\":0,"))
        assertTrue(run("zuruecksetzen").ok)

        // Night takes no manual white balance.
        run("modus", "nacht")
        assertEquals("nicht-verfuegbar", run("warm", "0.5").fehler)
    }

    @Test
    fun settingsRowsByTheNamesTheStatusShows() {
        assertTrue(run("status").json, run("status").json.contains("\"einstellungen\":{\"seitenverhaeltnis\":{\"wert\":\"4:3\",\"werte\":[\"4:3\",\"16:9\"]},\"fotoaufloesung\":{\"wert\":\"12mp\",\"werte\":[\"12mp\",\"8mp\"]}}"))
        assertTrue(run("fotoaufloesung", "8mp").ok)
        assertEquals(PhotoResolution.SAVING, engine.state.value.settings.photoResolution)
        assertTrue(run("seitenverhaeltnis", "16:9").ok)
        assertEquals(PhotoAspect.RATIO_16_9, engine.state.value.settings.photoAspect)
        assertEquals("nicht-verfuegbar", run("aufloesung", "uhd").fehler)

        run("modus", "video")
        assertTrue(run("aufloesung", "uhd").ok)
        assertEquals(VideoQuality.UHD, engine.state.value.settings.videoQuality)
        val unknown = run("aufloesung", "hd")
        assertEquals("unbekannt", unknown.fehler)
        assertTrue(unknown.json, unknown.json.contains("\"werte\":[\"fhd\",\"uhd\"]"))
    }

    @Test
    fun theLastCaptureShowsInTheStatusWithItsNumber() {
        assertTrue(run("status").json.contains("\"letztes\":null"))

        run("ausloesen")

        val status = run("status").json
        val nr = engine.state.value.resultSeq
        assertTrue(status, status.contains("\"letztes\":{\"ok\":true,\"art\":\"foto\",\"uri\":\"content://fake/photo/1\",\"filmchen\":null,\"abbruch\":null,\"nr\":$nr}"))
    }

    @Test
    fun aFailedCaptureShowsItsError() {
        engine.nextFailure = de.falkloewert.cameraapp.core.camera.CameraError(CameraErrorCode.CAPTURE_FAILED, "boom")

        run("ausloesen")

        assertTrue(run("status").json, run("status").json.contains("\"letztes\":{\"ok\":false,\"fehler\":{\"code\":\"CAPTURE_FAILED\",\"text\":\"boom\"}"))
    }

    @Test
    fun nightModeShowsThatTheNextPhotoIsANightPhoto() {
        assertTrue(run("status").json, run("status").json.contains("\"nachtaktiv\":false"))

        run("modus", "nacht")

        assertTrue(run("status").json, run("status").json.contains("\"nachtaktiv\":true"))
    }

    @Test
    fun withoutABoundCameraTheSlidersAreGoneInStatusAndCommand() {
        // Rebinding: the last bind's ranges are still there, but no slider shows.
        val rebinding = CameraViewModel(
            FakeCameraEngine(
                initialState = CameraUiState(binding = BindingStatus.BINDING, warmthAvailable = true, exposureRange = FakeCameraEngine.EXPOSURE_RANGE),
            ),
        )
        val allowed = PermissionCheck(granted = true, showRationale = false)
        rebinding.onPermissionsChecked(allowed, allowed, afterRequest = false)
        val unbound = AgentControl(rebinding)

        assertTrue(unbound.status(), unbound.status().contains("\"helligkeit\":null,\"warm\":null"))
        assertEquals("nicht-verfuegbar", unbound.handle("helligkeit", "1").fehler)
        assertEquals("nicht-verfuegbar", unbound.handle("warm", "0.5").fehler)
    }

    @Test
    fun withoutFilmchenTheirCommandsSaySo() {
        assertEquals("nicht-verfuegbar", run("filmchen", "neu").fehler)
        assertEquals("nicht-verfuegbar", run("seite", "filmchen-liste").fehler)
    }

    @Test
    fun filmchenOnTakesTheLastOneAndOffAndNewWork() {
        val io = UnconfinedTestDispatcher()
        val media = object : FilmchenMedia {
            override suspend fun scan(): List<ScannedClip> = emptyList()
            override suspend fun clipsInFilmchen(): Set<String> = emptySet()
            override suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean) = emptyList<String>()
            override suspend fun copyToAlbum(uri: String, photo: Boolean) = false
        }
        val withFilmchen = CameraViewModel(
            engine,
            filmchenFactory = { scope -> FilmchenController(engine, FilmchenStore(dir.newFolder("filmchen")), media, scope, io = io) },
        )
        val allowed = PermissionCheck(granted = true, showRationale = false)
        withFilmchen.onPermissionsChecked(allowed, allowed, afterRequest = false)
        withFilmchen.bind(Preview.SurfaceProvider { }, NoLifecycle)
        val control = AgentControl(withFilmchen)

        // First "an" starts a new Filmchen; a photo creates it.
        assertTrue(control.handle("filmchen", "an").ok)
        assertTrue(withFilmchen.filmchen!!.state.value.target.enabled)
        assertTrue(control.handle("ausloesen", null).ok)
        val folder = withFilmchen.filmchen!!.state.value.active!!.folder

        // Off, then "an" picks that same Filmchen again; "neu" clears the folder; unknown lists "an".
        assertTrue(control.handle("filmchen", "aus").ok)
        assertFalse(withFilmchen.filmchen!!.state.value.target.enabled)
        assertTrue(control.handle("filmchen", "an").ok)
        assertEquals(folder, withFilmchen.filmchen!!.state.value.active?.folder)
        assertTrue(control.handle("filmchen", "neu").ok)
        assertNull(withFilmchen.filmchen!!.state.value.target.folder)
        val bad = control.handle("filmchen", "vielleicht")
        assertEquals("unbekannt", bad.fehler)
        assertTrue(bad.json, bad.json.contains("\"werte\":[\"aus\",\"an\",\"neu\""))
    }

    @Test
    fun jsonNestsMaps() {
        assertEquals("{\"a\":{\"b\":1,\"c\":null},\"f\":[0.5]}", json("a" to mapOf("b" to 1, "c" to null), "f" to listOf(0.5f)))
    }
}
