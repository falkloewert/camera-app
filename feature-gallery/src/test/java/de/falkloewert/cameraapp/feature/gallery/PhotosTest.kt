package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotosTest {

    /** Turns a small file upright by hand for every EXIF orientation and compares single pixels. */
    @Test
    fun aPartOfTheUprightPhotoIsFoundInItsFile() {
        val fileWidth = 4
        val fileHeight = 3
        // EXIF: where the file's first row and first column lie in the upright photo.
        val upright: Map<Int, (Int, Int) -> Pair<Int, Int>> = mapOf(
            1 to { x, y -> x to y },
            2 to { x, y -> fileWidth - 1 - x to y },
            3 to { x, y -> fileWidth - 1 - x to fileHeight - 1 - y },
            4 to { x, y -> x to fileHeight - 1 - y },
            5 to { x, y -> y to x },
            6 to { x, y -> fileHeight - 1 - y to x },
            7 to { x, y -> fileHeight - 1 - y to fileWidth - 1 - x },
            8 to { x, y -> y to fileWidth - 1 - x },
        )
        upright.forEach { (orientation, turn) ->
            val size = if (orientation >= 5) IntSize(fileHeight, fileWidth) else IntSize(fileWidth, fileHeight)
            for (x in 0 until fileWidth) for (y in 0 until fileHeight) {
                val (left, top) = turn(x, y)
                assertEquals("orientation $orientation", Region(x, y, 1, 1), Region(left, top, 1, 1).inFile(size, orientation))
            }
        }
    }

    @Test
    fun aTurnedPartSwapsItsSides() {
        assertEquals(Region(20, 50, 40, 30), Region(20, 20, 30, 40).inFile(IntSize(100, 200), 6))
    }

    @Test
    fun theSampleSizeStaysNearTheScreen() {
        assertEquals(1, sampleSize(0.5f))
        assertEquals(1, sampleSize(1.4f))
        assertEquals(2, sampleSize(1.6f))
        assertEquals(4, sampleSize(4f))
        assertEquals(8, sampleSize(7f))
    }
}
