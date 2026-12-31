package de.falkloewert.cameraapp.scan

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class CoverageTest {
    private val k = CameraIntrinsicsData(160, 90, 120f, 120f, 80f, 45f)
    private val depth = MiniDepth(1, 1, shortArrayOf(2000), k)
    private val wall = Point(0f, 0f, -2f)
    private val eye = Point(0f, 0f, 0f)
    private val sharp = LumaMetrics(90f, 4f)
    private fun pose(x: Float) = LensPose(eye.copy(x = x), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
    private fun photo(id: Int, x: Float) = CoveragePhoto(id, pose(x), k, depth)

    private fun confirm(map: CoverageMap) {
        assertNotNull(map.apply(PatchChange(1, wall, Point(0f, 0f, 1f))))
    }

    @Test fun pivotAndSmallBaselinesDoNotFillWallButThreePairwiseAnglesDoInAnyOrder() {
        for (xs in listOf(listOf(0f, -.4f, .4f), listOf(.4f, -.4f, 0f))) {
            val tracker = CoverageTracker()
            val m = CoverageMap.Mark(wall)
            repeat(6) { i ->
                val rotated = ScanPose(eye, .035f * i, 0f)
                val p = LensPose(eye, rotated.right, rotated.up, Point(-rotated.forward.x, 0f, -rotated.forward.z))
                tracker.onPhotoKept(photo(i, 0f).copy(pose = p), null, listOf(m))
            }
            tracker.onPhotoKept(photo(6, -.25f), null, listOf(m))
            tracker.onPhotoKept(photo(7, .25f), null, listOf(m))
            assertEquals(CoverageLevel.FEW, m.level)
            xs.forEachIndexed { i, x -> tracker.onPhotoKept(photo(10 + i, x), null, listOf(m)) }
            assertEquals(CoverageLevel.ENOUGH, m.level)
            assertTrue(tracker.canEvict(0, listOf(m)))
        }
    }

    @Test fun missingOrCloserDepthAndWrongCropsDoNotCount() {
        val m = CoverageMap.Mark(wall)
        val ph = photo(0, 0f)
        assertTrue(CoverageModel.sees(ph, m))
        assertFalse(CoverageModel.sees(ph.copy(depth = null), m))
        assertFalse(CoverageModel.sees(ph.copy(intrinsics = k.copy(cx = 0f)), m))
        assertFalse(CoverageModel.sees(ph.copy(depth = MiniDepth(1, 1, shortArrayOf(0), k)), m))
        val crop = MiniDepth(2, 1, shortArrayOf(1000, 2000), k.copy(cx = 50f))
        assertFalse(CoverageModel.sees(ph.copy(depth = crop), m))
        val buf = ByteBuffer.allocate(160 * 90 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(160 * 90) { buf.putShort(it * 2, 2000) }
        val grid = DepthGrid(160, 90, buf, 320, 2)
        buf.putShort((45 * 160 + 81) * 2, 1100)
        assertFalse(CoverageModel.sees(ph.copy(depth = MiniDepth.fromDepthGrid(grid, k)), m))
    }

    @Test fun fullBudgetAndSharperDuplicateCannotRemoveEssentialView() {
        val map = CoverageMap()
        val selector = CaptureSelector(3)
        for (x in listOf(-.4f, 0f, .4f)) {
            val decision = selector.evaluate(0, pose(x), k, sharp) as CaptureDecision.Keep
            assertTrue(selector.complete(decision, depth, true, map))
        }
        confirm(map) // The wall appeared after the photos.
        val mark = map.marks.single()
        assertEquals(CoverageLevel.ENOUGH, mark.level)
        for (x in listOf(4f, .02f)) {
            val result = selector.evaluate(1, pose(x), k, sharp.copy(sharpness = 10f)) {
                map.coverage.canEvict(it.id, map.marks)
            }
            assertTrue(result is CaptureDecision.Reject)
        }
        assertEquals(listOf(0, 1, 2), selector.frames.map { it.id })
    }

    @Test fun failedJpegRestoresOldFrameAndSuccessfulReplacementClearsVisibility() {
        val map = CoverageMap()
        confirm(map)
        val selector = CaptureSelector()
        fun keep(quality: Float, written: Boolean, d: MiniDepth?) {
            val pick = selector.evaluate(0, pose(0f), k, sharp.copy(sharpness = quality)) as CaptureDecision.Keep
            assertEquals(written, selector.complete(pick, d, written, map))
        }
        keep(4f, true, depth)
        keep(6f, false, null)
        assertEquals(0, map.coverage.photos.single().id)
        assertEquals(0, selector.frames.single().id)
        assertEquals(CoverageLevel.FEW, map.marks.single().level)
        keep(7f, true, null)
        assertEquals(2, map.coverage.photos.single().id)
        assertEquals(CoverageLevel.MISSING, map.marks.single().level)
    }

    @Test fun replacementAcrossAllSlotsPreservesCompletedWallAndUpdatesFrames() {
        val map = CoverageMap()
        confirm(map)
        val selector = CaptureSelector()
        val last = MAX_CAPTURE_FRAMES - 1
        for (i in 0..last) {
            // The three contributing photos lie in different 64-bit words.
            val x = when (i) {
                0 -> -.4f
                65 -> 0f
                last -> .4f
                else -> 5f + .12f * i
            }
            val pick = selector.evaluate(i.toLong(), pose(x), k, sharp) as CaptureDecision.Keep
            assertTrue(selector.complete(pick, depth, true, map))
        }
        val pick = selector.evaluate(1000, pose(-5f), k, sharp) {
            map.coverage.canEvict(it.id, map.marks)
        } as CaptureDecision.Keep
        assertTrue(selector.complete(pick, depth, true, map))
        val ids = map.coverage.photos.map { it.id }
        assertEquals(MAX_CAPTURE_FRAMES, ids.size)
        assertTrue(ids.containsAll(listOf(0, 65, last, last + 1)))
        assertFalse(ids.contains(checkNotNull(pick.evicted).id))
        assertEquals(CoverageLevel.ENOUGH, map.marks.single().level)
    }

    @Test fun newPointWhileWritingCanVetoReplacement() {
        val map = CoverageMap()
        val selector = CaptureSelector(3)
        for (x in listOf(-.4f, 0f, .4f)) {
            val pick = selector.evaluate(0, pose(x), k, sharp) as CaptureDecision.Keep
            selector.complete(pick, depth, true, map)
        }
        val pending = selector.evaluate(1, pose(4f), k, sharp) {
            map.coverage.canEvict(it.id, map.marks)
        } as CaptureDecision.Keep
        confirm(map)
        assertFalse(selector.complete(pending, depth, true, map))
        assertEquals(CoverageLevel.ENOUGH, map.marks.single().level)
        assertEquals(listOf(0, 1, 2), selector.frames.map { it.id })
    }

    @Test fun emptySectorStaysOpenUntilItsOwnWallHasThreeViews() {
        val survey = Survey()
        survey.aim(eye, wall)
        val marks = List(5) { CoverageMap.Mark(wall.copy(y = it * .1f)) }
        val tracker = CoverageTracker()
        assertEquals(0, survey.snapshot(marks)!!.partial)
        for ((i, x) in listOf(-.4f, 0f, .4f).withIndex()) {
            tracker.onPhotoKept(photo(i, x), null, marks)
            val plan = survey.snapshot(marks)!!
            assertEquals(1, plan.partial)
            assertEquals(if (i == 2) 1 else 0, plan.enough)
        }
        val side = List(5) { CoverageMap.Mark(Point(2f, it * .1f, 0f), Point(-1f, 0f, 0f)) }
        assertEquals(1, survey.snapshot(marks + side)!!.partial)
        for ((i, z) in listOf(-.4f, 0f, .4f).withIndex()) {
            val lens = LensPose(eye.copy(z = z), Point(0f, 0f, 1f), pose(0f).up, Point(-1f, 0f, 0f))
            tracker.onPhotoKept(photo(i + 3, 0f).copy(pose = lens), null, marks + side)
        }
        assertEquals(1 or (1 shl 6), survey.snapshot(marks + side)!!.enough)
    }

    @Test fun binaryRoundTripKeepsPointOrderAndRejectsInvalidData() {
        val map = CoverageMap()
        map.coverage.onPhotoKept(photo(0, 0f), null, map.marks)
        repeat(8) { map.apply(PatchChange(it.toLong(), wall.copy(x = it * .3f), Point(0f, 0f, 1f))) }
        val out = ByteArrayOutputStream()
        CoverageModel.writeCoverageBin(out, map.marks)
        val bytes = out.toByteArray()
        val count = map.marks.size
        val expected = map.marks.map { if (it.point.x < 1.21f) 1.toByte() else 0.toByte() }.toByteArray()
        assertArrayEquals(expected, CoverageModel.readCoverageBin(bytes.inputStream(), count))
        assertNull(CoverageModel.readCoverageBin(bytes.inputStream(), count + 1))
        assertNull(CoverageModel.readCoverageBin(bytes.dropLast(1).toByteArray().inputStream(), count))
        bytes[3] = 2
        assertNull(CoverageModel.readCoverageBin(bytes.inputStream(), count))
    }
}
