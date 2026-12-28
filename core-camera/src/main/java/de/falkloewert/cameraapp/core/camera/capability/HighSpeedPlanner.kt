package de.falkloewert.cameraapp.core.camera.capability

/** One binding attempt for slow motion; [fps] null means "let CameraX choose". */
data class HighSpeedPlan(val quality: VideoQuality, val fps: FpsRange?)

/**
 * Chooses quality and frame rate for the CameraX high-speed session from the discovered profiles.
 * Prefer 120 fps for longer possible exposures under artificial light. Keep higher rates selectable.
 */
object HighSpeedPlanner {

    private val PREFERRED = listOf(VideoQuality.FHD, VideoQuality.HD)

    fun preferredRate(rates: List<Int>, chosen: Int?): Int? =
        chosen?.takeIf { it in rates } ?: 120.takeIf { it in rates } ?: rates.maxOrNull()

    /** Try the selected rate across qualities before falling back to other supported rates. */
    fun attempts(profiles: List<HighSpeedProfile>, chosen: Int?): List<HighSpeedPlan> {
        val target = preferredRate(rates(profiles), chosen)
        val preferred = plan(profiles, target).filter { it.fps?.upper == target }
        return (preferred + plan(profiles)).distinct()
    }

    /** Highest upper bound; among equal bounds the fixed range (e.g. [240, 240] over [120, 240]). */
    fun bestFps(ranges: List<FpsRange>): FpsRange? =
        ranges.maxWithOrNull(compareBy<FpsRange> { it.upper }.thenBy { it.lower })

    /**
     * Binding attempts in order: FHD, HD, then the remaining qualities as reported. With [targetFps] each
     * quality takes a range ending at that rate if it has one, otherwise its best.
     */
    fun plan(profiles: List<HighSpeedProfile>, targetFps: Int? = null): List<HighSpeedPlan> =
        ordered(profiles).map { profile ->
            val matching = profile.fpsRanges.filter { it.upper == targetFps }
            HighSpeedPlan(profile.quality, bestFps(matching.ifEmpty { profile.fpsRanges }))
        }

    /** Capture rates to choose from (120 plays 4x slower, 240 8x), those of the first planned quality with a range. */
    fun rates(profiles: List<HighSpeedProfile>): List<Int> =
        ordered(profiles).firstOrNull { it.fpsRanges.isNotEmpty() }?.fpsRanges?.map { it.upper }?.distinct()?.sorted().orEmpty()

    private fun ordered(profiles: List<HighSpeedProfile>): List<HighSpeedProfile> =
        PREFERRED.mapNotNull { q -> profiles.firstOrNull { it.quality == q } } +
            profiles.filter { it.quality !in PREFERRED }
}
