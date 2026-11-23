package de.falkloewert.cameraapp.v2

import android.view.Surface
import de.falkloewert.cameraapp.core.ui.rotation.RotationPolicy

/**
 * Maps the raw `OrientationEventListener` angle (clockwise device rotation, 0 = upright) to what the app
 * needs while the window stays locked to portrait: the capture rotation for the camera and the
 * counter-rotation of the control glyphs.
 */
object DeviceRotation {

    /** Snaps to 0/90/180/270 with the 60 degree hysteresis of `docs/DESIGN-SYSTEM.md` §5. */
    fun snap(sensorDegrees: Int, currentSnapped: Float): Float =
        RotationPolicy.snapSensorOrientation(sensorDegrees, currentSnapped)

    /** `Surface.ROTATION_*` for captures: a device turned clockwise by 90 degrees has display rotation 270. */
    fun surfaceRotation(snapped: Float): Int = when (snapped.toInt()) {
        90 -> Surface.ROTATION_270
        180 -> Surface.ROTATION_180
        270 -> Surface.ROTATION_90
        else -> Surface.ROTATION_0
    }

    /** Device orientation (sensor convention, clockwise) in which the window of [displayRotation] stands upright. */
    fun displayDegrees(displayRotation: Int): Float = when (displayRotation) {
        Surface.ROTATION_90 -> 270f
        Surface.ROTATION_180 -> 180f
        Surface.ROTATION_270 -> 90f
        else -> 0f
    }

    /**
     * Angle for `graphicsLayer.rotationZ` that keeps a glyph upright for the user. Relative to the window:
     * when the system already rotated it ([displayRotation], e.g. a large screen that ignores the portrait
     * lock) only the remaining difference to the device orientation is applied. The camera's target
     * rotation stays on the raw sensor value, see [surfaceRotation].
     */
    fun glyphRotation(snapped: Float, displayRotation: Int = Surface.ROTATION_0): Float =
        RotationPolicy.glyphRotationForDeviceOrientation(
            RotationPolicy.normalizeDegrees(snapped - displayDegrees(displayRotation)),
        )
}
