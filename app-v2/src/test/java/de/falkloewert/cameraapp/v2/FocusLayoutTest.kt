package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.DualLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusLayoutTest {

    private val square = 1f
    private val photo = 3f / 4

    @Test
    fun badgeStaysAtTheCornerWhereNoBubbleSitsThere() {
        for (corner in listOf(null, BubbleCorner.TOP_RIGHT, BubbleCorner.BOTTOM_LEFT, BubbleCorner.BOTTOM_RIGHT)) {
            assertEquals("$corner", FOCUS_EDGE_GAP_DP, badgeTopOffsetDp(corner, BubbleSize.LARGE, photo, 549f), 0f)
        }
    }

    @Test
    fun badgeGoesBelowABubbleInTheTopLeftCornerForEverySizeAndViewfinder() {
        for (aspect in listOf(square, photo, 9f / 16)) {
            val height = 412f / aspect
            for (size in BubbleSize.entries) {
                val bubble = DualLayout.bubble(BubbleCorner.TOP_LEFT, size, aspect)
                val top = badgeTopOffsetDp(BubbleCorner.TOP_LEFT, size, aspect, height)
                assertTrue("$aspect $size", top >= bubble.bottom * height)
            }
        }
        // The default of a fresh dual session, medium bubble in a 4:3 viewfinder: 8 dp gap under 0.33 of 549 dp.
        assertEquals(189.28f, badgeTopOffsetDp(BubbleCorner.TOP_LEFT, BubbleSize.MEDIUM, photo, 549.33f), 0.1f)
    }

    @Test
    fun badgeGoesBelowTheRecordingClockAndNeverAboveABubble() {
        assertEquals(64f, badgeTopOffsetDp(null, BubbleSize.LARGE, photo, 549f, topSlotTaken = true), 0f)
        val bubble = badgeTopOffsetDp(BubbleCorner.TOP_LEFT, BubbleSize.MEDIUM, photo, 549f)
        assertEquals(bubble, badgeTopOffsetDp(BubbleCorner.TOP_LEFT, BubbleSize.MEDIUM, photo, 549f, topSlotTaken = true), 0f)
    }

    @Test
    fun slidersStayCenteredOnLeftAndAvoidLeftDualBubblesWhenAlone() {
        for (corner in listOf(null, BubbleCorner.TOP_LEFT, BubbleCorner.TOP_RIGHT, BubbleCorner.BOTTOM_LEFT, BubbleCorner.BOTTOM_RIGHT)) {
            assertEquals("with warmth $corner", SliderBand.CENTER, sliderBand(corner, hasWarmth = true))
        }
        for (corner in listOf(null, BubbleCorner.TOP_RIGHT, BubbleCorner.BOTTOM_RIGHT)) {
            assertEquals("alone $corner", SliderBand.CENTER, sliderBand(corner, hasWarmth = false))
        }
        assertEquals(SliderBand.BOTTOM, sliderBand(BubbleCorner.TOP_LEFT, hasWarmth = false))
        assertEquals(SliderBand.TOP, sliderBand(BubbleCorner.BOTTOM_LEFT, hasWarmth = false))
    }
}
