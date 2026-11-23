package de.falkloewert.cameraapp.core.ui.rotation

import org.junit.Assert.assertEquals
import org.junit.Test

class RotationPolicyTest {

    @Test
    fun normalizeDegreesWrapsIntoZeroTo360Range() {
        assertEquals(0f, RotationPolicy.normalizeDegrees(0f), 0.001f)
        assertEquals(0f, RotationPolicy.normalizeDegrees(360f), 0.001f)
        assertEquals(0f, RotationPolicy.normalizeDegrees(-360f), 0.001f)
        assertEquals(270f, RotationPolicy.normalizeDegrees(-90f), 0.001f)
        assertEquals(90f, RotationPolicy.normalizeDegrees(450f), 0.001f)
        assertEquals(0f, RotationPolicy.normalizeDegrees(Float.NaN), 0.001f)
        assertEquals(0f, RotationPolicy.normalizeDegrees(Float.POSITIVE_INFINITY), 0.001f)
    }

    @Test
    fun shortestAngleDeltaAvoids270DegreeSpinBugs() {
        assertEquals(90f, RotationPolicy.shortestAngleDelta(270f, 0f), 0.001f)
        assertEquals(-90f, RotationPolicy.shortestAngleDelta(0f, 270f), 0.001f)
        assertEquals(90f, RotationPolicy.shortestAngleDelta(0f, 90f), 0.001f)
        assertEquals(-90f, RotationPolicy.shortestAngleDelta(90f, 0f), 0.001f)
        assertEquals(90f, RotationPolicy.shortestAngleDelta(90f, 180f), 0.001f)
        assertEquals(90f, RotationPolicy.shortestAngleDelta(180f, 270f), 0.001f)
        assertEquals(180f, RotationPolicy.shortestAngleDelta(0f, 180f), 0.001f)
        assertEquals(180f, RotationPolicy.shortestAngleDelta(180f, 0f), 0.001f)
        assertEquals(20f, RotationPolicy.shortestAngleDelta(350f, 10f), 0.001f)
        assertEquals(-20f, RotationPolicy.shortestAngleDelta(10f, 350f), 0.001f)
        assertEquals(0f, RotationPolicy.shortestAngleDelta(90f, 90f), 0.001f)
    }

    @Test
    fun nextContinuousRotationAdvancesSmoothlyAcrossZeroSeam() {
        var angle = 0f
        angle = RotationPolicy.nextContinuousRotation(angle, 90f)
        assertEquals(90f, angle, 0.001f)

        angle = RotationPolicy.nextContinuousRotation(angle, 180f)
        assertEquals(180f, angle, 0.001f)

        angle = RotationPolicy.nextContinuousRotation(angle, 270f)
        assertEquals(270f, angle, 0.001f)

        // 270° -> 0° must continue to 360° (+90°), not unwind -270°
        angle = RotationPolicy.nextContinuousRotation(angle, 0f)
        assertEquals(360f, angle, 0.001f)

        // Stepping back from 360° (0°) to 270° goes -90° back to 270°
        angle = RotationPolicy.nextContinuousRotation(angle, 270f)
        assertEquals(270f, angle, 0.001f)
    }

    @Test
    fun nextContinuousRotationHandlesCounterClockwiseZeroTo270() {
        var angle = 0f
        angle = RotationPolicy.nextContinuousRotation(angle, 270f)
        assertEquals(-90f, angle, 0.001f)

        angle = RotationPolicy.nextContinuousRotation(angle, 0f)
        assertEquals(0f, angle, 0.001f)
    }

    @Test
    fun snapToCardinalWithoutHistoryUses45DegreeBoundaries() {
        assertEquals(0f, RotationPolicy.snapToCardinal(0f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(44.9f), 0.001f)
        assertEquals(90f, RotationPolicy.snapToCardinal(45f), 0.001f)
        assertEquals(90f, RotationPolicy.snapToCardinal(134.9f), 0.001f)
        assertEquals(180f, RotationPolicy.snapToCardinal(135f), 0.001f)
        assertEquals(180f, RotationPolicy.snapToCardinal(224.9f), 0.001f)
        assertEquals(270f, RotationPolicy.snapToCardinal(225f), 0.001f)
        assertEquals(270f, RotationPolicy.snapToCardinal(314.9f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(315f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(359.9f), 0.001f)
    }

    @Test
    fun snapToCardinalApplies60DegreeHysteresisAround45DegreeBoundaries() {
        // Staying at 0°: deadband extends to 45° + 15° = 60° and 315° - 15° = 300°
        assertEquals(0f, RotationPolicy.snapToCardinal(45f, currentSnappedDegrees = 0f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(59.9f, currentSnappedDegrees = 0f), 0.001f)
        assertEquals(90f, RotationPolicy.snapToCardinal(60f, currentSnappedDegrees = 0f), 0.001f)

        assertEquals(0f, RotationPolicy.snapToCardinal(315f, currentSnappedDegrees = 0f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(300.1f, currentSnappedDegrees = 0f), 0.001f)
        assertEquals(270f, RotationPolicy.snapToCardinal(300f, currentSnappedDegrees = 0f), 0.001f)

        // Staying at 90°: holds through 45° down to 30.1°, switches back to 0° at 30°
        assertEquals(90f, RotationPolicy.snapToCardinal(45f, currentSnappedDegrees = 90f), 0.001f)
        assertEquals(90f, RotationPolicy.snapToCardinal(30.1f, currentSnappedDegrees = 90f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(30f, currentSnappedDegrees = 90f), 0.001f)

        // Staying at 90° toward 180°: holds at 149.9°, switches to 180° at 150°
        assertEquals(90f, RotationPolicy.snapToCardinal(149.9f, currentSnappedDegrees = 90f), 0.001f)
        assertEquals(180f, RotationPolicy.snapToCardinal(150f, currentSnappedDegrees = 90f), 0.001f)

        // Staying at 270° toward 0°: holds at 329.9°, switches to 0° at 330°
        assertEquals(270f, RotationPolicy.snapToCardinal(329.9f, currentSnappedDegrees = 270f), 0.001f)
        assertEquals(0f, RotationPolicy.snapToCardinal(330f, currentSnappedDegrees = 270f), 0.001f)
    }

    @Test
    fun snapSensorOrientationPreservesCurrentAngleWhenFlatOrUnknown() {
        assertEquals(
            90f,
            RotationPolicy.snapSensorOrientation(
                orientationDegrees = RotationPolicy.ORIENTATION_UNKNOWN,
                currentSnappedDegrees = 90f,
            ),
            0.001f,
        )
        assertEquals(
            270f,
            RotationPolicy.snapSensorOrientation(
                orientationDegrees = 285,
                currentSnappedDegrees = 0f,
            ),
            0.001f,
        )
    }

    @Test
    fun glyphRotationCounterRotatesDeviceOrientation() {
        assertEquals(0f, RotationPolicy.glyphRotationForDeviceOrientation(0f), 0.001f)
        assertEquals(270f, RotationPolicy.glyphRotationForDeviceOrientation(90f), 0.001f)
        assertEquals(180f, RotationPolicy.glyphRotationForDeviceOrientation(180f), 0.001f)
        assertEquals(90f, RotationPolicy.glyphRotationForDeviceOrientation(270f), 0.001f)
    }
}
