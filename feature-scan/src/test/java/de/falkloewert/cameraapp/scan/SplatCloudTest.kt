package de.falkloewert.cameraapp.scan

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class SplatCloudTest {
    /** Brush's own column order and header, degree one: three view-dependent values per color channel. */
    private fun brushFile(vararg splats: FloatArray, comment: String = "3D scan start 1 2 3 0 0 -1"): ByteArray {
        val names = "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2".split(' ') + List(9) { "f_rest_$it" }
        val header = "ply\nformat binary_little_endian 1.0\ncomment Exported from Brush\ncomment $comment\n" +
            "element vertex ${splats.size}\n" + names.joinToString("") { "property float $it\n" } + "end_header\n"
        val body = ByteBuffer.allocate(splats.size * names.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        splats.forEach { s -> s.forEach(body::putFloat) }
        return header.toByteArray() + body.array()
    }

    private fun splat(z: Float, rotation: FloatArray = floatArrayOf(1f, 0f, 0f, 0f)) =
        floatArrayOf(.5f, 1f, z, ln(.2f), ln(.1f), ln(.01f), 0f) + rotation + FloatArray(12) { it.toFloat() }

    @Test fun rearrangesABrushFileForTheGpu() {
        val quarter = sqrt(.5f)
        // The second one is turned by 90 degrees around Z, its long side then points along Y.
        val cloud = SplatCloud.read(brushFile(splat(-1f), splat(-2f, floatArrayOf(quarter, 0f, 0f, quarter))).inputStream())
        assertEquals(2, cloud.count)
        assertEquals(1, cloud.rows)
        assertEquals(Point(1f, 2f, 3f), cloud.start?.eye)
        assertEquals(0f, cloud.start!!.yaw, 0f)
        fun shape(layer: Int, splat: Int) = List(4) { cloud.shape.get(4 * (layer * SPLAT_COLUMNS + splat) + it) }
        assertEquals(listOf(.5f, 1f, -2f, .5f), shape(0, 1))
        val (xx, xy, _, yy) = shape(1, 0)
        assertEquals(.04f, xx, 1e-6f)
        assertEquals(0f, xy, 1e-6f)
        assertEquals(.01f, yy, 1e-6f)
        assertEquals(.0001f, shape(2, 0)[1], 1e-7f)
        assertEquals(.01f, shape(1, 1)[0], 1e-6f)
        assertEquals(.04f, shape(1, 1)[3], 1e-6f)
        // File: all of red, then green, then blue. Texture: one color per layer.
        fun color(layer: Int) = List(3) { cloud.harmonics.get(4 * layer * SPLAT_COLUMNS + it) }
        assertEquals(4, cloud.harmonicLayers)
        assertEquals(listOf(0f, 1f, 2f).map(::half), color(0))
        assertEquals(listOf(3f, 6f, 9f).map(::half), color(1))
        assertEquals(listOf(5f, 8f, 11f).map(::half), color(3))
    }

    @Test fun halfFloats() {
        // Values from the IEEE 754 definition: 1, -2, 1/3 rounded, the largest one, the smallest normal one.
        val expected = mapOf(1f to 0x3c00, -2f to 0xc000, 1 / 3f to 0x3555, 65504f to 0x7bff, 1e9f to 0x7bff, 6.1035156e-5f to 0x0400, 0f to 0, 1e-9f to 0)
        expected.forEach { (value, bits) -> assertEquals("$value", bits, half(value).toInt() and 0xffff) }
    }

    @Test fun rejectsBrokenFiles() {
        val good = brushFile(splat(-1f))
        assertThrows(EOFException::class.java) { SplatCloud.read(good.copyOf(good.size - 1).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SplatCloud.read("ply\nformat ascii 1.0\n".byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SplatCloud.read(ByteArray(0).inputStream()) }
        assertNull(SplatCloud.read(brushFile(splat(-1f), comment = "SH degree: 1").inputStream()).start)
    }

    @Test fun filesWithTheEarlierStartCommentStillOpen() {
        val cloud = SplatCloud.read(
            brushFile(splat(-1f), comment = "Room scan start 1 2 3 0 0 -1").inputStream(),
        )
        assertEquals(Point(1f, 2f, 3f), cloud.start?.eye)
    }

    @Test fun drawsFarSplatsFirst() {
        val centers = floatArrayOf(0f, 0f, -1f, 0f, 0f, -3f, 0f, 0f, 2f, 0f, 0f, -2f)
        val order = IntArray(4)
        DepthOrder(centers).apply {
            sort(Point(0f, 0f, -1f), order)
            assertArrayEquals(intArrayOf(1, 3, 0, 2), order)
            sort(Point(0f, 0f, 1f), order)
            assertArrayEquals(intArrayOf(2, 0, 3, 1), order)
        }
    }

    @Test fun visitorStaysUprightAndOnTheLevel() {
        val start = ScanPose(Point(0f, 1.5f, 0f), 0f, 0f)
        // Finger to the right and down: the room follows it, so one looks left and up.
        val turned = start.turn(PI.toFloat() / 2, .5f)
        assertEquals(-1f, turned.copy(pitch = 0f).forward.x, 1e-6f)
        assertTrue(turned.forward.y > 0)
        assertEquals(0f, turned.right.y, 0f)
        assertTrue(turned.up.y > 0)
        val walked = turned.walk(0f, 2f, 0f).eye
        assertEquals(-2f, walked.x, 1e-6f)
        assertEquals(1.5f, walked.y, 0f)
        assertTrue(start.turn(0f, 9f).up.y > 0)
        val again = ScanPose.looking(turned.eye, turned.forward)
        assertEquals(turned.yaw, again.yaw, 1e-5f)
        assertEquals(turned.pitch, again.pitch, 1e-5f)
    }
}
