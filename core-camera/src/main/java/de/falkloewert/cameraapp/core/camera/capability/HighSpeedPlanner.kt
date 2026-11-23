package de.falkloewert.cameraapp.core.camera.capability

/** One binding attempt for slow motion; [fps] null means "let CameraX choose". */
data class HighSpeedPlan(val quality: VideoQuality, val fps: FpsRange?)

/**
 * Chooses quality and frame rate for the CameraX high-speed session from the discovered profiles.
 * Measured on the Pixel 9 Pro: only FHD at [240, 240] binds with a preview.
 */
object HighSpeedPlanner {

    private val PREFERRED = listOf(VideoQuality.FHD, VideoQuality.HD)

    /** Highest upper bound; among equal bounds the fixed range (e.g. [240, 240] over [120, 240]). */
    fun bestFps(ranges: List<FpsRange>): FpsRange? =
        ranges.maxWithOrNull(compareBy<FpsRange> { it.upper }.thenBy { it.lower })

    /** Binding attempts in order: FHD, HD, then the remaining qualities as reported. */
    fun plan(profiles: List<HighSpeedProfile>): List<HighSpeedPlan> {
        val ordered = PREFERRED.mapNotNull { q -> profiles.firstOrNull { it.quality == q } } +
            profiles.filter { it.quality !in PREFERRED }
        return ordered.map { HighSpeedPlan(it.quality, bestFps(it.fpsRanges)) }
    }
}
