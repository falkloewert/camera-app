package de.falkloewert.cameraapp.v2

import org.junit.Assert.*
import org.junit.Test

class ZoomTrialPolicyTest {
    @Test fun overviewThresholdsAndFrame() {
        val wide = TrialZoom().at(13.99f)
        assertFalse(wide.at(14.99f).overview)
        val active = wide.at(15f)
        assertTrue(active.overview)
        assertTrue(active.at(14f).overview)
        assertEquals(.8f, active.frameFraction, .001f)
        assertEquals(.4f, active.at(30f).frameFraction, .001f)
    }

    @Test fun warmOrStalledStaysOff() {
        val stopped = TrialZoom().stopOverview()
        assertFalse(stopped.overview)
        assertFalse(stopped.at(5f).at(30f).overview)
    }

    @Test fun shutterRequiresFreshMainResult() {
        assertTrue(readyForPhoto(30f, 30f, true, true, 50))
        assertTrue(readyForPhoto(20f, 19.95f, true, true, 50))
        assertFalse(readyForPhoto(20f, 19.5f, true, true, 50))
        assertFalse(readyForPhoto(30f, 12f, true, true, 50))
        assertFalse(readyForPhoto(30f, null, true, true, 50))
        assertFalse(readyForPhoto(30f, 30f, false, true, 50))
        assertFalse(readyForPhoto(30f, 30f, true, false, 50))
        assertFalse(readyForPhoto(30f, 30f, true, true, 301))
    }

    @Test fun exposureRequiresTimeAndSamples() {
        val exposure = ExposureWindow()
        for (i in 0..4) assertFalse(exposure.settled(50L * i, 1000, 100))
        assertTrue(exposure.settled(250, 1040, 102))
        assertFalse(exposure.settled(300, 1100, 100))
        assertFalse(exposure.settled(600, 1100, 100))
    }

    @Test fun missingOrChangingReadingsRestartTheWindow() {
        val exposure = ExposureWindow()
        for (i in 0..3) assertFalse(exposure.settled(100L * i, 1000, 100))
        assertFalse(exposure.settled(400, 1000, 120))
        assertFalse(exposure.settled(500, null, 120))
        assertFalse(exposure.settled(600, 1000, 120))
    }

    @Test fun portraitFocusCoordinates() {
        assertEquals(.75f to .75f, sensorPoint(.25f, .75f, 90))
        assertEquals(.25f to .25f, sensorPoint(.25f, .75f, 270))
    }
}
