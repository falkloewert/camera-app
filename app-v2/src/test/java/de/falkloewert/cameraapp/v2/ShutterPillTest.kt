package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one pill above the shutter (#374): what it is, and what counts as the same content. */
class ShutterPillTest {
    private val photo = CameraUiState(
        binding = BindingStatus.BOUND, mode = CaptureMode.PHOTO, zoomRange = ZoomRange(0.5f, 30f),
        exposureRange = ExposureRange(-6, 3, 0.5f), exposureEv = -1f, warmthAvailable = true, warmth = 0.25f,
    )
    private fun pill(engine: CameraUiState, open: Boolean, tile: Control?) =
        shutterPill(buildScreenState(engine, FakeCameraEngine.DEFAULT_CAPABILITIES, LocalState()), open, tile)

    @Test fun theOpenSheetDecidesWhatItIs() {
        assertTrue(pill(photo, open = false, tile = Control.PRO_BRIGHTNESS) is ShutterPill.Zoom)
        assertEquals("\u22121.0 EV", (pill(photo, true, Control.PRO_BRIGHTNESS) as ShutterPill.Ruler).text)
        assertEquals("+25 %", (pill(photo, true, Control.PRO_WARMTH) as ShutterPill.Ruler).text)
        assertTrue(pill(photo, true, Control.PRO_NIGHT) is ShutterPill.Night)
        assertTrue(pill(photo.copy(mode = CaptureMode.SLOW_MOTION), true, Control.PRO_SPEED) is ShutterPill.Speed)
        val lapse = photo.copy(mode = CaptureMode.TIME_LAPSE)
        for (dial in LapseDial.entries) {
            assertEquals(dial, (pill(lapse, true, dial.tile) as ShutterPill.Lapse).dial)
            assertNull(pill(lapse.copy(isRecording = true), true, dial.tile))
        }
    }

    @Test fun aNewZoomOrSliderKeepsTheContentAndOtherStopsDoNot() {
        val zoom = checkNotNull(pill(photo, false, null))
        assertEquals(zoom.key, pill(photo.copy(zoomRatio = 1.7f), false, null)?.key)
        assertNotEquals(zoom.key, ShutterPill.Zoom((zoom as ShutterPill.Zoom).chips.drop(1)).key)
        assertEquals(pill(photo, true, Control.PRO_BRIGHTNESS)?.key, pill(photo, true, Control.PRO_WARMTH)?.key)
        assertNotEquals(zoom.key, pill(photo, true, Control.PRO_WARMTH)?.key)
    }

    @Test fun aRebindLeavesNoRulerSoTheSlotHoldsTheLastOne() {
        assertNull(pill(photo.copy(binding = BindingStatus.BINDING), true, Control.PRO_BRIGHTNESS))
    }

    @Test fun theScaleFollowsTheFingerBetweenTwoSteps() {
        val ruler = RulerValue(Control.PRO_WARMTH, 10, -20, 20)
        assertEquals(10f, ruler.dragTo(0f), 0.001f)
        assertTrue(ruler.dragTo(0.3f) > 10f && ruler.dragTo(0.3f) < 11f)
        assertEquals(20f, ruler.dragTo(100f), 0.001f)
    }
}
