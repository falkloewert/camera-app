package de.falkloewert.cameraapp.spike.camera

/**
 * Binding order for the CameraX high-speed session: preferred qualities first, then the rest in the
 * order CameraX reports them. The tab tries each until one binds and lists the failures in the report.
 */
object HighSpeedPlanner {

    fun <Q> orderQualities(supported: List<Q>, preferred: List<Q>): List<Q> =
        preferred.filter { it in supported } + supported.filter { it !in preferred }
}
