package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.media.GpanoXmpInjector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class GpanoXmpInjectorTest {

    @Test
    fun buildEquirectangularXmpContainsRequiredImmichTags() {
        val xml = GpanoXmpInjector.buildEquirectangularXmp(2048, 1024, 45.0f)
        assertTrue(xml.contains("GPano:UsePanoramaViewer=\"True\""))
        assertTrue(xml.contains("GPano:ProjectionType=\"equirectangular\""))
        assertTrue(xml.contains("GPano:FullPanoWidthPixels=\"2048\""))
        assertTrue(xml.contains("GPano:FullPanoHeightPixels=\"1024\""))
        assertTrue(xml.contains("GPano:CroppedAreaImageWidthPixels=\"2048\""))
        assertTrue(xml.contains("GPano:CroppedAreaImageHeightPixels=\"1024\""))
        assertTrue(xml.contains("GPano:CroppedAreaLeftPixels=\"0\""))
        assertTrue(xml.contains("GPano:CroppedAreaTopPixels=\"0\""))
        assertTrue(xml.contains("GPano:PoseHeadingDegrees=\"45.0\""))
    }

    @Test
    fun injectXmpIntoJpegWritesValidApp1SegmentAndPreservesPayload() {
        val dummyJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), // SOI
            0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x11, 0x22, // fake body
            0xFF.toByte(), 0xD9.toByte(), // EOI
        )
        val xml = GpanoXmpInjector.buildEquirectangularXmp(2048, 1024)
        val result = GpanoXmpInjector.injectXmpIntoJpeg(dummyJpeg, xml)

        // Verify SOI
        assertEquals(0xFF.toByte(), result[0])
        assertEquals(0xD8.toByte(), result[1])
        // Verify APP1 marker
        assertEquals(0xFF.toByte(), result[2])
        assertEquals(0xE1.toByte(), result[3])

        val segLen = ((result[4].toInt() and 0xFF) shl 8) or (result[5].toInt() and 0xFF)
        val payloadBytes = result.copyOfRange(6, 4 + segLen)
        val payloadStr = String(payloadBytes, StandardCharsets.UTF_8)
        assertTrue(payloadStr.startsWith("http://ns.adobe.com/xap/1.0/\u0000"))
        assertTrue(payloadStr.contains("GPano:UsePanoramaViewer=\"True\""))

        // Verify original JPEG body + EOI follow intact right after APP1 segment
        val trailing = result.copyOfRange(4 + segLen, result.size)
        val expectedTrailing = dummyJpeg.copyOfRange(2, dummyJpeg.size)
        assertArrayEquals(expectedTrailing, trailing)
    }

    @Test(expected = IllegalArgumentException::class)
    fun injectXmpRejectsNonJpegInput() {
        GpanoXmpInjector.injectXmpIntoJpeg(byteArrayOf(0x00, 0x01, 0x02), "<x/>")
    }
}
