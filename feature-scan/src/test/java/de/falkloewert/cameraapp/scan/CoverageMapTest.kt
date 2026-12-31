package de.falkloewert.cameraapp.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class CoverageMapTest {
    private val map = CoverageMap()
    private val start = Point(0f, 0f, 0f)
    private val ahead = Point(0f, 0f, -1f)
    private val wall = Point(0f, 0f, -2f)
    private val back = Point(0f, 0f, 1f)
    private val k = CameraIntrinsicsData(160, 90, 120f, 120f, 80f, 45f)
    private val depth = MiniDepth(1, 1, shortArrayOf(2000), k)

    private fun photo(id: Int, x: Float) = CoveragePhoto(id,
        LensPose(start.copy(x = x), Point(1f, 0f, 0f), Point(0f, 1f, 0f), back), k, depth)

    @Test fun sameImageAndRestingPhoneAreNotAveragedAgain() {
        assertTrue(map.begin(1, start, ahead))
        assertFalse(map.begin(1, start.copy(x = 1f), ahead))
        repeat(600) {
            val jitter = if (it % 2 == 0) .003f else -.003f
            assertFalse(map.begin(it + 2L, start.copy(x = jitter), ahead))
        }
        assertTrue(map.begin(1000, start.copy(x = .02f), ahead))
        assertEquals(CoverageMap.Sample.STEP, map.sample)
        val turned = ScanPose(start, .04f, 0f).forward
        assertTrue(map.begin(1001, start.copy(x = .02f), turned))
        assertEquals(CoverageMap.Sample.PAN, map.sample)
        map.interrupt()
        assertTrue(map.begin(1002, start.copy(x = .02f), turned))
    }

    @Test fun patchesMoveVanishAndRespectTheBudget() {
        val small = CoverageMap(2)
        small.apply(PatchChange(1, wall, back))
        small.apply(PatchChange(1, wall.copy(z = -2.02f), back))
        assertEquals(-2.02f, small.marks.single().point.z)
        small.apply(PatchChange(2, wall, back))
        assertNull(small.apply(PatchChange(3, wall, back)))
        assertEquals(2, small.marks.size)
        small.apply(PatchChange(1, null, back))
        small.apply(PatchChange(9, null, back))
        assertEquals(1, small.marks.size)
        assertEquals(2, small.totalAdded)
    }

    @Test fun slowDriftIsCheckedAgainButFinishedPatchStaysFinished() {
        map.coverage.onPhotoKept(photo(0, 0f), null, map.marks)
        val mark = map.apply(PatchChange(1, wall, back))!!
        assertEquals(CoverageLevel.FEW, mark.level)
        // Each step is small. Behind the measured depth plus tolerance the photo no longer shows it.
        for (i in 1..12) map.apply(PatchChange(1, wall.copy(z = -2f - .02f * i), back))
        assertEquals(CoverageLevel.MISSING, mark.level)
        map.apply(PatchChange(1, wall, back))
        map.coverage.onPhotoKept(photo(1, -.4f), null, map.marks)
        map.coverage.onPhotoKept(photo(2, .4f), null, map.marks)
        assertEquals(CoverageLevel.ENOUGH, mark.level)
        map.apply(PatchChange(1, wall.copy(z = -2.4f), back))
        assertEquals(CoverageLevel.ENOUGH, mark.level)
        assertEquals(-2.4f, mark.point.z)
        assertFalse(map.coverage.canEvict(1, map.marks))
        map.apply(PatchChange(1, null, back))
        assertTrue(map.coverage.canEvict(1, map.marks))
    }

    @Test fun paddedDepthIsPackedInOrder() {
        val data = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        data.position(4)
        for (x in 0..2) for (y in 0..2) data.putShort(4 + y * 16 + x * 4, (1500 + 10 * y + x).toShort())
        val out = ShortArray(9)
        DepthGrid(3, 3, data, 16, 4).copyTo(out)
        assertArrayEquals(shortArrayOf(1500, 1501, 1502, 1510, 1511, 1512, 1520, 1521, 1522), out)
    }

    @Test fun centerUsesTheFrontPatchAndFindsCloseWalls() {
        val identity = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        assertNull(centerLevel(emptyList(), identity))
        val far = CoverageMap.Mark(wall)
        map.coverage.onPhotoKept(photo(0, 0f), null, listOf(far))
        assertEquals(CoverageLevel.FEW, centerLevel(listOf(far), identity))
        val near = CoverageMap.Mark(Point(.1f, .05f, -.6f))
        assertEquals(CoverageLevel.MISSING, centerLevel(listOf(far, near), identity))
        assertNull(centerLevel(listOf(CoverageMap.Mark(Point(1f, 0f, -2f))), identity))
    }
}
