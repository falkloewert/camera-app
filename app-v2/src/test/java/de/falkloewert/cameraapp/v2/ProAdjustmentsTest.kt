package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.PreviewReading
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProAdjustmentsTest {
    private val photo = CameraUiState(binding = BindingStatus.BOUND)
    private fun screen(engine: CameraUiState = photo, countdown: Int? = null) =
        buildScreenState(engine, FakeCameraEngine.DEFAULT_CAPABILITIES, LocalState(countdown = countdown))

    @Test fun onlyPlainPhotoGetsTheSlotAndNightWins() {
        assertTrue(screen().canOpenPro)
        assertNull(screen().nightPill)
        assertFalse(screen(countdown = 2).canOpenPro)
        assertFalse(screen(photo.copy(nightCaptureRunning = true)).canOpenPro)
        val switching = screen(photo.copy(binding = BindingStatus.BINDING))
        assertTrue(switching.photoDockBinding)
        assertFalse(switching.canOpenPro)
        // Coming from pano nothing is bound yet: the Regler is there from the first frame.
        assertTrue(screen(photo.copy(binding = BindingStatus.UNBOUND)).photoDockBinding)
        assertFalse(screen().photoDockBinding)
        assertTrue(switching.proSheetAllowed)
        assertNull(screen(photo.copy(boundNight = true), countdown = 2).nightPill)
        assertFalse(screen(photo.copy(dual = true)).canOpenPro)
        // Night mode opens the sheet from the night pill (#218); still not during binding or a running shot, but it stays open.
        val night = screen(photo.copy(nightMode = true, boundNight = true))
        assertTrue(night.canOpenPro)
        assertEquals(NightPillTap.OPEN_PANEL, night.nightPill?.tap)
        assertFalse(night.nightPill!!.auto)
        assertFalse(screen(photo.copy(nightMode = true, binding = BindingStatus.BINDING)).canOpenPro)
        assertTrue(screen(photo.copy(nightMode = true, binding = BindingStatus.BINDING)).proSheetAllowed)
        assertFalse(screen(photo.copy(nightMode = true, nightCaptureRunning = true, photosInProgress = 1)).canOpenPro)
        // Auto night in the dark: the moon+A pill opens the night sheet too, also the sliders sheet opens now.
        val dark = screen(photo.copy(boundNight = true))
        assertNotNull(dark.nightPill)
        assertTrue(dark.nightPill!!.auto)
        assertEquals(NightPillTap.OPEN_PANEL, dark.nightPill?.tap)
        assertTrue(dark.canOpenPro)
        assertTrue(dark.proSheetAllowed)
        for (mode in CaptureMode.entries - CaptureMode.PHOTO) assertFalse(screen(photo.copy(mode = mode)).canOpenPro)
    }

    @Test fun nightChoiceFollowsAutoNightAndNightModeAndPanelStartsOnTheRequestedTile() {
        // Default light wish is auto night: the night tile shows with Auto, also in a bright scene.
        assertEquals(NightSetting.AUTO, screen().nightChoice)
        assertEquals(NightSetting.MAX, screen(photo.copy(nightMode = true)).nightChoice)
        assertEquals(NightSetting.ASTRO, screen(photo.copy(astroMode = true)).nightChoice)
        assertNull(screen(photo.copy(settings = CaptureSettings(light = LightMode.OFF))).nightChoice)
        assertNull(screen(photo.copy(dual = true)).nightChoice)
        assertEquals(Control.PRO_BRIGHTNESS, ProPanelState().selected)
        assertEquals(Control.PRO_NIGHT, ProPanelState(Control.PRO_NIGHT).selected)
    }

    @Test fun tilesUseOnlyTheBoundCamerasValues() {
        val camera = photo.copy(exposureRange = ExposureRange(-6, 3, 0.5f), exposureEv = -1f, warmthAvailable = true, warmth = 0.25f)
        val state = screen(camera)
        assertEquals(listOf(Control.PRO_BRIGHTNESS, Control.PRO_WARMTH), proTiles.filter { state.ruler(it) != null })
        assertEquals(RulerValue(Control.PRO_BRIGHTNESS, -2, -4, 3), state.ruler(Control.PRO_BRIGHTNESS))
        assertEquals(RulerValue(Control.PRO_WARMTH, 5, -20, 20), state.ruler(Control.PRO_WARMTH))
        assertNull(screen(camera.copy(warmthAvailable = false)).ruler(Control.PRO_WARMTH))
        assertNull(screen(camera.copy(exposureRange = null)).ruler(Control.PRO_BRIGHTNESS))
        assertNull(screen(camera, countdown = 1).ruler(Control.PRO_BRIGHTNESS))
        assertEquals(setOf(Control.PRO_FOCUS, Control.PRO_ISO, Control.PRO_SHUTTER), ControlMap.entry(ScreenMode.PHOTO).upcoming)
    }

    @Test fun dragResumesWithoutJumpAndSnapsToZeroEvenOnAsymmetricRanges() {
        val ruler = RulerValue(Control.PRO_BRIGHTNESS, 0, -12, 6)
        for (step in ruler.min..ruler.max) {
            val current = ruler.copy(step = step)
            assertEquals(step, current.drag(0f))
            assertEquals(-12, current.drag(-100f))
            assertEquals(6, current.drag(100f))
        }
        assertEquals(0, ruler.drag(-1.3f))
        assertEquals(0, ruler.drag(0.7f))
    }

    @Test fun resetNeedsTwoTapsAndCanBeCancelled() {
        val panel = ProPanelState()
        var resets = 0
        panel.tapReset { resets++ }
        assertTrue(panel.confirming)
        panel.confirming = false
        panel.tapReset { resets++ }
        assertEquals(0, resets)
        panel.tapReset { resets++ }
        assertEquals(1, resets)
        assertFalse(panel.confirming)
    }

    @Test fun valuesReadTheSameEverywhereWithOneDecimalOrPercentAndARealMinus() {
        assertEquals("0", exposureText(null, Locale.GERMANY))
        assertEquals("+0,3 EV", exposureText(1f / 3, Locale.GERMANY))
        assertEquals("\u22120,7 EV", exposureText(-2f / 3, Locale.GERMANY))
        assertEquals("\u22121.0 EV", exposureText(-1f, Locale.US))
        // The Pixel steps by 1/6 EV: every step within an EV keeps its own text. Both directions round alike.
        assertEquals(6, (1..6).map { exposureText(it / 6f, Locale.GERMANY) }.toSet().size)
        assertEquals("+0,3 EV", exposureText(0.25f, Locale.GERMANY))
        assertEquals("\u22120,3 EV", exposureText(-0.25f, Locale.GERMANY))
        assertEquals("0", warmthText(0f))
        assertEquals("+50 %", warmthText(0.5f))
        assertEquals("\u22125 %", warmthText(-1f / WARMTH_STEPS))
        assertEquals(WARMTH_STEPS, (1..WARMTH_STEPS).map { warmthText(it.toFloat() / WARMTH_STEPS) }.toSet().size)
    }

    @Test fun theBadgeShowsOnlyTheDirection() {
        assertEquals("+", adjustmentSign(1f / 6))
        assertEquals("\u2212", adjustmentSign(-2f))
    }

    @Test fun previewOnlyDisplaysRealSegmentsAndMarksAutomaticExposure() {
        assertEquals("", PreviewReading().infoLine())
        assertEquals("", PreviewReading(aperture = Float.NaN, exposureNs = 0, iso = -1).infoLine())
        assertEquals("ISO 160", PreviewReading(iso = 160).infoLine())
        val frame = PreviewReading(6.9f, 1.68f, true, 0f, 26_315_789L, 2264, true)
        assertEquals("6,9 mm ƒ/1,68  ·  AF  ·  1/38 s A  ·  ISO 2264 A", frame.infoLine(Locale.GERMANY))
        assertEquals("∞  ·  1,5 s", PreviewReading(focusDiopters = 0f, exposureNs = 1_500_000_000L).infoLine(Locale.GERMANY))
    }
}
