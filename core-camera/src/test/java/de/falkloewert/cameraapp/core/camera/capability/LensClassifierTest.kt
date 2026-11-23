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
}
