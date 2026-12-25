package de.falkloewert.cameraapp.core.ui.format

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomFormatterTest {

    @Test
    fun theAppShowsADecimalPointOnEveryPhone() {
        val phone = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("0.5×", ZoomFormatter.format(0.5f, isActive = true))
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    fun datesAreEnglishInTheRegionOfThePhone() {
        assertEquals(Locale.forLanguageTag("en-DE"), dateLocale(Locale.GERMANY))
        assertEquals(Locale.US, dateLocale(Locale.US))
        assertEquals(Locale.ENGLISH, dateLocale(Locale.GERMAN))
    }

    @Test
    fun subOneZoomKeepsLeadingZeroInGermanAndUsLocales() {
        assertEquals("0,5", ZoomFormatter.format(0.5f, isActive = false, locale = Locale.GERMANY))
        assertEquals("0,5×", ZoomFormatter.format(0.5f, isActive = true, locale = Locale.GERMANY))
        assertEquals("0.5", ZoomFormatter.format(0.5f, isActive = false, locale = Locale.US))
        assertEquals("0.5×", ZoomFormatter.format(0.5f, isActive = true, locale = Locale.US))

        assertEquals("0,7×", ZoomFormatter.format(0.7f, isActive = true, locale = Locale.GERMANY))
        assertEquals("0,9", ZoomFormatter.format(0.9f, isActive = false, locale = Locale.GERMANY))
        assertEquals("0.9", ZoomFormatter.format(0.9f, isActive = false, locale = Locale.US))
    }

    @Test
    fun subOneRoundingBoundaryAtZeroPointNineFivePromotesToOne() {
        assertEquals("0,9", ZoomFormatter.format(0.94f, isActive = false, locale = Locale.GERMANY))
        assertEquals("1", ZoomFormatter.format(0.95f, isActive = false, locale = Locale.GERMANY))
        assertEquals("1×", ZoomFormatter.format(0.95f, isActive = true, locale = Locale.GERMANY))
        assertEquals("1×", ZoomFormatter.format(0.99f, isActive = true, locale = Locale.US))
    }

    @Test
    fun midRangeFormatsMaxOneDecimalAndStripsTrailingZero() {
        assertEquals("1×", ZoomFormatter.format(1.0f, isActive = true, locale = Locale.GERMANY))
        assertEquals("1", ZoomFormatter.format(1.0f, isActive = false, locale = Locale.US))
        assertEquals("1", ZoomFormatter.format(1.04f, isActive = false, locale = Locale.GERMANY))
        assertEquals("1,5×", ZoomFormatter.format(1.5f, isActive = true, locale = Locale.GERMANY))
        assertEquals("1.5×", ZoomFormatter.format(1.5f, isActive = true, locale = Locale.US))
        assertEquals("2", ZoomFormatter.format(2.0f, isActive = false, locale = Locale.GERMANY))
        assertEquals("5", ZoomFormatter.format(5.0f, isActive = false, locale = Locale.US))
        assertEquals("6,7×", ZoomFormatter.format(6.7f, isActive = true, locale = Locale.GERMANY))
        assertEquals("6.7×", ZoomFormatter.format(6.7f, isActive = true, locale = Locale.US))
    }

    @Test
    fun tenThresholdRoundsNinePointNineSixUpToIntegerTen() {
        assertEquals("9,9×", ZoomFormatter.format(9.94f, isActive = true, locale = Locale.GERMANY))
        assertEquals("9.9", ZoomFormatter.format(9.94f, isActive = false, locale = Locale.US))

        assertEquals("10×", ZoomFormatter.format(9.95f, isActive = true, locale = Locale.GERMANY))
        assertEquals("10×", ZoomFormatter.format(9.96f, isActive = true, locale = Locale.GERMANY))
        assertEquals("10", ZoomFormatter.format(9.96f, isActive = false, locale = Locale.US))
    }

    @Test
    fun highZoomRoundsOnlyOnceAndKeepsPlainDigits() {
        assertEquals("10×", ZoomFormatter.format(10.49f, isActive = true, locale = Locale.GERMANY))
        assertEquals("11", ZoomFormatter.format(10.5f, isActive = false, locale = Locale.US))
        assertEquals("100×", ZoomFormatter.format(100f, isActive = true, locale = Locale.GERMANY))
    }

    @Test
    fun tenAndAboveFormatsAsRoundedInteger() {
        assertEquals("10×", ZoomFormatter.format(10.0f, isActive = true, locale = Locale.GERMANY))
        assertEquals("10", ZoomFormatter.format(10.0f, isActive = false, locale = Locale.US))
        assertEquals("17×", ZoomFormatter.format(17.4f, isActive = true, locale = Locale.GERMANY))
        assertEquals("17", ZoomFormatter.format(17.4f, isActive = false, locale = Locale.US))
        assertEquals("18×", ZoomFormatter.format(17.5f, isActive = true, locale = Locale.GERMANY))
        assertEquals("30×", ZoomFormatter.format(30.0f, isActive = true, locale = Locale.US))
    }

    @Test
    fun activeIndicatorUsesUnicodeMultiplicationSignNotAsciiX() {
        val active = ZoomFormatter.format(1.0f, isActive = true, locale = Locale.GERMANY)
        assertTrue(active.endsWith('\u00D7'))
        assertFalse(active.contains('x'))
        assertFalse(active.contains('X'))

        val inactive = ZoomFormatter.format(1.0f, isActive = false, locale = Locale.GERMANY)
        assertFalse(inactive.contains('\u00D7'))
    }

    @Test
    fun backCameraFourStopPresetMatchesDesignSystem() {
        val stops = listOf(0.5f, 1.0f, 2.0f, 5.0f)
        val formattedDe = stops.mapIndexed { idx, ratio ->
            ZoomFormatter.format(ratio, isActive = idx == 1, locale = Locale.GERMANY)
        }
        assertEquals(listOf("0,5", "1×", "2", "5"), formattedDe)

        val formattedUs = stops.mapIndexed { idx, ratio ->
            ZoomFormatter.format(ratio, isActive = idx == 1, locale = Locale.US)
        }
        assertEquals(listOf("0.5", "1×", "2", "5"), formattedUs)
    }

    @Test
    fun negativeZeroAndNonFiniteValuesClampSafely() {
        assertEquals("0,1", ZoomFormatter.format(0.0f, isActive = false, locale = Locale.GERMANY))
        assertEquals("0,1×", ZoomFormatter.format(-2.5f, isActive = true, locale = Locale.GERMANY))
        assertEquals("0.1", ZoomFormatter.format(0.01f, isActive = false, locale = Locale.US))
        assertEquals("0.1×", ZoomFormatter.format(Float.NaN, isActive = true, locale = Locale.US))
        assertEquals(
            "0,1",
            ZoomFormatter.format(Float.NEGATIVE_INFINITY, isActive = false, locale = Locale.GERMANY),
        )
        assertEquals(
            "999×",
            ZoomFormatter.format(Float.POSITIVE_INFINITY, isActive = true, locale = Locale.US),
        )
    }
}
