package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PreviewPlayerTest {
    // Pixel 9 Pro: 1280 x 2856. media3's own limit would be 5711 and decode a 12 MP photo (4080 x 3072) whole.
    @Test fun pixelLimitHalvesTwelveAndQuartersFiftyMegapixels() {
        val limit = photoDecodeLimitPx(1280, 2856)
        assertEquals(2559, limit)
        // media3 samples by powers of two until the long side fits: 4080 -> 2040, 8160 -> 2040.
        assertEquals(photoDecodeLimitPx(2856, 1280), limit)
    }

    @Test fun aPieceBehindAFasterOneStartsAgainOnlyIfItLostALot() {
        assertTrue(ranOver(5_430, before = 10.0, rate = 1.0))
        assertFalse("hardly visible", ranOver(200, before = 10.0, rate = 1.0))
        assertFalse("its own tempo", ranOver(5_430, before = 10.0, rate = 10.0))
        assertFalse("behind a slower one", ranOver(900, before = 1.0, rate = 2.0))
        assertTrue("counts as film time", ranOver(300, before = 2.0, rate = 0.5))
    }
}
