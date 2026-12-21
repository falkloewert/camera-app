package de.falkloewert.cameraapp.v2

import android.view.PixelCopy
import androidx.compose.ui.unit.IntRect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FrozenFrameProcessingTest {

    @Test
    fun slowOrFailingSurfaceCopyStillCoversTheRebind() = runTest {
        // A loaded emulator took longer than the former 220 ms and showed black from photo to video (#135).
        assertEquals("slow", copyWhileStreaming({ true }) { delay(700); "slow" })
        var tries = 0
        assertEquals("third", copyWhileStreaming({ true }) { if (++tries < 3) null else "third" })
    }

    @Test
    fun surfaceCopyGivesUpWithoutAStreamAndWithinTheFreezeBudget() = runTest {
        var tries = 0
        assertNull(copyWhileStreaming<String>({ false }) { tries++; null })
        assertEquals(1, tries)
        assertEquals(0L, currentTime)
        assertNull(copyWhileStreaming<String>({ true }) { awaitCancellation() })
        assertEquals(FROZEN_SURFACE_COPY_BUDGET_MS, currentTime)
    }

    @Test
    fun livePhotoKeepsItsSizeUntilFreezeEvenWhenTheCopyFails() {
        val photo = 3f / 4f
        val video = 9f / 16f
        val switching = CameraScreenState(viewfinderAspect = video)
        assertEquals(photo, switching.displayAspect(photo, protectSurface = true, hasFrame = false), 0f)
        assertEquals(video, switching.displayAspect(photo, protectSurface = true, hasFrame = true), 0f)
        // A failed copy releases the surface just like a stream going idle.
        assertEquals(video, switching.displayAspect(photo, protectSurface = false, hasFrame = false), 0f)
    }

    @Test
    fun reversedSwitchAndBoundOrFailedSessionNeverWaitForAnotherFreeze() {
        val photo = 3f / 4f
        val video = 9f / 16f
        val switching = CameraScreenState(viewfinderAspect = photo)
        assertEquals(video, switching.displayAspect(video, protectSurface = true, hasFrame = false), 0f)
        assertEquals(video, switching.copy(viewfinderAspect = video).displayAspect(video, true, false), 0f)
        assertEquals(photo, switching.copy(shutterEnabled = true).displayAspect(video, true, false), 0f)
        assertEquals(photo, switching.copy(notice = ViewfinderNotice.BIND_FAILED).displayAspect(video, true, false), 0f)
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun allBlackFrameIsDetectedAsBlack() {
        val black = argb(255, 0, 0, 0)
        assertTrue(isFrameBlack(16, 16) { _, _ -> black })
        // Channel values up to BLACK_LEVEL (4) still count as black.
        val nearBlack = argb(255, 4, 3, 2)
        assertTrue(isFrameBlack(16, 16) { _, _ -> nearBlack })
    }

    @Test
    fun nonBlackProbeSpotEndsBlackWait() {
        val black = argb(255, 0, 0, 0)
        val barelyLit = argb(255, 0, 5, 0)
        // Center probe on a 16x16 grid is (7, 7).
        assertFalse(isFrameBlack(16, 16) { x, y -> if (x == 7 && y == 7) barelyLit else black })
    }

    @Test
    fun brightCornersDoNotMaskBlackCenter() {
        val black = argb(255, 0, 0, 0)
        val white = argb(255, 255, 255, 255)
        // Only corners (where the dual bubble sits) are bright; center probes are still black.
        assertTrue(
            isFrameBlack(16, 16) { x, y ->
                if ((x <= 2 || x >= 13) && (y <= 2 || y >= 13)) white else black
            },
        )
    }

    @Test
    fun emptyDimensionsAreNeverBlack() {
        assertFalse(isFrameBlack(0, 16) { _, _ -> 0 })
        assertFalse(isFrameBlack(16, 0) { _, _ -> 0 })
    }

    @Test
    fun scaledDimensionsCapLongestEdgeAndPreserveAspect() {
        assertEquals(96 to 128, scaledDimensions(1080, 1440, 128))
        assertEquals(128 to 72, scaledDimensions(1920, 1080, 128))
        assertEquals(64 to 48, scaledDimensions(64, 48, 128))
        // Extreme aspect never rounds down to zero.
        val (w, h) = scaledDimensions(4000, 10, 128)
        assertEquals(128, w)
        assertTrue(h >= 1)
    }

    @Test
    fun frozenCaptureSizeDetectsTinyFastPathBitmaps() {
        val (w, h) = scaledDimensions(1080, 1440, 128)
        assertTrue(isFrozenCaptureSized(w, h))
        assertTrue(isFrozenCaptureSized(128, 72))
        assertTrue(isFrozenCaptureSized(128, 128))
        assertFalse(isFrozenCaptureSized(129, 128))
        assertFalse(isFrozenCaptureSized(1080, 1440))
        assertFalse(isFrozenCaptureSized(0, 128))
        assertFalse(isFrozenCaptureSized(128, 0))
    }

    @Test
    fun boxBlurKeepsUniformColorUnchanged() {
        val color = argb(255, 180, 95, 42)
        val pixels = IntArray(16 * 12) { color }

        boxBlurArgb(pixels, width = 16, height = 12, radius = 2, passes = 2)

        assertTrue(pixels.all { it == color })
    }

    @Test
    fun boxBlurSpreadsImpulseSymmetrically() {
        val size = 9
        val pixels = IntArray(size * size) { argb(255, 0, 0, 0) }
        pixels[4 * size + 4] = argb(255, 255, 255, 255)

        boxBlurArgb(pixels, width = size, height = size, radius = 2, passes = 2)

        val centerR = (pixels[4 * size + 4] ushr 16) and 0xFF
        val neighborR = (pixels[4 * size + 5] ushr 16) and 0xFF
        val oppositeNeighborR = (pixels[4 * size + 3] ushr 16) and 0xFF
        val verticalNeighborR = (pixels[5 * size + 4] ushr 16) and 0xFF
        val cornerR = (pixels[0] ushr 16) and 0xFF

        assertTrue("center peak softens", centerR in 1..254)
        assertTrue("energy spreads to immediate neighbors", neighborR in 1 until centerR)
        assertEquals(neighborR, oppositeNeighborR)
        assertEquals(neighborR, verticalNeighborR)
        assertEquals("far corner stays dark", 0, cornerR)
    }

    @Test
    fun boxBlurHandlesTinyAndInvalidBoundsSafely() {
        val single = intArrayOf(argb(255, 12, 34, 56))
        boxBlurArgb(single, width = 1, height = 1, radius = 5, passes = 2)
        assertEquals(argb(255, 12, 34, 56), single[0])

        val unchanged = intArrayOf(argb(255, 10, 20, 30))
        boxBlurArgb(unchanged, width = 1, height = 1, radius = 0, passes = 2)
        assertEquals(argb(255, 10, 20, 30), unchanged[0])
    }

    @Test
    fun classifySurfaceBlackCheckKeepsPollingOnTransientSurfaceErrors() {
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.SUCCESS, black = true))
        assertEquals(BlackCheck.NOT_BLACK, classifySurfaceBlackCheck(PixelCopy.SUCCESS, black = false))
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_NO_DATA, black = false))
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_NO_DATA, black = true))
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_INVALID, black = false))
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_INVALID, black = true))
        assertEquals(BlackCheck.UNAVAILABLE, classifySurfaceBlackCheck(PixelCopy.ERROR_UNKNOWN, black = false))
    }

    @Test
    fun clampedWindowRectClampsToWindowBoundsAndRejectsEmptyOrOffscreen() {
        assertEquals(
            IntRect(0, 120, 1080, 1560),
            clampedWindowRect(left = 0, top = 120, width = 1080, height = 1440, windowWidth = 1080, windowHeight = 2400),
        )
        assertEquals(
            IntRect(0, 0, 180, 290),
            clampedWindowRect(left = -20, top = -10, width = 200, height = 300, windowWidth = 1080, windowHeight = 2400),
        )
        assertEquals(
            IntRect(900, 2200, 1080, 2400),
            clampedWindowRect(left = 900, top = 2200, width = 300, height = 400, windowWidth = 1080, windowHeight = 2400),
        )
        assertNull(clampedWindowRect(left = 1080, top = 0, width = 200, height = 200, windowWidth = 1080, windowHeight = 2400))
        assertNull(clampedWindowRect(left = -200, top = 0, width = 200, height = 200, windowWidth = 1080, windowHeight = 2400))
        assertNull(clampedWindowRect(left = 0, top = 0, width = 0, height = 100, windowWidth = 1080, windowHeight = 2400))
        assertNull(clampedWindowRect(left = 0, top = 0, width = 100, height = 0, windowWidth = 1080, windowHeight = 2400))
        assertNull(clampedWindowRect(left = 0, top = 0, width = 100, height = 100, windowWidth = 0, windowHeight = 2400))
        assertNull(clampedWindowRect(left = 0, top = 0, width = 100, height = 100, windowWidth = 1080, windowHeight = 0))
    }
}
