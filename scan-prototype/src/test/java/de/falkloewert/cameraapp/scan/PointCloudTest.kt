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

    @Test fun extendedPlyCanBePreviewedWithoutLoadingTheModel() {
        val p = Point(.3f, .9f, -2f, 0x112233)
        val model = Model(Point(0f, 0f, 0f), Point(0f, 0f, 1f), listOf(Gaussian(p, .014f, .75f)))
        val out = ByteArrayOutputStream()
        PointCloudFile.write(out, listOf(p), model)
        val bytes = out.toByteArray()
        assertEquals(Scene(listOf(p), model), PointCloudFile.scene(bytes.inputStream()))
        val cut = bytes.copyOf(bytes.size - 1)
        assertEquals(listOf(p), PointCloudFile.read(cut.inputStream()))
        assertThrows(EOFException::class.java) { PointCloudFile.scene(cut.inputStream()) }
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
