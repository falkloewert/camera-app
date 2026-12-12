package de.falkloewert.cameraapp.feature.filmchen.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewPlayerTest {
    // Pixel 9 Pro: 1280 x 2856 in the app.
    private val shortSide = 1280
    private val longSide = 2856

    // media3's own limit is 2 x the display's long side - 1 (5711): a 12 MP photo (4080 x 3072) was decoded whole,
    // each play, seek and photo start waited for it (#139: 0.2 to 0.9 s from play to ready at a photo).
    private fun libraryDefault(w: Int, h: Int) = maxOf(w, h) * 2 - 1

    @Test fun aPhotoIsNotDecodedWholeForThePreview() {
        val limit = photoDecodeLimitPx(shortSide, longSide)
        assertTrue("limit $limit must be below the library default", limit < libraryDefault(shortSide, longSide))
        // media3 halves a photo until it is <= limit: 12 MP and 50 MP must come out at half size or less.
        assertTrue(decodedLong(4080, 3072, limit) <= 2040)
        assertTrue(decodedLong(8160, 6120, limit) <= 2040)
    }

    @Test fun thePreviewNeverGetsLessThanItsOwnWidth() {
        val limit = photoDecodeLimitPx(shortSide, longSide)
        // The preview is at most the display's short side wide; the decoded photo still covers it, even a wide one
        // cropped into the portrait box (its short side is the one that must reach the box).
        for (photo in listOf(4080 to 3072, 3072 to 4080, 8160 to 6120, 4000 to 3000)) {
            val f = decodeFactor(photo.first, photo.second, limit)
            val shortDecoded = minOf(photo.first, photo.second) / f
            assertTrue("$photo -> $shortDecoded", shortDecoded >= shortSide)
        }
    }

    @Test fun orientationOfTheDisplayDoesNotMatter() {
        assertEquals(photoDecodeLimitPx(shortSide, longSide), photoDecodeLimitPx(longSide, shortSide))
    }

    // media3 BitmapUtil.decode: halves both sides while the longer one is above the limit (power-of-two sample size).
    private fun decodeFactor(w: Int, h: Int, limit: Int): Int {
        var f = 1
        while (maxOf(w, h) / f > limit) f *= 2
        return f
    }

    private fun decodedLong(w: Int, h: Int, limit: Int) = maxOf(w, h) / decodeFactor(w, h, limit)
}
