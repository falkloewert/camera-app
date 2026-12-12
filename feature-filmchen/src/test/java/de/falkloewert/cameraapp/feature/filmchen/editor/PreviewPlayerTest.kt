package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewPlayerTest {
    // Pixel 9 Pro: 1280 x 2856. media3's own limit would be 5711 and decode a 12 MP photo (4080 x 3072) whole.
    @Test fun pixelLimitHalvesTwelveAndQuartersFiftyMegapixels() {
        val limit = photoDecodeLimitPx(1280, 2856)
        assertEquals(2559, limit)
        // media3 samples by powers of two until the long side fits: 4080 -> 2040, 8160 -> 2040.
        assertEquals(photoDecodeLimitPx(2856, 1280), limit)
    }
}
