package de.falkloewert.cameraapp.v2

import android.view.PixelCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenFrameProcessingTest {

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
    fun frozenFrameKeepsThePreviewSharp() {
        // Pixel 9 Pro viewfinders (photo, video) are copied pixel by pixel, only larger screens are capped.
        assertEquals(960 to 1280, scaledDimensions(960, 1280, FROZEN_CAPTURE_MAX_EDGE))
        assertEquals(960 to 1707, scaledDimensions(960, 1707, FROZEN_CAPTURE_MAX_EDGE))
        assertEquals(1080 to 1920, scaledDimensions(1440, 2560, FROZEN_CAPTURE_MAX_EDGE))
    }

    @Test
    fun classifySurfaceBlackCheckKeepsPollingOnTransientSurfaceErrors() {
        assertEquals(BlackCheck.BLACK, classifySurfaceBlackCheck(PixelCopy.SUCCESS, black = true))
        assertEquals(BlackCheck.NOT_BLACK, classifySurfaceBlackCheck(PixelCopy.SUCCESS, black = false))
        assertEquals(BlackCheck.NO_PICTURE, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_NO_DATA, black = false))
        assertEquals(BlackCheck.NO_PICTURE, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_NO_DATA, black = true))
        assertEquals(BlackCheck.NO_PICTURE, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_INVALID, black = false))
        assertEquals(BlackCheck.NO_PICTURE, classifySurfaceBlackCheck(PixelCopy.ERROR_SOURCE_INVALID, black = true))
        assertEquals(BlackCheck.UNAVAILABLE, classifySurfaceBlackCheck(PixelCopy.ERROR_UNKNOWN, black = false))
    }
}
