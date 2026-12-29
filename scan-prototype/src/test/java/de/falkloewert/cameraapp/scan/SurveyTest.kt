package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class SurveyTest {
    private val map = RoomMap()
    private val origin = Point(0f, 0f, 0f)
    private val wall = Point(0f, 0f, -2f)
    private fun view(degrees: Int): Point {
        val angle = degrees * PI / 180
        return Point(sin(angle).toFloat(), 0f, -cos(angle).toFloat())
    }

    @Test fun opticalPivotTracksDirectionsButCannotConfirmGeometry() {
        val survey = Survey()
        repeat(24) {
            val forward = view(it * 15)
            survey.aim(origin, forward)
            assertTrue(map.begin(it + 1L, origin, forward))
            assertFalse(map.observe(wall, 0f))
        }
        val plan = survey.snapshot(map.marks)!!
        assertEquals(24, plan.seen.countOneBits())
        assertNull(plan.gap)
        assertEquals(0, plan.measured)
        assertEquals(1, plan.path.size)
        assertTrue(map.marks.isEmpty())
        assertEquals(R.string.offset, survey.hint(5000, 5000, false))
    }

    @Test fun shortArcConfirmsOnlyCloseMatchesAndDoesNotGrowAtRest() {
        map.begin(1, origin, view(0))
        map.observe(wall, 0f)
        map.observe(wall.copy(x = .16f), 0f)
        val eye = origin.copy(x = .032f)
        assertFalse(map.begin(2, eye, view(2)))
        assertTrue(map.begin(3, eye, view(6)))
        assertEquals(RoomMap.Sample.PAN, map.sample)
        assertTrue(map.observe(wall, .1f))
        assertFalse(map.observe(wall.copy(x = .24f), .1f))
        repeat(300) {
            assertFalse(map.begin(it + 4L, eye, view(6)))
            assertFalse(map.observe(wall.copy(x = .16f), 1f))
        }
        assertEquals(1, map.marks.size)
    }

    @Test fun recentCameraMovementCountsAcrossDepthGap() {
        map.begin(1, origin, view(0))
        map.observe(wall, 0f)
        map.track(900_000_000L, origin.copy(x = .06f))
        assertTrue(map.begin(1_000_000_000L, origin.copy(x = .12f), view(0)))
        assertTrue(map.observe(wall, 1f))
    }

    @Test fun ringIsLocalAndPathHasNoBridgeAcrossTrackingLoss() {
        val survey = Survey()
        survey.aim(origin, view(90))
        survey.confirmDirection()
        survey.aim(origin, view(75))
        val first = survey.snapshot(emptyList())!!
        assertEquals(22, first.gap)
        assertEquals(R.string.left_gap, survey.hint(4500, 1500, true))
        survey.aim(origin.copy(x = 1.1f), view(90))
        val next = survey.snapshot(listOf(RoomMap.Mark(wall, 0f), RoomMap.Mark(wall.copy(y = -1.6f), 0f)))!!
        assertEquals(0, next.measured)
        assertEquals(-1.1f, next.eye.z, .001f)
        assertEquals(-2f, next.walls.single().x, .08f)
        survey.interrupt()
        assertNull(survey.snapshot(emptyList())!!.heading)
        survey.aim(origin, view(90))
        val back = survey.snapshot(emptyList())!!
        assertEquals(1, back.measured)
        assertTrue(back.path.contains(null))
        assertEquals(1, back.gap)
        assertEquals(1, first.path.size)
    }

    @Test fun verticalViewCannotFillTheRing() {
        val survey = Survey()
        survey.aim(origin, view(0))
        survey.aim(origin, Point(0f, 1f, 0f))
        survey.confirmDirection()
        assertEquals(0, survey.snapshot(emptyList())!!.measured)
        assertEquals(R.string.level, survey.hint(6000, 6000, false))
    }

    @Test fun aggregateReportsIncludeEmptyScansAndFirstConfirmation() {
        val report = ScanReport()
        val survey = Survey()
        assertTrue(report.summary("pause", 340, 0, survey).contains("points=0 firstPointMs=-1"))
        report.sample(RoomMap.Sample.PAN, 900, true, 12)
        report.sample(RoomMap.Sample.STEP, 1400, true, 30)
        survey.aim(origin, view(0))
        survey.aim(origin.copy(x = .5f), view(30))
        survey.confirmDirection()
        val text = report.summary("stop", 1800, 42, survey)
        assertTrue(text.contains("maxSeen=2 maxMeasured=1"))
        assertTrue(text.contains("firstPointMs=900 maxOffsetCm=50"))
        assertTrue(text.contains("panPoints=12 stepPoints=30"))
    }
}
