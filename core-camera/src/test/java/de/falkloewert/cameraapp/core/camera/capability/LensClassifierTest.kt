package de.falkloewert.cameraapp.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LensClassifierTest {

    @Test
    fun classifyUsesRelativeThresholds() {
        assertEquals(LensKind.ULTRA_WIDE, LensClassifier.classify(0.5f))
        assertEquals(LensKind.MAIN, LensClassifier.classify(1.0f))
        assertEquals(LensKind.MAIN, LensClassifier.classify(1.6f))
        assertEquals(LensKind.TELE, LensClassifier.classify(5.0f))
    }

    @Test
    fun relativeZoomFallsBackToOneForInvalidInput() {
        assertEquals(1f, LensClassifier.relativeZoom(0f, 6.9f), 0f)
        assertEquals(1f, LensClassifier.relativeZoom(6.9f, 0f), 0f)
    }

    @Test
    fun threeLensesUseMiddleAsReference() {
        val lenses = LensClassifier.classifyAll(
            listOf(RawLens("3", 11.2f), RawLens("1", 2.0f), RawLens("2", 6.9f)),
        )
        assertEquals(listOf("1", "2", "3"), lenses.map { it.physicalId })
        assertEquals(listOf(LensKind.ULTRA_WIDE, LensKind.MAIN, LensKind.TELE), lenses.map { it.kind })
        assertEquals(1f, lenses[1].relativeZoom, 0f)
    }

    @Test
    fun singleLensIsMain() {
        val lenses = LensClassifier.classifyAll(listOf(RawLens("0", 4.0f)))
        assertEquals(listOf(LensKind.MAIN), lenses.map { it.kind })
    }

    @Test
    fun noLensesGiveEmptyList() {
        assertTrue(LensClassifier.classifyAll(emptyList()).isEmpty())
    }

    @Test
    fun sensorsReportedTwiceStillFindTheMiddleLens() {
        // Pixel 9 Pro: every physical sensor appears twice.
        val raw = listOf(
            RawLens("3", 2.02f), RawLens("9", 2.02f), RawLens("2", 6.9f),
            RawLens("5", 6.9f), RawLens("4", 17.906f), RawLens("6", 17.906f),
        )
        val kinds = LensClassifier.classifyAll(raw).associate { it.physicalId to it.kind }
        assertEquals(LensKind.ULTRA_WIDE, kinds["3"])
        assertEquals(LensKind.MAIN, kinds["5"])
        assertEquals(LensKind.TELE, kinds["6"])
    }

    @Test
    fun anInSensorCropKeepsTheKindOfItsSensor() {
        // Pixel 9 Pro: each sensor also as 2x crop (half the diagonal), same focal length.
        val main = RawLens("2", 6.9f, sensorDiagonalMm = 12.0f)
        val lenses = LensClassifier.classifyAll(
            listOf(RawLens("3", 2.02f, 7.0f), RawLens("9", 2.02f, 3.5f), main, RawLens("5", 6.9f, 6.0f)),
            reference = main,
        ).associateBy { it.physicalId }
        assertEquals(LensKind.ULTRA_WIDE, lenses.getValue("9").kind)
        assertEquals(1.0f, lenses.getValue("9").relativeZoom, 0.05f)
        assertEquals(LensKind.MAIN, lenses.getValue("5").kind)
        assertEquals(2.0f, lenses.getValue("5").relativeZoom, 0.01f)
    }

    @Test
    fun theLogicalCameraIsTheReference() {
        val lenses = LensClassifier.classifyAll(listOf(RawLens("1", 2.0f), RawLens("2", 6.9f)), reference = RawLens("0", 6.9f))
        assertEquals(listOf(LensKind.ULTRA_WIDE, LensKind.MAIN), lenses.map { it.kind })
    }

    @Test
    fun sensorSizeTurnsFocalLengthIntoMagnification() {
        // Pixel 9 Pro: the tele's focal length is only 2.6 times the main's, on a much smaller sensor.
        val main = RawLens("2", 6.9f, sensorDiagonalMm = 12.3f)
        val lenses = LensClassifier.classifyAll(
            listOf(RawLens("3", 2.02f, sensorDiagonalMm = 7.4f), main, RawLens("4", 17.906f, sensorDiagonalMm = 6.4f)),
            reference = main,
        )
        assertEquals(listOf(LensKind.ULTRA_WIDE, LensKind.MAIN, LensKind.TELE), lenses.map { it.kind })
        assertEquals(5.0f, lenses[2].relativeZoom, 0.1f)
    }

    @Test
    fun partialSensorSizesNeverMixMillimetersWithDimensionlessRatios() {
        // Only the logical reference has a sensor size while physical lenses omit it: fall back to focal length for all.
        val ref = RawLens("0", 6.9f, sensorDiagonalMm = 12.0f)
        val lenses = LensClassifier.classifyAll(
            listOf(RawLens("1", 2.0f, null), RawLens("2", 6.9f, null), RawLens("3", 17.9f, null)),
            reference = ref,
        )
        assertEquals(listOf(LensKind.ULTRA_WIDE, LensKind.MAIN, LensKind.TELE), lenses.map { it.kind })
        assertEquals(1.0f, lenses[1].relativeZoom, 0.01f)
    }
}
