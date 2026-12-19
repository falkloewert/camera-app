package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Test

class NightSettingTest {
    @Test
    fun theInfoPillNamesTheReferenceLimitOfAutoAndMax() {
        assertEquals(3, nightLimitSeconds(NightSetting.AUTO))
        assertEquals(6, nightLimitSeconds(NightSetting.MAX))
    }

    @Test
    fun thePillOffersOffAutoMaxAndAstroInThisOrder() {
        assertEquals(
            listOf(NightSetting.OFF, NightSetting.AUTO, NightSetting.MAX, NightSetting.ASTRO),
            NIGHT_CHOICES,
        )
    }

    @Test
    fun dragAndTapMapThePillPositionToItsCells() {
        val cell = 48f
        for (x in listOf(-20f, 0f, 47.9f)) assertEquals(0, nightCellIndex(x, cell))
        for (x in listOf(48f, 70f, 95.9f)) assertEquals(1, nightCellIndex(x, cell))
        for (x in listOf(96f, 120f, 143.9f)) assertEquals(2, nightCellIndex(x, cell))
        for (x in listOf(144f, 180f, 500f)) assertEquals(3, nightCellIndex(x, cell))
        assertEquals(0, nightCellIndex(100f, 0f))
    }
}
