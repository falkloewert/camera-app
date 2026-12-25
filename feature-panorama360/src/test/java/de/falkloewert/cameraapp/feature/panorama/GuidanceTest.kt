package de.falkloewert.cameraapp.feature.panorama

import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import androidx.compose.ui.geometry.Offset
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
    }

    /** Takes all photos, choosing among the open goals with [choose] and missing each by [miss] degrees. */
    private fun walk(sweep: Sweep, diopters: Float?, miss: Double = 0.0, choose: (List<Goal>) -> Goal): Pair<List<Pose>, Stretch> {
        val taken = mutableListOf<Pose>()
        var done: Stretch? = null
        while (true) {
            val open = sweep.next(done)
            if (open.isEmpty()) return taken to done!!
            val goal = choose(open)
            val sign = if (taken.size % 2 == 0) miss else -miss
            val pose = if (sweep.projection == Projection.VERTICAL) goal.pose.copy(pitch = (goal.pose.pitch + sign).coerceIn(-90.0, 90.0))
            else goal.pose.copy(yaw = wrap(goal.pose.yaw + sign))
            taken += pose
            val before = done?.let(sweep::covered) ?: 0.0
            done = sweep.add(done, goal, pose, diopters)
            assertTrue(sweep.covered(done) > before)
            assertTrue("endless", taken.size < 40)
        }
    }

    private val choices = listOf<(List<Goal>) -> Goal>({ it.first() }, { it.last() })

    @Test fun nearThingsNeedMorePhotos() {
        val sweep = planSweep(false, 0, false, Pose(0.0, 0.0), .5, .5f)
        assertEquals(32.0, sweep.step(null), 0.0)
        assertEquals(45.0, sweep.step(0f), 0.0)
        assertEquals(33.0, sweep.step(.5f), .01)
        assertEquals(20.0, sweep.step(3f), 0.0)
        // Tilting moves the phone more than turning around.
        val tall = planSweep(false, 1, false, Pose(0.0, 0.0), .5, .5f)
        assertEquals(28.0, tall.step(null), 0.0)
        assertEquals(28.0, tall.step(0f), 0.0)
        assertEquals(21.0, tall.step(1f), .01)
        // The lens sets the upper limit.
        assertEquals(33.0, planSweep(false, 0, false, Pose(0.0, 0.0), .5, 1f).step(0f), .1)
        val counts = listOf(0f, .5f, 1f, 3f).map { walk(sweep, it) { open -> open.first() }.first.size }
        assertEquals(counts.sorted(), counts)
        assertTrue("$counts", counts.first() == 8 && counts.last() == 18)
    }

    @Test fun aHorizontalSweepGrowsAtBothEndsUntilTheRingIsClosed() {
        for (diopters in listOf(null, 0f, 1f)) for (miss in listOf(0.0, 3.5)) for (choose in choices) {
            val sweep = planSweep(false, 0, false, Pose(178.0, -21.0), .5, 1f)
            val (taken, done) = walk(sweep, diopters, miss, choose)
            assertEquals(0.0, wrap(taken.first().yaw - 178), 4.0)
            assertTrue(taken.all { it.pitch == -21.0 })
            val yaws = taken.map { it.yaw.mod(360.0) }.sorted()
            val gaps = yaws.zipWithNext { a, b -> b - a } + (yaws.first() + 360 - yaws.last())
            assertTrue("$gaps", gaps.all { it > 5 && it <= sweep.step(diopters) + 5 + 2 * miss })
            assertEquals(360.0, sweep.covered(done), 0.0)
        }
        val sweep = planSweep(false, 0, false, Pose(178.0, 0.0), .5, 1f)
        val one = sweep.add(null, sweep.next(null).single(), Pose(178.0, 0.0), null)
        assertFalse(sweep.canFinish(null))
        assertFalse(sweep.canFinish(one))
        val (right, left) = sweep.next(one)
        assertTrue(wrap(right.pose.yaw - 178) > 0 && wrap(left.pose.yaw - 178) < 0 && left.before)
        // A step chosen in the narrow hallway does not stick once there is room again.
        val two = sweep.add(sweep.add(null, Goal(sweep.start), sweep.start, 2f), right, right.pose, 0f)
        assertEquals(20.0, two.low.step, 0.0)
        assertEquals(33.0, two.high.step, .1)
        assertTrue(sweep.canFinish(two))
    }

    @Test fun aVerticalSweepLooksStraightUpAndStraightDownFromAnyStart() {
        for (tangent in listOf(.35, .5, 1.05)) for (pitch in -90..90 step 5) for (choose in choices) for (miss in listOf(0.0, 3.5)) {
            val sweep = planSweep(false, 1, false, Pose(5.0, pitch.toDouble()), tangent, 1f)
            val (taken, done) = walk(sweep, 1f, miss, choose)
            val pitches = taken.map { it.pitch }.sorted()
            assertTrue("$pitches", pitches.first() <= -85 && pitches.last() >= 85)
            assertTrue("$pitches", pitches.zipWithNext().all { (a, b) -> b - a <= sweep.step(1f) + 5 + 2 * miss })
            assertTrue(sweep.canFinish(done))
            if (miss == 0.0) assertEquals(listOf(-90.0, 90.0), listOf(pitches.first(), pitches.last()).map { if (abs(abs(it) - 90) <= 5) sign(it) * 90 else it })
        }
        assertEquals(90.0, startLimit(true), 0.0)
        // Two photos of a tall panorama would still be wider than tall.
        val sweep = planSweep(false, 1, false, Pose(0.0, 0.0), .5, 1f)
        val one = sweep.add(null, Goal(sweep.start), sweep.start, null)
        assertFalse(sweep.canFinish(one))
        assertFalse(sweep.canFinish(sweep.add(one, sweep.next(one).first(), Pose(0.0, 25.0), null)))
        assertTrue(sweep.canFinish(sweep.add(one, sweep.next(one).first(), Pose(0.0, 40.0), null)))
    }

    @Test fun rollStaysReadableAtThePoles() {
        for (pole in listOf(90.0, -90.0)) {
            // A hair beside the pole the compass direction is arbitrary, the picture is not turned.
            for (yaw in listOf(10.0, 100.0, -170.0)) {
                val turned = if (pole > 0) yaw - 10 else 10 - yaw
                val now = Pose(yaw, pole * .9999, wrap(turned))
                assertEquals(0.0, now.errorTo(Pose(10.0, pole), alongMeridian = true).roll, .1)
            }
        }
        assertEquals(4.0, Pose(0.0, 20.0, 4.0).errorTo(Pose(0.0, 50.0), alongMeridian = true).roll, .001)
    }

    @Test fun pinholeFootprintsCoverTheWholeSphereIncludingBothPolesAndSeam() {
        for (rotation in 0..1) for (tangent in listOf(.35, .55, 1.05)) {
            val sweep = planSweep(true, rotation, false, Pose(179.0, 12.0), tangent, 1f)
            assertFalse(sweep.canFinish(Stretch(sweep.sphere.size - 1, End(0.0, 1.0), End(0.0, 1.0))))
            for (yaw in -180..180 step 5) for (pitch in -90..90 step 5) {
                val p = Math.toRadians(pitch.toDouble())
                assertTrue("hole at $yaw $pitch, rotation $rotation, tangent $tangent", sweep.sphere.any {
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

    @Test fun dwellFiresAtRestAndNotInPassing() {
        fun at(right: Double, roll: Double = 0.0) = TargetError(right, 0.0, roll)
        fun fires(sharp: Boolean = true, error: (Int) -> TargetError): Int? {
            val dwell = Dwell()
            return (0..1000 step 20).firstOrNull { dwell.ready(it * 1_000_000L, error(it), sharp) }
        }
        assertEquals(160, fires { at(2.0) })
        // Swinging through the ring at 20 degrees per second is no rest, a lasting slow drift is served in the end.
        assertNull(fires { at(it * .02 - 5) })
        assertEquals(600, fires { at(it * .006 - 3) })
        assertEquals(600, fires(sharp = false) { at(1.0) })
        assertNull(fires { at(0.0, roll = 12.0) })
        assertNull(fires { at(6.0) })
        assertEquals(460, fires { at(if (it < 300) 6.0 else 1.0) })
        // Missing readings: start over.
        val dwell = Dwell()
        assertFalse(dwell.ready(0, at(0.0)))
        assertFalse(dwell.ready(500_000_000, at(0.0)))
        assertTrue(dwell.ready(640_000_000, at(0.0)) || dwell.ready(660_000_000, at(0.0)))
    }

    private fun job(dir: File = File("."), attempts: Int = 1): PanoramaJob {
        val sweep = planSweep(true, 0, false, Pose(-20.0, 0.0), .5, 1f)
        val frames = sweep.sphere.mapIndexed { i, pose -> Frame(File(dir, "$i.jpg"), pose) }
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
        // A partial sweep carries no GPano (#345), a full turn does.
        val sweep = request(job.copy(projection = Projection.HORIZONTAL))
        for (xmp in 0L..1L) sweep.result(0, longArrayOf(9000, 2000, job.frames.size.toLong(), xmp, 200, 21, 0))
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
        val sphere = Coverage.of(4000, 2000, "")
        assertEquals(Coverage(false, 360f, 180f, 0f), sphere)
        val view = sphere.move(ViewAngle(175f, 0f, 85f), -.2f, 10f, 10f, 2f)
        assertEquals(-168f, view.yaw, .01f)
        assertEquals(89.9f, view.pitch, .01f)
        assertEquals(85f / 3, view.fov, .01f)
        assertEquals(110f, sphere.move(view, 0f, 0f, .1f, 2f).fov, .01f)
    }

    @Test fun viewerKnowsThePartAPanoramaShows() {
        // 120° wide, 60° high, the horizon 10° below its middle.
        val tag = "Panorama=\"horizontal\" FullPanoWidthPixels=\"3600\" CroppedAreaTopPixels=\"500\""
        assertEquals(Coverage(false, 120f, 60f, 10f), Coverage.of(1200, 600, tag))
        assertEquals(Coverage(false, 120f, 60f, 10f), Coverage.of(1200, 600, "GPano:FullPanoWidthPixels=\"3600\"\n GPano:CroppedAreaTopPixels=\"500\""))
        // A short vertical sweep may be wider than high, only the tag tells.
        assertEquals(Coverage(true, 60f, 70f), Coverage.of(700, 600, "Panorama=\"vertical\" FullPanoWidthPixels=\"3600\""))
        // One from before the tag.
        assertEquals(Coverage(true, 130f, 65f), Coverage.of(1000, 2000, "JFIF"))
    }

    @Test fun viewerStaysInsideAPanorama() {
        val high = 2.2f
        for (shown in listOf(Coverage(false, 120f, 60f, 10f), Coverage(true, 120f, 60f))) {
            val start = shown.start(high)
            for ((dx, dy) in listOf(9f to 9f, -9f to 9f, 9f to -9f, -9f to -9f)) for (zoom in listOf(1f, 1.5f, 3f)) {
                val view = shown.move(start, dx, dy, zoom, high)
                // No corner of the screen leaves the picture.
                for (x in listOf(-1, 0, 1)) for (y in listOf(-1, 0, 1)) {
                    val wide = tan(view.fov.toDouble() / 2 * PI / 180)
                    val a = if (shown.vertical) y * wide * high else x * wide
                    val b = if (shown.vertical) x * wide else y * wide * high
                    val p = view.pitch * PI / 180
                    val length = sqrt(a * a + b * b + 1)
                    val along = view.yaw + atan2(a, cos(p) - b * sin(p)) * 180 / PI
                    val across = asin((b * cos(p) + sin(p)) / length) * 180 / PI
                    assertTrue("$shown $view along $along", abs(along) <= shown.along / 2 + .01)
                    assertTrue("$shown $view across $across", abs(across - shown.middle) <= shown.across / 2 + .01)
                }
            }
            // Zoomed out it shows all of one direction, in the middle, and goes back to where it began.
            val far = shown.move(start, 9f, 9f, .01f, high)
            assertEquals(shown.middle, far.pitch, .01f)
            assertTrue(far.fov > start.fov)
        }
        // A closed ring has no end.
        val ring = Coverage(false, 360f, 60f)
        assertTrue(ring.move(ring.start(high).copy(yaw = 179f), -.2f, 0f, 1f, high).yaw < -170)
    }

    @Test fun aFlickGoesOnWhereTheFingerWent() {
        // One place every 8 ms. The curve fitted before made the shorter ones turn around.
        for (flick in listOf(listOf(200f), listOf(120f, 260f), listOf(60f, 200f, 330f), listOf(90f, 190f, 250f, 280f), listOf(40f, 160f, 330f, 480f, 560f))) {
            val speed = FingerSpeed(100)
            flick.forEachIndexed { i, x -> speed.moved(108 + 8L * i, Offset(-x, 0f)) }
            val end = 100 + 8L * flick.size
            assertEquals(-flick.last() / (8 * flick.size) * 1000, speed.lifted(end + 8, 1e6f).x, 1f)
            assertEquals(-5000f, speed.lifted(end + 8, 5000f).x, 1f)
            assertEquals(Offset.Zero, speed.lifted(end + 60, 1e6f))
        }
        // Only the last moments count: to the right, then quickly back.
        val back = FingerSpeed(0)
        for (i in 1..20) back.moved(8L * i, Offset(20f * i, 0f))
        for (i in 1..8) back.moved(160 + 8L * i, Offset(400f - 40f * i, 0f))
        assertEquals(-5000f, back.lifted(226, 1e6f).x, 1f)
        assertEquals(Offset.Zero, FingerSpeed(0).lifted(5, 1e6f))
    }

    @Test fun viewerDecodesWithinItsMemory() {
        assertEquals(1, sampleSize(4000, 2000))
        assertEquals(4, sampleSize(18592, 9296))
        assertEquals(2, sampleSize(20000, 900))
    }
}
