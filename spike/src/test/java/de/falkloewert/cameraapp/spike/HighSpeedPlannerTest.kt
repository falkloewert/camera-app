package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.camera.HighSpeedPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighSpeedPlannerTest {

    @Test
    fun preferredQualitiesComeFirstThenTheRest() {
        assertEquals(
            listOf("FHD", "HD", "UHD"),
            HighSpeedPlanner.orderQualities(listOf("UHD", "HD", "FHD"), listOf("FHD", "HD")),
        )
    }

    @Test
    fun unsupportedPreferredQualitiesAreSkipped() {
        assertEquals(listOf("HD"), HighSpeedPlanner.orderQualities(listOf("HD"), listOf("FHD", "HD")))
    }

    @Test
    fun noSupportedQualitiesMeansNoCandidates() {
        assertTrue(HighSpeedPlanner.orderQualities(emptyList<String>(), listOf("FHD")).isEmpty())
    }
}
