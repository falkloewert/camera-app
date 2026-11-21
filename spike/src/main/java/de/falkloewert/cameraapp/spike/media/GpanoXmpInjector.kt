package de.falkloewert.cameraapp.spike.media

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM GPano XMP builder and JPEG APP1 injector for 360-degree equirectangular Photo Spheres.
 * Emits all required Immich / Google Photo Sphere GPano tags, including GPano:UsePanoramaViewer="True".
 */
object GpanoXmpInjector {

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"

    fun buildEquirectangularXmp(
        widthPx: Int,
        heightPx: Int,
        poseHeadingDegrees: Float = 0.0f,
    ): String {
        require(widthPx > 0 && heightPx > 0) { "Dimensions must be positive" }
        val heading = String.format(java.util.Locale.US, "%.1f", poseHeadingDegrees)
        return """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GPano="http://ns.google.com/photos/1.0/panorama/"
    GPano:UsePanoramaViewer="True"
    GPano:ProjectionType="equirectangular"
    GPano:FullPanoWidthPixels="$widthPx"
    GPano:FullPanoHeightPixels="$heightPx"
    GPano:CroppedAreaImageWidthPixels="$widthPx"
    GPano:CroppedAreaImageHeightPixels="$heightPx"
    GPano:CroppedAreaLeftPixels="0"
    GPano:CroppedAreaTopPixels="0"
    GPano:PoseHeadingDegrees="$heading"
    GPano:PosePitchDegrees="0.0"
    GPano:PoseRollDegrees="0.0"/>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
    }

    /**
     * Inserts a standard JPEG APP1 XMP segment right after the JPEG SOI (0xFF 0xD8) header.
     */
    fun injectXmpIntoJpeg(jpegBytes: ByteArray, xmpXml: String): ByteArray {
        require(jpegBytes.size >= 2 && jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte()) {
            "Input is not a valid JPEG (missing SOI 0xFFD8)"
        }
        val payload = (XMP_HEADER + xmpXml).toByteArray(StandardCharsets.UTF_8)
        val segmentLength = payload.size + 2
        require(segmentLength <= 0xFFFF) { "XMP payload exceeds JPEG APP1 64KB limit" }

        val out = ByteArrayOutputStream(jpegBytes.size + segmentLength + 2)
        // SOI
        out.write(0xFF)
        out.write(0xD8)
        // APP1 marker + length + payload
        out.write(0xFF)
        out.write(0xE1)
        out.write((segmentLength shr 8) and 0xFF)
        out.write(segmentLength and 0xFF)
        out.write(payload)
        // Remainder of original JPEG
        out.write(jpegBytes, 2, jpegBytes.size - 2)
        return out.toByteArray()
    }
}
