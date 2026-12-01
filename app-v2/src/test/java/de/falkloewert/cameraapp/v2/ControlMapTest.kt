package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.CaptureMode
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
        assertEquals(CaptureMode.entries.toList(), ControlMap.entries.map { it.mode }.sortedBy { it.ordinal })
    }

    @Test
    fun everyWorldHasAModeAndPhotoAndVideoLeadTheirWorld() {
        assertEquals(CaptureMode.PHOTO, ControlMap.modes(CaptureWorld.PHOTO).first())
        assertEquals(CaptureMode.VIDEO, ControlMap.modes(CaptureWorld.VIDEO).first())
    }

    @Test
    fun theMapMatchesWhatTheCameraSessionsCanDo() {
        // A tick where the session cannot deliver would make the map lie: the screen would show nothing.
        val camera = FakeCameraEngine.DEFAULT_CAPABILITIES.forFacing(LensFacing.BACK)
        for (mode in CaptureMode.entries) {
            assertEquals(
                "warmth in $mode",
                CameraStateReducer.warmthSupported(mode, nightSession = false, camera = camera),
                ControlMap.allows(mode, Control.WARMTH),
            )
        }
        // Night is a photo processing; the mode strengths belong to their own mode.
        assertEquals(CaptureMode.PHOTO, ControlMap.entries.single { Control.NIGHT in it.controls }.mode)
        assertEquals(CaptureMode.SLOW_MOTION, ControlMap.entries.single { Control.SLOW_MOTION_RATE in it.controls }.mode)
        assertEquals(CaptureMode.TIME_LAPSE, ControlMap.entries.single { Control.TIME_LAPSE_FACTOR in it.controls }.mode)
        // High-speed and time-lapse clips carry no sound.
        assertEquals(CaptureMode.VIDEO, ControlMap.entries.single { Control.MIC_HINT in it.controls }.mode)
        // Timer, frame and light belong to the photo capture, the torch to the video modes; slow motion records
        // its own high-speed quality.
        for (control in listOf(Control.TIMER, Control.PHOTO_ASPECT, Control.LIGHT)) {
            assertEquals("$control", CaptureMode.PHOTO, ControlMap.entries.single { control in it.controls }.mode)
        }
        assertEquals(ControlMap.modes(CaptureWorld.VIDEO), ControlMap.entries.filter { Control.TORCH in it.controls }.map { it.mode })
        assertEquals(
            listOf(CaptureMode.VIDEO, CaptureMode.TIME_LAPSE),
            ControlMap.entries.filter { Control.VIDEO_QUALITY in it.controls }.map { it.mode },
        )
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
