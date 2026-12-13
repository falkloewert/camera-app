package de.falkloewert.cameraapp.v2

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpButtonTest {

    @Test
    fun theRailStays8dpUnderABandOfAtLeast40dp() {
        for (band in listOf(40.dp, 44.dp, 52.dp, 80.dp)) assertEquals("$band", band + 8.dp, railTop(band))
    }

    @Test
    fun theQuestionMarkSitsCenteredInTheBandAndNeverReachesTheRail() {
        for (band in listOf(0.dp, 12.dp, 24.dp, 32.dp, 40.dp, 52.dp)) {
            val top = helpButtonTop(band)
            if (band >= 24.dp) assertEquals("$band centered", band / 2, top + 24.dp)
            assertTrue("$band: at most a quarter above the screen", top >= -12.dp)
            assertTrue("$band: 4 dp to the rail", top + 48.dp + 4.dp <= railTop(band))
        }
    }
}
