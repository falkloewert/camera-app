package de.falkloewert.cameraapp.spike.camera

/**
 * Binding order for the CameraX high-speed session.
 *
 * CameraX intersects the VideoCapture sizes with the Preview sizes and the camera's high-speed sizes.
 * The first quality CameraX reports is not guaranteed to be in that intersection (Pixel 9 Pro:
 * "No available output size is found for VideoCaptureConfig"), so we try the preferred qualities
 * first, each with preview and then video-only, and keep the first one that binds.
 */
data class HighSpeedAttempt<Q>(val quality: Q, val withPreview: Boolean)

object HighSpeedPlanner {

    fun <Q> orderAttempts(supported: List<Q>, preferred: List<Q>): List<HighSpeedAttempt<Q>> {
        val qualities = preferred.filter { it in supported } + supported.filter { it !in preferred }
        return qualities.flatMap { listOf(HighSpeedAttempt(it, true), HighSpeedAttempt(it, false)) }
    }
}
