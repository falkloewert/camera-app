package de.falkloewert.cameraapp.scan

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PointCloudTest {
    @Test fun coloredPointsSurviveRoundTrip() {
        val points = listOf(Point(-2f, .8f, 4f, 0x98ff14), Point(5f, -1.5f, 0f, 0x0112ee))
        val out = ByteArrayOutputStream()
        PointCloudFile.write(out, points)
        val bytes = out.toByteArray()
        assertArrayEquals(byteArrayOf(1, 18, -18), bytes.takeLast(3).toByteArray())
        assertEquals(points, PointCloudFile.read(bytes.inputStream()))
        assertThrows(EOFException::class.java) { PointCloudFile.read(bytes.copyOf(bytes.size - 1).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { PointCloudFile.read("Not a scan".byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) { PointCloudFile.write(out, emptyList()) }
    }

    @Test fun pointsOfAnEarlierSplatExperimentCanStillBeRead() {
        val points = listOf(Point(.3f, .9f, -2f, 0x112233))
        val out = ByteArrayOutputStream()
        PointCloudFile.write(out, points)
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        val later = text.replace("scan v1", "scan v2")
            .replace("end_header", "element camera 1\nproperty float x\nelement gaussian 7\nproperty float sigma\nend_header") + "rest"
        assertEquals(points, PointCloudFile.read(later.byteInputStream(Charsets.ISO_8859_1)))
    }

    @Test fun filesWithTheEarlierHeaderStillOpen() {
        val points = listOf(Point(.3f, .9f, -2f, 0x112233))
        val out = ByteArrayOutputStream()
        PointCloudFile.write(out, points)
        val legacy = String(out.toByteArray(), Charsets.ISO_8859_1)
            .replace("comment 3D scan v1", "comment Room scan v1")
        assertEquals(points, PointCloudFile.read(legacy.byteInputStream(Charsets.ISO_8859_1)))
    }

    @Test fun yuvUsesCropAndInterleavedChroma() {
        val luma = ByteBuffer.wrap(byteArrayOf(16, 16, 82, 82, 0, 0, 16, 16, 82, 82))
        val chroma = byteArrayOf(-128, -128, 90, -16)
        val sampler = CameraColor(4, 2, floatArrayOf(2f, 0f, 4f, 0f, 2f, 2f),
            Channel(luma, 6, 1), Channel(ByteBuffer.wrap(chroma), 4, 2),
            Channel(ByteBuffer.wrap(chroma).apply { position(1) }, 4, 2))
        assertEquals(0xff0100, sampler.sample(.1f, .75f))
        assertEquals(0xffffff, yuvColor(235, 128, 128))
        assertEquals(0, yuvColor(16, 128, 128))
    }
}
