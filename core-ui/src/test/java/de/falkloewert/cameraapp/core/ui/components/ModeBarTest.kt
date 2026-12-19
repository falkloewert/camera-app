package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ModeBarTest {
    private val widths = listOf(64, 112, 80)

    @Test
    fun pillWidthIsContinuousWhenThePagerSwitchesTheNearestPage() {
        assertEquals(76f, modeLabelWidth(widths, 0, 0.25f), 0f)
        assertEquals(88f, modeLabelWidth(widths, 0, 0.5f), 0f)
        assertEquals(88f, modeLabelWidth(widths, 1, -0.5f), 0f)
        assertEquals(100f, modeLabelWidth(widths, 1, -0.25f), 0f)
        assertEquals(112f, modeLabelWidth(widths, 1, 0f), 0f)
        assertEquals(96f, modeLabelWidth(widths, 1, 0.5f), 0f)
    }

    @Test
    fun endsAndSingleModeKeepTheirOwnWidth() {
        assertEquals(64f, modeLabelWidth(widths, 0, -0.1f), 0f)
        assertEquals(80f, modeLabelWidth(widths, 2, 0.1f), 0f)
        assertEquals(64f, modeLabelWidth(listOf(64), 0, 0f), 0f)
    }
}
