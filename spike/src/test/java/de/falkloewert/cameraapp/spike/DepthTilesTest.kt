package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.scan.DepthTiles
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class DepthTilesTest {
    // Includes non-zero plane offsets, padded rows, interleaved confidence and a partial last tile.
    private val distances = ByteBuffer.allocate(3 + 176 * 3).order(ByteOrder.LITTLE_ENDIAN).apply { position(3) }
    private val confidence = ByteBuffer.allocate(1 + 168 * 3).apply { position(1) }
    private val tiles = DepthTiles(81, 3, distances, 176, 2, confidence, 168, 2)

    private fun pixel(x: Int, y: Int, mm: Int, score: Int) {
        distances.putShort(3 + 176 * y + x * 2, mm.toShort())
        confidence.put(1 + 168 * y + x * 2, score.toByte())
    }

    @Test fun findsSparseDepthBetweenOldGridSamplesAndUsesItsActualCoordinates() {
        pixel(1, 0, 340, 128)
        pixel(1, 1, 2375, 220)
        pixel(0, 1, 8000, 255)
        assertEquals(2375, tiles.select(0, 0))
        assertEquals(1, tiles.bestX)
        assertEquals(1, tiles.bestY)
        assertEquals(2, tiles.inRange)
        assertEquals(220, tiles.maxConfidence)
    }

    @Test fun rejectsEmptyOrUnreliableTilesEvenAfterAValidOne() {
        pixel(0, 1, 670, 128)
        pixel(2, 1, 1500, 127)
        assertEquals(670, tiles.select(0, 0))
        assertEquals(0, tiles.select(2, 0))
        assertEquals(0, tiles.select(4, 0))
    }

    @Test fun clampsAtTheLastRowAndColumn() {
        pixel(80, 2, 6000, 255)
        assertEquals(41, tiles.columns)
        assertEquals(6000, tiles.select(80, 2))
    }
}
