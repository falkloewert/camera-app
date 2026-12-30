package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class SurveyTest {
    private val map = CoverageMap()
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
        }
        val plan = survey.snapshot(map.marks)!!
        assertEquals(24, survey.maxSeen)
        assertEquals(0, plan.partial)
        assertNotNull(plan.gap)
        assertEquals(0, plan.enough)
        assertTrue(map.marks.isEmpty())
        assertEquals(R.string.offset, survey.hint(5000, 5000, CoverageLevel.MISSING, plan))
    }

    @Test fun ringTracksCurrentPositionAndDropsHeadingOnTrackingLoss() {
        val survey = Survey()
        survey.aim(origin, view(90))
        survey.confirmDirection()
        survey.aim(origin, view(75))
        val first = survey.snapshot(emptyList())!!
        assertEquals(22, first.gap)
        assertEquals(R.string.left_gap, survey.hint(4500, 1500, CoverageLevel.ENOUGH, first))
        survey.aim(origin.copy(x = 1.1f), view(90))
        val next = survey.snapshot(listOf(CoverageMap.Mark(wall), CoverageMap.Mark(wall.copy(y = -1.6f))))!!
        assertEquals(0, next.enough)
        assertEquals(-1.1f, next.eye.z, .001f)
        assertEquals(-2f, next.walls.single().x, .08f)
        survey.interrupt()
        assertNull(survey.snapshot(emptyList())!!.heading)
        survey.aim(origin, view(90))
        val back = survey.snapshot(emptyList())!!
        assertEquals(0, back.enough)
        assertEquals(1, back.gap)
    }

    @Test fun verticalViewCannotFillTheRing() {
        val survey = Survey()
        survey.aim(origin, view(0))
        survey.aim(origin, Point(0f, 1f, 0f))
        survey.confirmDirection()
        assertEquals(0, survey.snapshot(emptyList())!!.enough)
        assertEquals(0, survey.hint(6000, 6000, CoverageLevel.ENOUGH, survey.snapshot(emptyList())))
    }

    @Test fun aggregateReportsIncludeEmptyScansAndFirstConfirmation() {
        val report = ScanReport()
        val survey = Survey()
        assertTrue(report.summary("background", 340, 0, survey).contains("points=0 firstPointMs=-1"))
        report.sample(CoverageMap.Sample.PAN)
        report.sample(CoverageMap.Sample.STEP)
        report.points(0, 500)
        report.points(12, 900)
        report.points(42, 1400)
        survey.aim(origin, view(0))
        survey.aim(origin.copy(x = .5f), view(30))
        survey.confirmDirection()
        val text = report.summary("stop", 1800, 42, survey)
        assertTrue(text.contains("maxSeen=2 maxMeasured=1"))
        assertTrue(text.contains("firstPointMs=900 maxOffsetCm=50"))
        assertTrue(text.contains("panSamples=1 stepSamples=1"))
    }
}
