package de.falkloewert.cameraapp.feature.panorama

import java.io.File
import java.io.IOException
import kotlin.math.*
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GuidanceTest {
    @Test fun androidAxesMatchUnmirroredCameraAndAllFourJpegRotations() {
        for (rotation in 0..3) {
            val a = Math.toRadians(90.0 * rotation)
            val s = sin(a).toFloat()
            val c = cos(a).toFloat()
            val attitude = Attitude(floatArrayOf(c, -s, 0f, 0f, 0f, -1f, s, c, 0f), 1)
            assertEquals(rotation, attitude.rotation)
            val pose = attitude.pose(rotation, false)
            assertEquals(0.0, pose.pitch, 0.001)
            assertEquals(0.0, pose.yaw, 0.001)
            assertEquals(0.0, pose.roll, 0.001)
            assertEquals(180.0, abs(attitude.pose(rotation, true).yaw), 0.001)
            assertEquals(0.0, attitude.pose(rotation, true).roll, 0.001)
        }
        val tilted = Attitude(floatArrayOf(0f, -.5f, -.8660254f, -1f, 0f, 0f, 0f, .8660254f, -.5f), 0)
        assertEquals(90.0, tilted.pose(0, false).yaw, .01)
        assertEquals(30.0, tilted.pose(0, false).pitch, .01)
        assertEquals(-30.0, tilted.pose(0, true).pitch, .01)
    }

    @Test fun sweepsUseThePhysicalOrientationAndCalibratedFieldOfView() {
        assertFalse(validOptics(1.9, .4f))
        assertFalse(validOptics(.5, 0f))
        assertTrue(validOptics(.5, .5f))
        val horizontal = planSweeps(false, 0, false, Pose(178.0, 0.0), .5, 1f).first()
        val vertical = planSweeps(false, 1, false, Pose(0.0, -startLimit(true, .5, 1f)), .5, 1f).single()
        assertEquals(Projection.HORIZONTAL, horizontal.projection)
        assertEquals(Projection.VERTICAL, vertical.projection)
        assertEquals(horizontal.hfov, vertical.vfov, .0001)
        assertEquals(horizontal.vfov, vertical.hfov, .0001)
        assertEquals(Projection.VERTICAL, planSweeps(false, 0, true, Pose(0.0, 0.0), .5, 1f).first().projection)
        assertTrue(planSweeps(false, 2, false, Pose(0.0, 0.0), .5, .5f).first().targets.size < horizontal.targets.size)
        assertFalse(vertical.canFinish(2))
        assertTrue(vertical.canFinish(vertical.targets.size))
        assertTrue(vertical.targets.first().pitch - vertical.vfov / 2 < -90)
        assertTrue(vertical.targets.last().pitch + vertical.vfov / 2 > 90)
        assertTrue(horizontal.canFinish(2))
        assertEquals(360.0, horizontal.targets.indices.sumOf {
            wrap(horizontal.targets[(it + 1) % horizontal.targets.size].yaw - horizontal.targets[it].yaw)
        }, .0001)
    }

    @Test fun theFirstMovementChoosesBetweenBothDirections() {
        val (right, left) = planSweeps(false, 0, false, Pose(178.0, -21.0), .5, 1f)
        assertEquals(right.targets.first(), left.targets.first())
        assertEquals(right.targets.size, left.targets.size)
        right.targets.zip(left.targets).drop(1).forEach { (a, b) ->
            assertEquals(0.0, wrap(a.yaw + b.yaw - 2 * 178.0), .0001)
        }
        assertTrue((right.targets + left.targets).all { it.pitch == -21.0 })
        assertTrue(wrap(right.targets[1].yaw - 178.0) > 0)

        val (up, down) = planSweeps(false, 1, false, Pose(5.0, 0.0), .5, 1f)
        assertTrue(up.targets[1].pitch > 0 && down.targets[1].pitch < 0)
        for (sweep in listOf(up, down)) {
            assertTrue(abs(sweep.targets.last().pitch) + sweep.vfov / 2 > 90)
            assertTrue(sweep.canFinish(sweep.targets.size))
            assertTrue(sweep.targets.zipWithNext().all { (a, b) -> abs(a.pitch - b.pitch) <= sweep.vfov * .6 + .0001 })
        }
        val limit = startLimit(true, .5, 1f)
        assertTrue(planSweeps(false, 1, false, Pose(5.0, limit), .5, 1f).single().targets.last().pitch < 0)
        for (tangent in listOf(.35, .5, 1.05)) for (pitch in -10..10) {
            val start = Pose(0.0, pitch / 10.0 * startLimit(true, tangent, 1f))
            assertTrue(planSweeps(false, 1, false, start, tangent, 1f).isNotEmpty())
        }
    }

    @Test fun levelLineSnapsWithHysteresis() {
        assertFalse(levelled(1.4, false))
        assertTrue(levelled(-.9, false))
        assertTrue(levelled(2.4, true))
        assertFalse(levelled(-2.6, true))
    }

    @Test fun pinholeFootprintsCoverTheWholeSphereIncludingBothPolesAndSeam() {
        for (rotation in 0..1) for (tangent in listOf(.35, .55, 1.05)) {
            val sweep = planSweeps(true, rotation, false, Pose(179.0, 12.0), tangent, 1f).single()
            assertFalse(sweep.canFinish(sweep.targets.size - 1))
            for (yaw in -180..180 step 5) for (pitch in -90..90 step 5) {
                val p = Math.toRadians(pitch.toDouble())
                assertTrue("hole at $yaw $pitch, rotation $rotation, tangent $tangent", sweep.targets.any {
                    val y = Math.toRadians(yaw - it.yaw)
                    val t = Math.toRadians(it.pitch)
                    val z = sin(t) * sin(p) + cos(t) * cos(p) * cos(y)
                    val x = cos(p) * sin(y)
                    val up = cos(t) * sin(p) - sin(t) * cos(p) * cos(y)
                    abs(x) < z * tan(Math.toRadians(sweep.hfov / 2)) && abs(up) < z * tan(Math.toRadians(sweep.vfov / 2))
                })
            }
        }
    }

    @Test fun dwellRejectsRollSkippedUpdatesAndPassingThrough() {
        val dwell = Dwell()
        val near = Pose(179.0, 0.0).errorTo(Pose(-179.0, 0.0))
        assertEquals(2.0, near.right, .01)
        assertFalse(dwell.ready(0, near))
        assertFalse(dwell.ready(500_000_000, near))
        assertFalse(dwell.ready(600_000_000, near.copy(roll = 12.0)))
        assertFalse(dwell.ready(700_000_000, near))
        assertFalse(dwell.ready(800_000_000, near))
        assertFalse(dwell.ready(900_000_000, near))
        assertFalse(dwell.ready(1_000_000_000, near))
        assertTrue(dwell.ready(1_100_000_000, near))
    }

    @Test fun requestRejectsIncompleteSpheresAndInvalidResults() {
        val sweep = planSweeps(true, 0, false, Pose(-20.0, 0.0), .5, 1f).single()
        val frames = sweep.targets.mapIndexed { i, pose -> Frame(File("$i.jpg"), pose) }
        fun request(inputs: List<Frame>) = StitchRequest(sweep, inputs, File("result.jpg"), Long.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) { request(frames.dropLast(1)) }
        val request = request(frames)
        assertEquals(320L shl 20, request.budget)
        assertEquals(340.0, request.heading, .01)
        assertEquals(0f, request.relativeYaw(frames.first().pose), .001f)
        val stats = longArrayOf(4000, 2000, frames.size.toLong(), 1, 200, 21, 1)
        assertTrue(request.result(0, stats).loop)
        assertThrows(CancellationException::class.java) { request.result(7, stats) }
        assertThrows(IOException::class.java) { request.result(2, stats) }
        assertThrows(IOException::class.java) { request.result(0, stats.clone().apply { set(3, 0) }) }
        assertThrows(IOException::class.java) { request.result(0, stats.clone().apply { set(1, 2010) }) }
    }

    @Test fun viewerWrapsAndStopsAtThePoles() {
        val view = ViewAngle(175f).move(-100f, 5000f, 10f, 500)
        assertEquals(-168f, view.yaw, .01f)
        assertEquals(89.9f, view.pitch, .01f)
        assertEquals(35f, view.fov, .01f)
        assertEquals(110f, view.move(0f, 0f, .1f, 200).fov, .01f)
    }
}
