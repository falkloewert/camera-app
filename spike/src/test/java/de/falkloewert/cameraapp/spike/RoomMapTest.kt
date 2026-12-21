package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.scan.Point
import de.falkloewert.cameraapp.spike.scan.RoomMap
import org.junit.Assert.*
import org.junit.Test

class RoomMapTest {
    private val map = RoomMap()
    private val eye = Point(0f, 0f, 0f)
    private val side = Point(.3f, 0f, 0f)
    private val a = Point(.01f, .01f, -2f)
    private val b = Point(.16f, .01f, -2f)
    private val c = Point(.01f, .16f, -2f)

    @Test fun landmarksShowOnceAndNeverConfirmDepthCells() {
        map.landmark(4, a, .8f, eye, 0f)
        map.landmark(4, b, .9f, side, 1f)
        map.landmark(5, c, .01f, side, 1f)
        map.landmark(6, eye, .9f, eye, 1f)
        map.landmark(7, a.copy(z = Float.NaN), .9f, eye, 1f)
        assertEquals(1, map.landmarks)
        assertEquals(1, map.points.size)
        val depth = map.observe(a, side, 2f)!!
        assertFalse(depth.confirmed)
        assertEquals(2, map.points.size)
    }

    @Test fun ignoresReprojectedAndOldDepth() {
        assertFalse(map.fresh(0))
        assertTrue(map.fresh(5))
        assertFalse(map.fresh(5))
        assertFalse(map.fresh(4))
        assertTrue(map.fresh(7))
    }

    @Test fun onlyAnOffsetSecondObservationCanConfirmASurface() {
        val marks = listOf(a, b, c).map { map.observe(it, eye, 0f) }
        fun connect() = map.connect(marks[0], marks[1], marks[2], 1f)
        connect()
        assertTrue(map.faces.isEmpty())
        listOf(a, b, c).forEach { map.observe(it, Point(.02f, 0f, 0f), .5f) }
        connect()
        assertTrue(map.faces.isEmpty())
        listOf(a, b).forEach { map.observe(it, side, 1f) }
        connect()
        assertTrue(map.faces.isEmpty())
        map.observe(c, side, 1f)
        connect()
        map.connect(marks[2], marks[1], marks[0], 2f)
        assertEquals(3, map.points.size)
        assertEquals(1, map.faces.size)
        assertEquals(1f, map.faces.single().born, 0f)
    }

    @Test fun noBridgingHolesOrDepthDiscontinuities() {
        fun confirmed(p: Point): RoomMap.Mark? {
            map.observe(p, eye, 0f)
            return map.observe(p, side, 1f)
        }
        val left = confirmed(a)
        val right = confirmed(b)
        map.connect(left, right, null, 2f)
        map.connect(left, right, left, 2f)
        map.connect(left, right, confirmed(c.copy(z = -3f)), 2f)
        assertTrue(map.faces.isEmpty())
    }

    @Test fun photographsNeedNewPositionsAndTime() {
        assertFalse(map.takeThumbnail(eye, 0f))
        map.observe(a, eye, 0f)
        assertTrue(map.takeThumbnail(eye, 0f))
        assertFalse(map.takeThumbnail(side, 1f))
        assertFalse(map.takeThumbnail(eye, 2f))
        assertTrue(map.takeThumbnail(side, 2f))
    }

    @Test fun overviewFitsSparsePointsAndHandlesEmptyRooms() {
        assertNull(map.bounds())
        map.observe(a, eye, 0f)
        assertEquals(.5f, map.bounds()!!.radius, 0f)
        val far = Point(-4f, -1.5f, -3f)
        map.observe(far, side, 1f)
        val bounds = map.bounds()!!
        for (p in listOf(a, far)) {
            assertTrue(bounds.center.distanceSquared(p) <= bounds.radius * bounds.radius + .001f)
        }
    }

    @Test fun pointBudgetStillAllowsConfirmationOfKnownCells() {
        repeat(RoomMap.MAX_POINTS) { map.observe(Point(it.toFloat(), 0f, 0f), eye, 0f) }
        assertNull(map.observe(a, side, 1f))
        assertTrue(map.observe(eye, side, 1f)!!.confirmed)
        assertEquals(RoomMap.MAX_POINTS, map.points.size)
    }
}
