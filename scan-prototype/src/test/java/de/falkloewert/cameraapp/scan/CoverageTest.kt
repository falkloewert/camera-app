package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

class CoverageTest {
    private val k = CameraIntrinsicsData(1920, 1080, 1420f, 1420f, 960f, 540f)

    private fun uniformDepth(mm: Int): MiniDepth =
        MiniDepth(MINI_DEPTH_W, MINI_DEPTH_H, ShortArray(MINI_DEPTH_W * MINI_DEPTH_H) { mm.toShort() })

    private fun lookAt(eye: Point, target: Point): LensPose {
        val fx = target.x - eye.x
        val fy = target.y - eye.y
        val fz = target.z - eye.z
        val fl = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz)
        val back = Point(-fx / fl, -fy / fl, -fz / fl)
        // right = normalize(forward x (0,1,0)) = (-fz, 0, fx)
        var rx = -fz / fl
        var rz = fx / fl
        val rl = kotlin.math.hypot(rx, rz)
        if (rl > 1e-5f) { rx /= rl; rz /= rl } else { rx = 1f; rz = 0f }
        val right = Point(rx, 0f, rz)
        val up = Point(
            back.y * right.z - back.z * right.y,
            back.z * right.x - back.x * right.z,
            back.x * right.y - back.y * right.x,
        )
        return LensPose(eye, right, up, back)
    }

    @Test
    fun spinningInPlaceStaysFewAndSteppingSidewaysReachesEnough() {
        val wall = Point(0f, 1.4f, -2.0f)
        // 6 photos taken from the exact same spot with slightly different yaw (pure rotation).
        val spinPhotos = (0 until 6).map { i ->
            val yaw = (i - 2.5f) * 0.08f
            val target = Point(sin(yaw) * 2f, 1.4f, -cos(yaw) * 2f)
            CoveragePhoto(i, lookAt(Point(0f, 1.4f, 0f), target), k, uniformDepth(2000))
        }
        assertEquals(1, CoverageModel.distinctCount(wall, spinPhotos))
        assertEquals(CoverageLevel.FEW, CoverageLevel.fromDistinctCount(CoverageModel.distinctCount(wall, spinPhotos)))

        // 3 photos spaced 0.40 m apart sideways (~11 deg parallax at 2 m) -> reaches ENOUGH (3).
        val walkPhotos = listOf(-0.40f, 0f, 0.40f).mapIndexed { i, x ->
            CoveragePhoto(i, lookAt(Point(x, 1.4f, 0f), wall), k, uniformDepth(2000))
        }
        assertEquals(3, CoverageModel.distinctCount(wall, walkPhotos))
        assertEquals(CoverageLevel.ENOUGH, CoverageLevel.fromDistinctCount(CoverageModel.distinctCount(wall, walkPhotos)))
    }

    @Test
    fun distinctCountIsIndependentOfPhotoOrder() {
        val p = Point(0f, 1.2f, -2.0f)
        val photos = listOf(-0.5f, -0.45f, 0f, 0.05f, 0.5f).mapIndexed { i, x ->
            CoveragePhoto(i, lookAt(Point(x, 1.2f, 0f), p), k, uniformDepth(2000))
        }
        val forward = CoverageModel.distinctCount(p, photos)
        val reversed = CoverageModel.distinctCount(p, photos.reversed())
        val shuffled = CoverageModel.distinctCount(p, listOf(photos[2], photos[4], photos[0], photos[3], photos[1]))
        assertEquals(3, forward)
        assertEquals(forward, reversed)
        assertEquals(forward, shuffled)
    }

    @Test
    fun occludedWallBehindCloserSurfaceIsRejectedAndGrazingFloorPasses() {
        val eye = Point(0f, 1.4f, 0f)
        val nearWall = Point(0f, 1.4f, -1.5f)
        val farWallBehind = Point(0f, 1.4f, -3.5f)
        // Depth measured at 1.5 m: nearWall is visible, farWallBehind is occluded!
        val photo = CoveragePhoto(0, lookAt(eye, nearWall), k, uniformDepth(1500))
        assertTrue(CoverageModel.sees(photo, nearWall))
        assertFalse(CoverageModel.sees(photo, farWallBehind))

        // Photo without depth (occlusion unknown) does not claim near indoor surfaces, only far >= 5m.
        val noDepth = CoveragePhoto(1, lookAt(eye, nearWall), k, null)
        assertFalse(CoverageModel.sees(noDepth, nearWall))
        assertTrue(CoverageModel.sees(noDepth, Point(0f, 1.4f, -5.5f)))

        // Grazing floor: MiniDepth takes MAX valid depth per 5x5 cell so shallow floor is not falsely occluded.
        val gridW = 160
        val gridH = 90
        val buf = ByteBuffer.allocate(gridW * gridH * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until gridH) for (x in 0 until gridW) {
            // Sloped depth across each 5x5 block from 2200 mm to 2500 mm.
            val d = 2200 + (y % 5) * 75
            buf.putShort((y * gridW + x) * 2, d.toShort())
        }
        val mini = MiniDepth.fromDepthGrid(DepthGrid(gridW, gridH, buf, gridW * 2, 2))
        assertEquals(2500, mini.mmAtNormalized(0.5f, 0.5f))
    }

    @Test
    fun skippedCornerShowsAsGapInRingAndDisappearsAfterFillingIn() {
        val tracker = CoverageTracker()
        val marks = mutableListOf<RoomMap.Mark>()
        fun addWallPoints(x: Float, z: Float) {
            repeat(5) { j ->
                val m = RoomMap.Mark(Point(x + j * 0.05f, 1.2f, z), 0f)
                marks.add(m)
                tracker.onPointAdded(m)
            }
        }
        // Front wall (north, z = -2) has points & 3 parallax photos; right corner (east, x = +2) is skipped!
        addWallPoints(0f, -2f)
        listOf(-0.4f, 0f, 0.4f).forEachIndexed { i, x ->
            val ph = CoveragePhoto(i, lookAt(Point(x, 1.2f, 0f), Point(0f, 1.2f, -2f)), k, uniformDepth(2000))
            tracker.onPhotoKept(ph, null, marks)
        }
        val (partialBefore, enoughBefore) = tracker.sectorCoverage(Point(0f, 1.2f, 0f), 1f, 0f, marks)
        // North (sector 0) is ENOUGH; East (sector 6) has no points -> MISSING (0)!
        assertTrue((enoughBefore and (1 shl 0)) != 0)
        assertEquals(0, partialBefore and (1 shl 6))
        assertEquals(0, enoughBefore and (1 shl 6))

        // Now scan the skipped East corner from 3 parallax viewpoints.
        addWallPoints(2f, 0f)
        listOf(-0.4f, 0f, 0.4f).forEachIndexed { i, z ->
            val ph = CoveragePhoto(10 + i, lookAt(Point(0f, 1.2f, z), Point(2f, 1.2f, 0f)), k, uniformDepth(2000))
            tracker.onPhotoKept(ph, null, marks)
        }
        val (_, enoughAfter) = tracker.sectorCoverage(Point(0f, 1.2f, 0f), 1f, 0f, marks)
        assertTrue((enoughAfter and (1 shl 6)) != 0)
    }

    @Test
    fun fullBudgetProtectsEnoughSurfaceAndLocksInsteadOfDegrading() {
        val tracker = CoverageTracker(maxSlots = 3)
        val wall = Point(0f, 1.2f, -2f)
        val mark = RoomMap.Mark(wall, 0f)
        val marks = listOf(mark)
        tracker.onPointAdded(mark)

        val selector = CaptureSelector(maxFrames = 3)
        val sharp = LumaMetrics(120f, 20f)
        val xs = listOf(-0.4f, 0f, 0.4f)
        xs.forEachIndexed { i, x ->
            val pose = lookAt(Point(x, 1.2f, 0f), wall)
            val kept = selector.evaluate(i * 500_000_000L, pose, k, sharp) as CaptureDecision.Keep
            tracker.onPhotoKept(CoveragePhoto(kept.frame.id, pose, k, uniformDepth(2000)), null, marks)
        }
        assertEquals(CoverageLevel.ENOUGH, tracker.levelOf(mark))
        // None of the 3 essential photos may be evicted because removing any would drop wall below ENOUGH.
        for (f in selector.frames) {
            assertFalse(tracker.canEvictWithoutDegrading(f.id, marks))
        }
        // A 4th photo in a far area must NOT evict any of the 3; budgetLocked becomes true.
        val farPose = lookAt(Point(0f, 1.2f, 0f), Point(0f, 1.2f, 2f))
        assertFalse(selector.wants(3_000_000_000L, farPose) { tracker.canEvictWithoutDegrading(it.id, marks) })
        assertTrue(selector.budgetLocked)
        assertEquals(CoverageLevel.ENOUGH, tracker.levelOf(mark))
    }

    @Test
    fun coverageBinRoundTripsAndRejectsCorruptOrWrongLength() {
        val pts = listOf(Point(0f, 1.2f, -2f), Point(2f, 1.2f, 0f))
        val photos = listOf(-0.4f, 0f, 0.4f).mapIndexed { i, x ->
            CoveragePhoto(i, lookAt(Point(x, 1.2f, 0f), pts[0]), k, uniformDepth(2000))
        }
        val out = ByteArrayOutputStream()
        CoverageModel.writeCoverageBin(out, pts, photos)
        val raw = out.toByteArray()
        assertEquals(2, raw.size)
        assertEquals(CoverageLevel.ENOUGH.byteValue, raw[0])
        assertEquals(CoverageLevel.MISSING.byteValue, raw[1])

        val loaded = CoverageModel.readCoverageBin(ByteArrayInputStream(raw), 2)
        assertArrayEquals(raw, loaded)
        // Wrong length or invalid level byte -> null (graceful RGB fallback).
        assertNull(CoverageModel.readCoverageBin(ByteArrayInputStream(raw), 3))
        assertNull(CoverageModel.readCoverageBin(ByteArrayInputStream(byteArrayOf(0, 99)), 2))
    }

    @Test
    fun ceilingAimDoesNotPushUserBackToHorizon() {
        val survey = Survey()
        survey.aim(Point(0f, 0f, 0f), Point(0f, 0f, -1f))
        survey.aim(Point(0f, 0f, 0f), Point(0f, 0.95f, -0.31f))
        val hint = survey.coverageHint(
            elapsed = 5000,
            centerLevel = CoverageLevel.MISSING,
            centerDwellMs = 500,
            movingTooFast = false,
            recentBlurry = false,
            budgetLocked = false,
            enoughMask = 1,
        )
        assertEquals(0, hint)
    }
}
