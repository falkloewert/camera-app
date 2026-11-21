package net.sourceforge.opencamera.test;

import net.sourceforge.opencamera.ImageSaver;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests for hardware-independent panorama calculations
 * (memory sample sizing and GPano XMP photosphere metadata).
 */
public class PanoramaLogicTest {

    @Test
    public void testComputePanoramaSampleSizeFitsBudget() {
        // 10 frames of 1440x1080 RGBA = ~62 MB; maxMemory 256 MB -> budget 128 MB -> sample 1
        long maxMemory = 256L * 1024 * 1024;
        assertEquals(1, ImageSaver.computePanoramaSampleSize(1440, 1080, 10, maxMemory));
    }

    @Test
    public void testComputePanoramaSampleSizeScalesInPowersOfTwo() {
        // 17 frames of 4000x3000 RGBA = ~816 MB; maxMemory 256 MB -> budget 128 MB
        // sample=2 -> 204 MB > 128 MB; sample=4 -> 51 MB <= 128 MB
        long maxMemory = 256L * 1024 * 1024;
        assertEquals(4, ImageSaver.computePanoramaSampleSize(4000, 3000, 17, maxMemory));
    }

    @Test
    public void testComputePanoramaSampleSizeCapsAt16() {
        long tinyMemory = 1024L * 1024; // 1 MB
        assertEquals(16, ImageSaver.computePanoramaSampleSize(8000, 6000, 17, tinyMemory));
    }

    @Test
    public void testComputePanoramaSampleSizeHandlesInvalidInput() {
        long maxMemory = 256L * 1024 * 1024;
        assertEquals(1, ImageSaver.computePanoramaSampleSize(0, 1080, 5, maxMemory));
        assertEquals(1, ImageSaver.computePanoramaSampleSize(1440, 0, 5, maxMemory));
        assertEquals(1, ImageSaver.computePanoramaSampleSize(1440, 1080, 0, maxMemory));
    }

    @Test
    public void testHorizontalPanoramaXmpNormalAndCappedAt360() {
        // 6 pics at 60 deg / 3 pics_per_screen = 120 deg -> full_width = 3 * width
        ImageSaver.PanoramaXmpMetadata meta = ImageSaver.computePanoramaXmp(
                4000, 1500, 60.0f, 3, 6, false);
        assertEquals(120.0f, meta.totalAngle, 1.0e-4f);
        assertEquals(12000, meta.fullWidth);
        assertEquals(6000, meta.fullHeight);
        assertEquals(4000, meta.croppedLeft);
        assertEquals(2250, meta.croppedTop);
        assertTrue(meta.croppedLeft >= 0);
        assertTrue(meta.croppedTop >= 0);

        // Regression test (2026-09-25): 17 pics exceeding 360 deg must cap at 360 deg with non-negative crop
        ImageSaver.PanoramaXmpMetadata full360 = ImageSaver.computePanoramaXmp(
                11158, 1920, 70.0f, 3, 17, false);
        assertEquals(360.0f, full360.totalAngle, 1.0e-4f);
        assertEquals(11158, full360.fullWidth);
        assertEquals(0, full360.croppedLeft);
        assertTrue(full360.fullHeight >= full360.height);
        assertTrue(full360.croppedTop >= 0);
    }

    @Test
    public void testVerticalPanoramaXmpNormalAndCappedAt180() {
        // 5 pics at 54 deg / 3 pics_per_screen = 90 deg -> full_height = 2 * height, full_width = 2 * full_height
        ImageSaver.PanoramaXmpMetadata meta = ImageSaver.computePanoramaXmp(
                1440, 3000, 54.0f, 3, 5, true);
        assertEquals(90.0f, meta.totalAngle, 1.0e-4f);
        assertEquals(6000, meta.fullHeight);
        assertEquals(12000, meta.fullWidth);
        assertTrue(meta.croppedLeft >= 0);
        assertTrue(meta.croppedTop >= 0);
        assertEquals((12000 - 1440) / 2, meta.croppedLeft);
        assertEquals((6000 - 3000) / 2, meta.croppedTop);

        // Vertical panorama exceeding 180 deg caps at 180 deg
        ImageSaver.PanoramaXmpMetadata capped = ImageSaver.computePanoramaXmp(
                1440, 5000, 60.0f, 3, 12, true);
        assertEquals(180.0f, capped.totalAngle, 1.0e-4f);
        assertEquals(5000, capped.fullHeight);
        assertEquals(10000, capped.fullWidth);
        assertEquals(0, capped.croppedTop);
        assertTrue(capped.croppedLeft >= 0);
    }

    @Test
    public void testBuildPanoramaXmpXmlContainsAllRequiredGPanoTags() {
        ImageSaver.PanoramaXmpMetadata meta = ImageSaver.computePanoramaXmp(
                4000, 1500, 60.0f, 3, 6, false);
        String xml = ImageSaver.buildPanoramaXmpXml(meta);

        assertTrue(xml.contains("GPano:ProjectionType=\"equirectangular\""));
        assertTrue(xml.contains("GPano:FullPanoWidthPixels=\"12000\""));
        assertTrue(xml.contains("GPano:FullPanoHeightPixels=\"6000\""));
        assertTrue(xml.contains("GPano:CroppedAreaImageWidthPixels=\"4000\""));
        assertTrue(xml.contains("GPano:CroppedAreaImageHeightPixels=\"1500\""));
        assertTrue(xml.contains("GPano:CroppedAreaLeftPixels=\"4000\""));
        assertTrue(xml.contains("GPano:CroppedAreaTopPixels=\"2250\""));
    }
}
