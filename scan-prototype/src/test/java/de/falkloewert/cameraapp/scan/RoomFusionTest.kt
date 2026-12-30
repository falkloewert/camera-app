package de.falkloewert.cameraapp.scan

import java.util.Random
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RoomFusionTest {
    private val k = CameraIntrinsicsData(160, 90, 120f, 120f, 80f, 45f)
    private val out = MeshSnapshot()
    private val patches = HashMap<Long, PatchChange>()
    private val random = Random(7)

    /** Straight ahead, with one error for the whole image as ARCore produces it, plus an optional box in front. */
    private fun frame(x: Float, wall: Float, error: Float = 0f, box: Float = 0f, half: Float = .3f) = DepthFrame().apply {
        resize(160, 90)
        k = this@RoomFusionTest.k
        pose = LensPose(Point(x, 0f, 0f), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
        for (v in 0 until 90) for (u in 0 until 160) {
            val px = x + (u + .5f - 80) / 120 * box
            val py = (45 - v - .5f) / 120 * box
            val z = if (box > 0 && abs(px) < half && abs(py) < half) box else wall
            mm[v * 160 + u] = ((z + error) * 1000).toInt().toShort()
            rgb[v * 160 + u] = 0x204060
        }
    }

    private fun RoomFusion.mesh(light: Float = 0f) = snapshot(out, 1f, { light }) { c ->
        if (c.point == null) patches.remove(c.key) else patches[c.key] = c
    }

    private fun vertices() = List(out.vertices.limit() / MeshSnapshot.STRIDE) {
        val o = it * MeshSnapshot.STRIDE
        Point(out.vertices.getFloat(o), out.vertices.getFloat(o + 4), out.vertices.getFloat(o + 8), out.vertices.getInt(o + 12))
    }

    private fun shown() = vertices().let { all -> List(out.triangles.limit()) { all[out.triangles[it]] } }

    @Test fun manyWrongDepthImagesAverageToOneClosedWall() {
        val fusion = RoomFusion()
        repeat(120) { fusion.integrate(frame(random.nextFloat() * .6f - .3f, 2f, .15f * random.nextGaussian().toFloat())) }
        fusion.mesh()
        val points = shown()
        assertTrue(points.isNotEmpty())
        // One image is off by 15 cm here.
        assertEquals(-2f, points.map { it.z }.average().toFloat(), .04f)
        assertTrue(points.all { abs(it.z + 2f) < .08f })
        // One layer without holes: the middle square metre has a vertex for each voxel column.
        val columns = points.filter { abs(it.x) < .5f && abs(it.y) < .5f }.map { floor(it.x / VOXEL) to floor(it.y / VOXEL) }.toSet()
        assertTrue("${columns.size}", columns.size > 560)
        assertTrue(patches.values.all { it.normal.z > .95f })
        assertTrue(patches.values.any { it.point!!.rgb == 0x204060 })
        // The same color as RGB 565 behind the light.
        assertTrue(points.count { it.rgb ushr 16 == (0x20 shr 3 shl 11 or (0x40 shr 2 shl 5) or (0x60 shr 3)) } > points.size * .9)
    }

    @Test fun objectStandsClearOfTheWallWithoutSurfaceInBetween() {
        val fusion = RoomFusion()
        repeat(60) { fusion.integrate(frame(it * .01f - .3f, 2.5f, box = 1.5f)) }
        fusion.mesh()
        val points = shown()
        assertTrue(points.any { abs(it.z + 1.5f) < .03f })
        assertTrue(points.any { abs(it.z + 2.5f) < .03f })
        assertTrue(points.none { it.z < -1.65f && it.z > -2.35f })
        assertTrue(points.filter { it.z > -1.65f }.all { abs(it.x) < .36f && abs(it.y) < .36f })
    }

    /** The paused view leaves out what faces away, so every triangle has to face the free space. */
    @Test fun trianglesFaceTheCameraOnEverySideOfAnObject() {
        val fusion = RoomFusion()
        repeat(60) { fusion.integrate(frame(it * .02f - .6f, 2.5f, box = 1.5f)) }
        fusion.mesh()
        val sides = IntArray(3)
        for ((a, b, c) in shown().chunked(3)) {
            val ux = b.x - a.x; val uy = b.y - a.y; val uz = b.z - a.z
            val vx = c.x - a.x; val vy = c.y - a.y; val vz = c.z - a.z
            val n = floatArrayOf(uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
            val size = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
            if (size < 1e-6f) continue
            if (n[2] / size > .8f) sides[0]++
            if (n[2] / size < -.3f) sides[1]++
            // The left side of the box looks to the left, the right side to the right.
            if (abs(n[0]) / size > .8f && abs(a.x) > .2f && a.z > -1.7f && n[0] * a.x < 0) sides[2]++
        }
        assertTrue(sides.toList().toString(), sides[0] > 1000 && sides[1] == 0 && sides[2] == 0)
    }

    @Test fun measuredDepthPrevailsOverGuessedDepth() {
        val fusion = RoomFusion()
        repeat(40) {
            fusion.integrate(frame(it * .01f - .2f, 2f, .1f).apply {
                // Measured in the left half only, and not trusted in its lower part.
                val raw = ShortArray(mm.size) { i -> if (i % 160 < 80) 2000 else 0 }
                prefer(raw, ByteArray(mm.size) { i -> if (i / 160 < 60) 200.toByte() else 90 })
            })
        }
        fusion.mesh()
        fun depth(x: Float, y: Float) = shown().filter { abs(it.x - x) < .15f && abs(it.y - y) < .1f }.map { -it.z }.average().toFloat()
        assertEquals(2f, depth(-.7f, .3f), .02f)
        assertEquals(2.1f, depth(.7f, .3f), .02f)
        assertEquals(2.1f, depth(-.7f, -.5f), .02f)
    }

    @Test fun oneImageOrASmallFragmentShowsNothing() {
        val fusion = RoomFusion()
        fusion.integrate(frame(0f, 2f))
        fusion.mesh()
        assertEquals(0, out.triangles.limit())
        assertTrue(patches.isEmpty())
        // Only a scrap of 20 cm has depth at all.
        val scrap = RoomFusion()
        repeat(30) { i ->
            scrap.integrate(frame(i * .01f, 0f, box = 1f, half = .1f))
        }
        scrap.mesh()
        assertEquals(0, out.triangles.limit())
        assertTrue(patches.isEmpty())
    }

    @Test fun removedObjectLeavesTheMeshAndReportsItsPatches() {
        val fusion = RoomFusion()
        repeat(12) { fusion.integrate(frame(it * .02f, 2.5f, box = 1.5f)) }
        fusion.mesh()
        assertTrue(patches.values.any { it.point!!.z > -1.7f })
        repeat(60) { fusion.integrate(frame(it * .01f, 2.5f)) }
        fusion.mesh()
        assertTrue(shown().none { it.z > -2.3f })
        assertTrue(patches.values.none { it.point!!.z > -1.7f })
        val before = patches.size
        fusion.snapshot(out, 1f, { 0f }) { fail("Nothing changed") }
        assertEquals(before, patches.size)
    }

    @Test fun lightRisesSlowlyAndStops() {
        val fusion = RoomFusion()
        repeat(12) { fusion.integrate(frame(it * .02f, 2f)) }
        fun now() = shown().map { it.rgb shr 8 and 255 }.average()
        fusion.mesh()
        assertEquals(0.0, now(), .1)
        assertFalse(fusion.fading)
        fusion.snapshot(out, .25f, { 1f }) { }
        assertTrue(now() in 80.0..100.0)
        assertTrue(fusion.fading)
        repeat(4) { fusion.snapshot(out, .25f, { 1f }) { } }
        assertEquals(255.0, now(), .1)
        assertFalse(fusion.fading)
    }
}
