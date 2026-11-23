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

    /** Angle for `graphicsLayer.rotationZ` that keeps a glyph upright for the user. */
    fun glyphRotation(snapped: Float): Float = RotationPolicy.glyphRotationForDeviceOrientation(snapped)
}
