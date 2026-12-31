package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** Geometry of the strip; what taps and swipes do is in [ModeBarStateTest]. */
class ModeBarTest {
    private val widths = listOf(34, 44, 76, 40)
    private val centers = modeLabelCenters(widths, 42f)

    @Test
    fun labelsKeepTheSameGapWhateverTheirLength() {
        for (i in 1..3) assertEquals(42f, centers[i] - centers[i - 1] - (widths[i] + widths[i - 1]) / 2f, 0.001f)
    }

    @Test
    fun aRaisedSignAtTheEndDoesNotWidenTheGapAfterIt() {
        val moved = modeLabelCenters(widths, 42f, tails = listOf(0, 0, 9, 0))
        assertEquals(centers.take(3), moved.take(3))
        assertEquals(centers[3] - 9f, moved[3], 0.001f)
    }

    @Test
    fun valuesBetweenTwoModesAreContinuousAndStopAtTheEnds() {
        val values = listOf(64f, 112f, 80f)
        assertEquals(76f, modeValueAt(values, 0.25f), 0f)
        assertEquals(112f, modeValueAt(values, 1f), 0f)
        assertEquals(96f, modeValueAt(values, 1.5f), 0f)
        assertEquals(64f, modeValueAt(values, -0.1f), 0f)
        assertEquals(80f, modeValueAt(values, 2.1f), 0f)
        assertEquals(64f, modeValueAt(listOf(64f), 0f), 0f)
    }

    @Test
    fun dragFollowsTheFingerOverStepsOfDifferentLength() {
        assertEquals(centers[1] - centers[0], modePitch(centers, 1f, forward = false), 0f)
        assertEquals(centers[2] - centers[1], modePitch(centers, 1f, forward = true), 0f)
        assertEquals(centers[2] - centers[1], modePitch(centers, 1.4f, forward = false), 0f)
        assertEquals(centers[1] - centers[0], modePitch(centers, 0f, forward = false), 0f)
        assertEquals(centers[3] - centers[2], modePitch(centers, 3f, forward = true), 0f)
    }

    @Test
    fun aTapHitsTheLabelUnderTheFingerAlsoWhileTheStripMoves() {
        fun hit(position: Float, x: Float) = modeLabelAt(centers, widths, 42f, position, x)
        assertEquals(1, hit(1f, 0f))
        assertEquals(2, hit(1f, centers[2] - centers[1]))
        // Halfway to the next mode every label has moved by half a step.
        assertEquals(2, hit(1.5f, (centers[2] - centers[1]) / 2))
        assertEquals(0, hit(1f, centers[0] - centers[1]))
        // Beyond the ends: where the outermost label stood before the strip moved on.
        assertEquals(0, hit(1f, 2 * (centers[0] - centers[1])))
        assertEquals(centers.lastIndex, hit(3f, 200f))
    }
}
