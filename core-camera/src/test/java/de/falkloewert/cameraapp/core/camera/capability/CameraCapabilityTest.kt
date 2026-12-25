package de.falkloewert.cameraapp.core.camera.capability

import de.falkloewert.cameraapp.core.camera.PhotoAspect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCapabilityTest {

    private fun lens(vararg profiles: HighSpeedProfile) =
        CameraCapability("0", LensFacing.BACK, ZoomRange(1f, 4f), highSpeed = profiles.toList())

    @Test
    fun slowMotionNeedsAtLeastOneFrameRate() {
        // The scan could not read the ranges (it throws or reports none): no rate to show, nothing that binds.
        val unreadable = lens(HighSpeedProfile(VideoQuality.FHD, emptyList()))
        assertFalse(unreadable.supportsSlowMotion)
        assertEquals(emptyList<Int>(), unreadable.slowMotionRates)
        assertFalse(lens().supportsSlowMotion)
    }

    @Test
    fun slowMotionIsOfferedWithAReadableProfile() {
        val fhdBroken = lens(
            HighSpeedProfile(VideoQuality.FHD, emptyList()),
            HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(120, 120))),
        )
        assertTrue(fhdBroken.supportsSlowMotion)
        assertEquals(listOf(120), fhdBroken.slowMotionRates)
        assertTrue(lens(HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(240, 240)))).supportsSlowMotion)
    }

    @Test(expected = IllegalArgumentException::class)
    fun exposureRangeRejectsZeroStepEv() {
        ExposureRange(-6, 6, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun exposureRangeRejectsNaNStepEv() {
        ExposureRange(-6, 6, Float.NaN)
    }

    @Test
    fun photoSizesKeepTheTwoRatiosAndAClearlySmallerSize() {
        val main = listOf(PhotoSize(4080, 3072), PhotoSize(4032, 3024), PhotoSize(3264, 2448), PhotoSize(4032, 2268), PhotoSize(3840, 2160))
        val sizes = photoSizes(main)
        assertEquals(PhotoSizes(PhotoSize(4080, 3072), PhotoSize(3264, 2448)), sizes[PhotoAspect.RATIO_4_3])
        assertEquals(PhotoSizes(PhotoSize(4032, 2268)), sizes[PhotoAspect.RATIO_16_9])
        // The front sensor's native 1.4 is neither ratio, and 8 MP has nothing worth offering below it.
        val front = photoSizes(listOf(PhotoSize(3440, 2448), PhotoSize(3264, 2448), PhotoSize(1600, 1200)))
        assertEquals(mapOf(PhotoAspect.RATIO_4_3 to PhotoSizes(PhotoSize(3264, 2448))), front)
    }
}
