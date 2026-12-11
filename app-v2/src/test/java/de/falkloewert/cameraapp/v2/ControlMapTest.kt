package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private const val START = "<!-- control-map:start -->"
private const val END = "<!-- control-map:end -->"

class ControlMapTest {

    @Test
    fun everyModeHasExactlyOneEntry() {
        assertEquals(ScreenMode.entries.toList(), ControlMap.entries.map { it.mode }.sortedBy { it.ordinal })
    }

    @Test
    fun everyWorldHasAModeAndPhotoAndVideoLeadTheirWorld() {
        assertEquals(ScreenMode.PHOTO, ControlMap.modes(CaptureWorld.PHOTO).first())
        assertEquals(ScreenMode.VIDEO, ControlMap.modes(CaptureWorld.VIDEO).first())
        // The dual camera sits in both worlds, right after photo and video (Falk 2026-12-01).
        assertEquals(ScreenMode.DUAL_PHOTO, ControlMap.modes(CaptureWorld.PHOTO)[1])
        assertEquals(ScreenMode.DUAL_VIDEO, ControlMap.modes(CaptureWorld.VIDEO)[1])
        for (mode in ScreenMode.entries) {
            assertEquals("$mode", ControlMap.world(ScreenMode.of(mode.capture, dual = false)), ControlMap.world(mode))
        }
    }

    @Test
    fun theMapMatchesWhatTheCameraSessionsCanDo() {
        // A tick where the session cannot deliver would make the map lie: the screen would show nothing.
        // The dual camera binds no manual white balance (see CameraXEngine.bindDual).
        val camera = FakeCameraEngine.DEFAULT_CAPABILITIES.forFacing(LensFacing.BACK)
        for (mode in ScreenMode.entries) {
            assertEquals(
                "warmth in $mode",
                !mode.dual && CameraStateReducer.warmthSupported(mode.capture, nightSession = false, camera = camera),
                ControlMap.allows(mode, Control.WARMTH),
            )
        }
        fun modesWith(control: Control) = ControlMap.entries.filter { control in it.controls }.map { it.mode }
        // Night is a single camera's session (photo extension or night video, CameraStateReducer.nightActive); slow
        // motion and time lapse keep their frame rates. The strengths belong to their mode.
        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.VIDEO), modesWith(Control.NIGHT))
        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.VIDEO), modesWith(Control.LIGHT))
        assertEquals(listOf(ScreenMode.SLOW_MOTION), modesWith(Control.SLOW_MOTION_RATE))
        assertEquals(listOf(ScreenMode.TIME_LAPSE), modesWith(Control.TIME_LAPSE_FACTOR))
        // High-speed and time-lapse clips carry no sound.
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO), modesWith(Control.MIC_HINT))
        // Every capture can go into a Filmchen, the engine's capture folder applies to photos and recordings alike.
        assertEquals(ScreenMode.entries.toList(), modesWith(Control.FILMCHEN))
        // Only the engine's VIDEO recording pauses (CameraStateReducer: PauseRecording).
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO), modesWith(Control.PAUSE))
        // Timer and frame belong to the photo world, the torch to the video world; slow motion and the dual camera
        // record their own quality.
        for (control in listOf(Control.TIMER, Control.PHOTO_ASPECT)) {
            assertEquals("$control", ControlMap.modes(CaptureWorld.PHOTO), modesWith(control))
        }
        assertEquals(ControlMap.modes(CaptureWorld.VIDEO), modesWith(Control.TORCH))
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.TIME_LAPSE), modesWith(Control.VIDEO_QUALITY))
        // Handle and arrows sit on the selfie bubble, which only the dual camera has.
        for (control in listOf(Control.BUBBLE_SIZE, Control.BUBBLE_LOOK)) {
            assertEquals("$control", listOf(ScreenMode.DUAL_PHOTO, ScreenMode.DUAL_VIDEO), modesWith(control))
        }
        // Every mode can open the sheet.
        assertTrue(ControlMap.entries.all { Control.SETTINGS in it.controls })
    }

    @Test
    fun designSystemCarriesTheSameTable() {
        // Unit tests run in the module directory.
        val doc = File("../docs/DESIGN-SYSTEM.md").readText().replace("\r\n", "\n")
        assertTrue("table markers missing in DESIGN-SYSTEM.md", START in doc && END in doc)
        val table = doc.substringAfter("$START\n").substringBefore(END)
        assertEquals(
            "docs/DESIGN-SYSTEM.md §6.5a differs from ControlMap; copy ControlMap.markdownTable() there",
            ControlMap.markdownTable(),
            table,
        )
    }
}
