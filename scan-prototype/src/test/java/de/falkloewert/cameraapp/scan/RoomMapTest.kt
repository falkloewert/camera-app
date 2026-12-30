package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RoomMapTest {
    private val map = RoomMap()
    private val start = Point(0f, 0f, 0f)
    private val side = Point(.15f, 0f, 0f)
    private val wall = Point(0f, 0f, -2f)

    @Test fun requiresFreshDepthAndTranslation() {
        assertTrue(map.begin(1, start))
        repeat(50) { map.observe(wall, 0f) }
        assertFalse(map.begin(1, side))
        assertFalse(map.begin(2, start.copy(x = .03f)))
        map.observe(wall, 1f)
        assertTrue(map.marks.isEmpty())
        assertTrue(map.begin(3, side))
        map.observe(wall, 2f)
        assertEquals(wall, map.marks.single().point)
    }

    @Test fun revisitDoesNotMoveOrStackMarks() {
        repeat(10) {
            map.begin(it + 1L, if (it % 2 == 0) start else side)
            map.observe(wall.copy(x = .108f), it.toFloat())
            map.observe(wall.copy(x = .112f), it.toFloat())
        }
        assertEquals(1, map.marks.size)
        assertEquals(1f, map.marks.single().born)
    }

    @Test fun lossDropsUnconfirmedPointsAndBlocksObservations() {
        map.begin(1, start)
        map.observe(wall, 0f)
        map.interrupt()
        map.observe(wall, 1f)
        map.begin(2, side)
        map.observe(wall, 2f)
        assertTrue(map.marks.isEmpty())
    }

    @Test fun inconsistentOrStaleSamplesDoNotConfirm() {
        map.begin(1, start)
        map.observe(wall.copy(x = -.09f), 0f)
        map.begin(2, side)
        map.observe(wall.copy(x = .09f), 1f)
        map.begin(6_000_000_000, start)
        map.observe(wall, 6f)
        assertTrue(map.marks.isEmpty())
    }

    @Test fun thinningLeavesSpaceForTheNextWall() {
        val small = RoomMap(8)
        repeat(4) { i ->
            small.begin(i + 1L, if (i % 2 == 0) start else side)
            if (i < 2) repeat(8) { small.observe(wall.copy(x = it * .22f), 0f) }
            else small.observe(wall.copy(z = 2f), 1f)
        }
        assertTrue(small.marks.size in 2..8)
        assertTrue(small.marks.any { it.point.z == 2f })
    }

    @Test fun paddedDepthRejectsEdgesAndHoles() {
        val data = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        data.position(4)
        for (x in 0..2) for (y in 0..2) data.putShort(4 + y * 16 + x * 4, 1500)
        val grid = DepthGrid(3, 3, data, 16, 4)
        assertEquals(1500, grid.surface(1, 1))
        data.putShort(20, 2000)
        assertEquals(0, grid.surface(1, 1))
        data.putShort(20, 0)
        assertEquals(0, grid.surface(1, 1))
    }

    @Test fun longStandstillWithSlowDriftDoesNotBuildAnotherWall() {
        map.begin(1, start)
        map.observe(wall, 0f)
        repeat(600) { i ->
            val jitter = if (i % 2 == 0) .002f else -.002f
            assertFalse(map.begin((i + 1) * 50_000_000L, start.copy(x = i * .0005f + jitter)))
            map.observe(wall, i / 20f)
        }
        assertTrue(map.marks.isEmpty())
    }

    @Test fun twoViewsFiveCentimetresApartGiveEarlyColorAndRepeatVisitsOnlyFillHoles() {
        val a = start.copy(x = .05f)
        var colors = 0
        repeat(16) { i ->
            map.begin(i + 1L, if (i % 2 == 0) start else a)
            for (x in -5..5) for (y in -5..5) {
                if (x == 0 && y == 0) continue
                map.observe(wall.copy(x = x * .1f, y = y * .1f), 0f) { colors++; 0x0000aa }
            }
            if (i == 1) assertTrue(map.marks.size > 65)
        }
        val size = map.marks.size
        assertEquals(size, colors)
        assertTrue(map.marks.all { it.point.rgb == 0x0000aa })
        repeat(2) { i ->
            map.begin(i + 101L, if (i == 0) start else a)
            map.observe(wall, 0f) // Surrounded on all sides.
            map.observe(wall.copy(x = 1.5f), 0f)
        }
        assertEquals(size + 1, map.marks.size)
        assertEquals(1.5f, map.marks.last().point.x)
    }

    @Test fun wireConnectsNearbyWallPointsButNotASeparateSurfaceOrCorner() {
        repeat(2) { pass ->
            map.begin(1L + pass, if (pass == 0) start else side)
            map.observe(wall, 0f)
            map.observe(wall.copy(x = .1f), 0f)
            map.observe(wall.copy(z = -1.9f), 0f)
            map.observe(wall.copy(y = .1f), 0f, normal = { Point(1f, 0f, 0f) })
        }
        val marks = map.marks.toList()
        assertEquals(listOf(marks[0]), marks[1].links.filterNotNull())
        assertTrue(marks[2].links.filterNotNull().isEmpty())
        assertTrue(marks[3].links.filterNotNull().isEmpty())
    }
}
