package de.falkloewert.cameraapp.core.ui.components

import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelScaleTest {
    private val marks = listOf(0.5f, 1f, 2f, 5f, 10f, 30f)

    @Test
    fun zoomMarksSitOnWholeStrokesAsDecided() {
        assertEquals(listOf(0f, 5f, 10f, 16f, 21f, 29f), marks.map(ZoomScale::position))
        assertEquals(marks, (0..29).mapNotNull(ZoomScale::markAt))
        assertNull(ZoomScale.markAt(4))
        // The whole scale in about 246 dp, 42 dp for 5x to 10x.
        assertEquals(246.5f, 29 * CameraUiMetrics.WheelStrokeSpacing.value, 0.01f)
        assertEquals(300f, CameraUiMetrics.WheelWidth.value, 0f)
    }

    @Test
    fun valueAndPositionAreInverseAndRiseEvenly() {
        var last = 0f
        for (step in 0..290) {
            val value = ZoomScale.value(step / 10f)
            assertTrue(value > last)
            assertEquals(step / 10f, ZoomScale.position(value), 0.001f)
            last = value
        }
        // Logarithmic between two marks: halfway from 1x to 2x is the square root of 2.
        assertEquals(1.41421f, ZoomScale.value(7.5f), 0.001f)
        // Beyond the ends it simply goes on.
        assertTrue(ZoomScale.position(0.4f) < 0f)
        assertTrue(ZoomScale.position(40f) > 29f)
    }

    @Test
    fun strokesEndWhereTheCameraEnds() {
        assertEquals(0..29, ZoomScale.strokesIn(0.5f..30f))
        assertEquals(0..29, ZoomScale.strokesIn(0.51f..29.9f))
        assertEquals(5..21, ZoomScale.strokesIn(0.896f..10f))
        assertEquals(5..29, ZoomScale.strokesIn(1f..30f))
        assertEquals(5..12, ZoomScale.strokesIn(1f..3f))
    }

    @Test
    fun aStrokeTicksWhenItPassesThePointer() {
        assertTrue(ZoomScale.crossesStroke(1.9f, 2.1f))
        assertTrue(ZoomScale.crossesStroke(2.1f, 1.9f))
        assertFalse(ZoomScale.crossesStroke(2.05f, 2.1f))
        assertFalse(ZoomScale.crossesStroke(2f, 2f))
    }
}
