package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.scan.DepthTiles
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class DepthTilesTest {
    // Includes a non-zero plane offset, padded rows and a partial last tile.
    private val distances = ByteBuffer.allocate(3 + 176 * 3).order(ByteOrder.LITTLE_ENDIAN).apply { position(3) }
    private val tiles = DepthTiles(81, 3, distances, 176, 2)

    private fun pixel(x: Int, y: Int, mm: Int) {
        distances.putShort(3 + 176 * y + x * 2, mm.toShort())
    }

    @Test fun picksTheInRangePixelClosestToTheTileCentre() {
        pixel(1, 0, 340)
        pixel(1, 1, 2375)
        pixel(0, 1, 8000)
        pixel(0, 0, 0)
        assertEquals(2375, tiles.select(0, 0))
        assertEquals(1, tiles.bestX)
        assertEquals(1, tiles.bestY)
        assertEquals(2, tiles.inRange)
    }

    @Test fun fallsBackToTheNearestValidPixelWhenTheCentreIsEmpty() {
        pixel(0, 0, 700)
        pixel(2, 1, 2500)
        assertEquals(700, tiles.select(0, 0))
        assertEquals(0, tiles.bestX)
        assertEquals(0, tiles.bestY)
        assertEquals(2500, tiles.select(2, 0))
        assertEquals(2, tiles.bestX)
        assertEquals(1, tiles.bestY)
    }

    @Test fun rejectsMissingAndOutOfRangeTiles() {
        pixel(0, 1, 299)
        pixel(1, 1, 6001)
        assertEquals(0, tiles.select(0, 0))
        pixel(1, 0, 6000)
        assertEquals(6000, tiles.select(1, 0))
        assertEquals(0, tiles.select(4, 0))
    }

    @Test fun clampsAtTheLastRowAndColumn() {
        pixel(80, 2, 6000)
        assertEquals(41, tiles.columns)
        assertEquals(6000, tiles.select(80, 2))
    }
}
