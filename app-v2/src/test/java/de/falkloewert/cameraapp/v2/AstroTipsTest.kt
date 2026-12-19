package de.falkloewert.cameraapp.v2

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroTipsTest {

    private val counts = AstroTipCounts(
        info = 15, atmosphere = 7, humor = 11, fact = 6, timeStart = 2, timeMid = 3, timeEnd = 3, egg = 9,
    )

    @Test
    fun aFourMinuteSessionShowsNoTipTwice() {
        val picker = AstroTipPicker(Random(7))
        val tips = (0..33).mapNotNull { picker.tipForSlot(it, 240_000, counts) }
        assertEquals(34, tips.size)
        assertEquals(34, tips.toSet().size)
        // Same slot asks again: the same tip, not a new draw.
        assertEquals(tips.first(), picker.tipForSlot(0, 240_000, counts))
    }

    @Test
    fun timeStageTipsOnlyAppearInTheirWindows() {
        val onlyStart = counts.copy(info = 0, atmosphere = 0, humor = 0, fact = 0, timeMid = 0, timeEnd = 0, egg = 0, timeStart = 2)
        val startPicker = AstroTipPicker(Random(1))
        assertEquals(AstroTipCategory.TIME_START, startPicker.tipForSlot(0, 240_000, onlyStart)?.category)
        assertNull(startPicker.tipForSlot(10, 240_000, onlyStart)) // 70 s -> 29 % progress

        val onlyMid = counts.copy(info = 0, atmosphere = 0, humor = 0, fact = 0, timeStart = 0, timeEnd = 0, egg = 0, timeMid = 3)
        val midPicker = AstroTipPicker(Random(1))
        assertEquals(AstroTipCategory.TIME_MID, midPicker.tipForSlot(15, 240_000, onlyMid)?.category) // 105 s -> 44 %
        assertNull(midPicker.tipForSlot(0, 240_000, onlyMid))

        val onlyEnd = counts.copy(info = 0, atmosphere = 0, humor = 0, fact = 0, timeStart = 0, timeMid = 0, egg = 0, timeEnd = 3)
        val endPicker = AstroTipPicker(Random(1))
        assertEquals(AstroTipCategory.TIME_END, endPicker.tipForSlot(30, 240_000, onlyEnd)?.category) // 210 s -> 87 %
        assertNull(endPicker.tipForSlot(10, 240_000, onlyEnd))
    }

    @Test
    fun weightedPoolsKeepEasterEggsRare() {
        val large = AstroTipCounts(info = 100_000, atmosphere = 100_000, humor = 100_000, fact = 100_000, egg = 100_000)
        val picker = AstroTipPicker(Random(12345))
        val picked = (0 until 4_000).mapNotNull { picker.tipForSlot(it, totalMs = 0, counts = large) }
        assertEquals(4_000, picked.size)
        val infoAtmo = picked.count { it.category == AstroTipCategory.INFO || it.category == AstroTipCategory.ATMOSPHERE }
        val humor = picked.count { it.category == AstroTipCategory.HUMOR }
        val fact = picked.count { it.category == AstroTipCategory.FACT }
        val egg = picked.count { it.category == AstroTipCategory.EGG }
        assertTrue("info+atmo $infoAtmo", infoAtmo in 1_850..2_150)
        assertTrue("humor $humor", humor in 1_250..1_550)
        assertTrue("fact $fact", fact in 380..600)
        assertTrue("egg $egg", egg in 60..200)
        assertNull(AstroTipPicker(Random(1)).tipForSlot(0, 240_000, AstroTipCounts()))
    }

    @Test
    fun boldMarkupBecomesStyledTextAndKeepsLineBreaks() {
        val parsed = astroTipAnnotated("Mehr **Licht**\nim Dunkeln")
        assertEquals("Mehr Licht\nim Dunkeln", parsed.text)
        val bold = parsed.spanStyles.filter { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }
        assertEquals(1, bold.size)
        assertEquals(5, bold[0].start)
        assertEquals(10, bold[0].end)
        assertEquals("ohne **Markierung", astroTipAnnotated("ohne **Markierung").text)
    }
}
