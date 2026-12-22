package de.falkloewert.cameraapp.feature.panorama

import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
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

    @Test fun facingAndErrorsStayCalmAtTheCeiling() {
        // Camera tilted up by `pitch` and rolled by `roll`, phone upright, looking to compass direction `yaw`.
        fun held(yaw: Double, pitch: Double, roll: Double): Attitude {
            val (y, p, r) = Triple(Math.toRadians(yaw), Math.toRadians(pitch), Math.toRadians(roll))
            val f = doubleArrayOf(sin(y) * cos(p), cos(y) * cos(p), sin(p))
            val right0 = doubleArrayOf(cos(y), -sin(y), 0.0)
            val up0 = doubleArrayOf(-sin(y) * sin(p), -cos(y) * sin(p), cos(p))
            val m = FloatArray(9)
            for (i in 0..2) {
                m[3 * i] = (cos(r) * right0[i] - sin(r) * up0[i]).toFloat()
                m[3 * i + 1] = (sin(r) * right0[i] + cos(r) * up0[i]).toFloat()
                m[3 * i + 2] = -f[i].toFloat()
            }
            return Attitude(m, 0)
        }
        for (pitch in listOf(0.0, 45.0, 89.0, -89.0)) for (yaw in listOf(-120.0, 10.0)) {
            val attitude = held(yaw, pitch, 3.0)
            val pose = attitude.pose(0, false)
            assertEquals(3.0, pose.roll, .1)
            assertEquals(yaw, attitude.facing(0, false), 3.1)
        }
        // A hair past the zenith the yaw flips by 180 degrees, the user still faces the same way.
        assertEquals(0.0, wrap(held(10.0, 91.0, 0.0).facing(0, false) - 10.0), .1)
        // The phone lies flat: gravity no longer tells portrait from landscape.
        assertEquals(1, held(0.0, 85.0, 0.0).rotation(1))
        assertEquals(0, held(0.0, 30.0, 0.0).rotation(1))
        // From the zenith a target 20 degrees lower lies straight below, on either side of the pole.
        for (pitch in listOf(89.0, 91.0)) {
            val error = held(10.0, pitch, 0.0).pose(0, false).errorTo(Pose(10.0, 70.0))
            assertEquals(0.0, error.right, .1)
            assertEquals(70.0 - pitch, error.up, .1)
        }
        val side = Pose(0.0, 0.0, 90.0).errorTo(Pose(10.0, 0.0))
        assertEquals(10.0, side.up, .01)
        assertEquals(0.0, side.right, .01)
    }

    @Test fun sweepsUseThePhysicalOrientationAndCalibratedFieldOfView() {
        assertFalse(validOptics(1.9, .4f))
        assertFalse(validOptics(.5, 0f))
        assertTrue(validOptics(.5, .5f))
        val horizontal = planSweep(false, 0, false, Pose(178.0, -21.0), .5, 1f)
        val vertical = planSweep(false, 1, false, Pose(5.0, 0.0), .5, 1f)
        assertEquals(Projection.HORIZONTAL, horizontal.projection)
        assertEquals(Projection.VERTICAL, vertical.projection)
        assertEquals(horizontal.hfov, vertical.vfov, .0001)
        assertEquals(horizontal.vfov, vertical.hfov, .0001)
        assertEquals(Projection.VERTICAL, planSweep(false, 0, true, Pose(0.0, 0.0), .5, 1f).projection)
        assertTrue(horizontal.targets.all { it.pitch == -21.0 })
        assertEquals(360.0, horizontal.targets.indices.sumOf {
            wrap(horizontal.targets[(it + 1) % horizontal.targets.size].yaw - horizontal.targets[it].yaw)
        }, .0001)
        // The ultra-wide lens sees far more, but near objects shift too much beyond this step.
        assertEquals(12, planSweep(false, 0, false, Pose(0.0, 0.0), .5, .5f).targets.size)
    }

    /** Takes all photos, always choosing among the open targets with [choose], and returns their indices. */
    private fun walk(sweep: Sweep, choose: (List<Int>) -> Int): List<Int> {
        val taken = mutableListOf<Int>()
        while (true) {
            val open = sweep.next(taken.minOrNull() ?: 0, taken.size)
            if (open.isEmpty()) return taken
            taken += choose(open)
            assertEquals("no gap", taken.size - 1, taken.max() - taken.min())
        }
    }

    @Test fun aHorizontalSweepGrowsAtBothEndsUntilTheRingIsClosed() {
        val sweep = planSweep(false, 0, false, Pose(178.0, 0.0), .5, 1f)
        val all = sweep.targets.indices.toSet()
        for (choose in listOf<(List<Int>) -> Int>({ it.first() }, { it.last() }, { it.maxBy { i -> i.mod(3) } })) {
            val taken = walk(sweep, choose)
            assertEquals(all, taken.map { it.mod(all.size) }.toSet())
            assertEquals(all.size, taken.size)
        }
        assertEquals(1, sweep.next(-3, all.size - 1).size)
        assertFalse(sweep.canFinish(0, 1))
        assertTrue(sweep.canFinish(-1, 2))
    }

    @Test fun aVerticalSweepReachesBothPolesFromAnyStart() {
        for (tangent in listOf(.35, .5, 1.05)) for (pitch in -90..90 step 5) {
            val sweep = planSweep(false, 1, false, Pose(5.0, pitch.toDouble()), tangent, 1f)
            val limit = startLimit(true, tangent, 1f)
            val pitches = sweep.targets.map { it.pitch }
            assertEquals(pitches.sorted(), pitches)
            assertEquals(pitch.toDouble().coerceIn(-limit, limit), pitches[sweep.start], .0001)
            assertTrue(pitches.first() - sweep.vfov / 2 < -90 && pitches.last() + sweep.vfov / 2 > 90)
            assertTrue(pitches.zipWithNext().all { (a, b) -> b - a <= minOf(sweep.vfov * .6, 32.0) + .0001 })
            // Up first: at the ceiling the way down stays open, all 180 degrees are possible.
            val up = walk(sweep) { it.first() }
            assertEquals(sweep.start, up.first())
            assertEquals(sweep.targets.indices.toSet(), up.toSet())
            assertEquals(sweep.targets.size, walk(sweep) { it.last() }.size)
            assertTrue(sweep.canFinish(0, sweep.targets.size))
        }
        val sweep = planSweep(false, 1, false, Pose(0.0, 0.0), .5, 1f)
        assertFalse(sweep.canFinish(sweep.start, 1))
        assertFalse(sweep.canFinish(sweep.start, 2))
        assertTrue(sweep.canFinish(sweep.start - 1, 3))
    }

    @Test fun levelLineSnapsWithHysteresis() {
        assertFalse(levelled(1.4, false))
        assertTrue(levelled(-.9, false))
        assertTrue(levelled(2.4, true))
        assertFalse(levelled(-2.6, true))
    }

    @Test fun pinholeFootprintsCoverTheWholeSphereIncludingBothPolesAndSeam() {
        for (rotation in 0..1) for (tangent in listOf(.35, .55, 1.05)) {
            val sweep = planSweep(true, rotation, false, Pose(179.0, 12.0), tangent, 1f)
            assertFalse(sweep.canFinish(0, sweep.targets.size - 1))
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

    private fun job(dir: File = File("."), attempts: Int = 1): PanoramaJob {
        val sweep = planSweep(true, 0, false, Pose(-20.0, 0.0), .5, 1f)
        val frames = sweep.targets.mapIndexed { i, pose -> Frame(File(dir, "$i.jpg"), pose) }
        return PanoramaJob(dir, sweep.projection, sweep.hfov, -20.0, 75.0, Instant.ofEpochMilli(5), MediaConfig("Album", "FK"), frames, attempts)
    }

    @Test fun requestChecksItsPhotosBudgetAndResult() {
        val job = job()
        fun request(job: PanoramaJob, bytes: Long = Long.MAX_VALUE) = StitchRequest(job, File("result.jpg"), bytes)
        assertThrows(IllegalArgumentException::class.java) { request(job.copy(frames = job.frames.take(1))) }
        assertThrows(IllegalArgumentException::class.java) { request(job.copy(frames = job.frames + job.frames.first())) }
        val request = request(job)
        assertEquals(640L shl 20, request.budget)
        assertEquals(320L shl 20, request(job.copy(attempts = 2)).budget)
        assertEquals(192L shl 20, request(job, 0).budget)
        assertEquals(0f, request.relativeYaw(job.frames.first().pose), .001f)
        val stats = longArrayOf(4000, 2000, job.frames.size.toLong(), 1, 200, 21, 1)
        assertTrue(request.result(0, stats).loop)
        assertThrows(CancellationException::class.java) { request.result(7, stats) }
        assertThrows(IOException::class.java) { request.result(2, stats) }
        assertThrows(IOException::class.java) { request.result(0, stats.clone().apply { set(3, 0) }) }
        assertThrows(IOException::class.java) { request.result(0, stats.clone().apply { set(1, 2010) }) }
    }

    @Test fun jobsSurviveTheProcess() {
        val dir = Files.createTempDirectory("job").toFile()
        try {
            assertNull(PanoramaJob.read(dir))
            val job = job(dir, attempts = 0)
            job.save()
            assertEquals(job, PanoramaJob.read(dir))
            assertFalse(job.stuck)
            val tried = job.copy(attempts = PanoramaJob.MAX_ATTEMPTS, uri = "content://media/1")
            tried.save()
            assertEquals(tried, PanoramaJob.read(dir))
            assertTrue(tried.stuck)
            File(dir, "job.json").writeText("{")
            assertNull(PanoramaJob.read(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun viewerWrapsAndStopsAtThePoles() {
        val view = ViewAngle(175f).move(-100f, 5000f, 10f, 500)
        assertEquals(-168f, view.yaw, .01f)
        assertEquals(89.9f, view.pitch, .01f)
        assertEquals(35f, view.fov, .01f)
        assertEquals(110f, view.move(0f, 0f, .1f, 200).fov, .01f)
    }
}
