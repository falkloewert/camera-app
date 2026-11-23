package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.camera.HighSpeedAttempt
import de.falkloewert.cameraapp.spike.camera.HighSpeedPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighSpeedPlannerTest {

    @Test
    fun preferredQualitiesComeFirstEachWithPreviewThenVideoOnly() {
        val attempts = HighSpeedPlanner.orderAttempts(
            supported = listOf("UHD", "HD", "FHD"),
            preferred = listOf("FHD", "HD"),
        )
        assertEquals(
            listOf(
                HighSpeedAttempt("FHD", true),
                HighSpeedAttempt("FHD", false),
                HighSpeedAttempt("HD", true),
                HighSpeedAttempt("HD", false),
                HighSpeedAttempt("UHD", true),
                HighSpeedAttempt("UHD", false),
            ),
            attempts,
        )
    }

    @Test
    fun unsupportedPreferredQualitiesAreSkipped() {
        val attempts = HighSpeedPlanner.orderAttempts(listOf("HD"), listOf("FHD", "HD"))
        assertEquals(listOf(HighSpeedAttempt("HD", true), HighSpeedAttempt("HD", false)), attempts)
    }

    @Test
    fun noSupportedQualitiesMeansNoAttempts() {
        assertTrue(HighSpeedPlanner.orderAttempts(emptyList<String>(), listOf("FHD")).isEmpty())
    }
}
