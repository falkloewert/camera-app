package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.CaptureMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    fun controlsOnlyWhereTheSessionCanHaveThem() {
        // The high-speed session takes no manual white balance; time lapse and slow motion record no sound.
        assertFalse(ControlMap.allows(CaptureMode.SLOW_MOTION, Control.WARMTH))
        assertFalse(ControlMap.allows(CaptureMode.SLOW_MOTION, Control.MIC_HINT))
        assertFalse(ControlMap.allows(CaptureMode.TIME_LAPSE, Control.MIC_HINT))
        // Mode-specific strengths stay in their mode.
        assertTrue(ControlMap.entries.single { Control.NIGHT in it.controls }.mode == CaptureMode.PHOTO)
        assertTrue(ControlMap.entries.single { Control.SLOW_MOTION_RATE in it.controls }.mode == CaptureMode.SLOW_MOTION)
        assertTrue(ControlMap.entries.single { Control.TIME_LAPSE_FACTOR in it.controls }.mode == CaptureMode.TIME_LAPSE)
    }

    @Test
    fun designSystemCarriesTheSameTable() {
        // Unit tests run in the module directory.
        val doc = File("../docs/DESIGN-SYSTEM.md").readText()
        val table = doc.substringAfter("<!-- control-map:start -->\n").substringBefore("<!-- control-map:end -->")
        assertEquals(
            "docs/DESIGN-SYSTEM.md §6.5a differs from ControlMap; copy ControlMap.markdownTable() there",
            ControlMap.markdownTable(),
            table,
        )
    }
}
