package de.falkloewert.cameraapp.core.camera

/**
 * Time lapse: the camera runs at its normal rate, only one frame per [frameIntervalNanos] reaches the
 * recording ([FrameSelector]), and the saved clip plays those frames at [PLAYBACK_FPS], so it runs `factor`
 * times faster than real time.
 */
object TimeLapse {

    /** Quick choices of the speed pill, fixed when the recording starts. */
    val FACTORS = listOf(5, 10, 30, 120)

    /** The fine wheel covers every integer speed-up from 1x to 1800x (1800x = one frame per minute). */
    const val MIN_FACTOR = 1
    const val MAX_FACTOR = 1800

    const val DEFAULT_FACTOR = 5

    const val PLAYBACK_FPS = 30

    fun isSupported(factor: Int): Boolean = factor in MIN_FACTOR..MAX_FACTOR

    /** Real time between two kept frames: 5x keeps 6 frames per second, 1800x one every 60 s. */
    fun frameIntervalNanos(factor: Int): Long = factor * 1_000_000_000L / PLAYBACK_FPS

    /** Expected clip length of a recording that ran [recordingMs]. */
    fun clipDurationMs(recordingMs: Long, factor: Int): Long = recordingMs.coerceAtLeast(0) / factor

    /**
     * New presentation times for the recorded samples, given in file (decode) order: the n-th frame in
     * presentation order plays at n / [PLAYBACK_FPS] seconds, so the clip runs at an even 30 fps.
     */
    fun clipTimesUs(sampleTimesUs: List<Long>): List<Long> {
        val sorted = sampleTimesUs.sorted()
        return sampleTimesUs.map { sorted.binarySearch(it) * 1_000_000L / PLAYBACK_FPS }
    }
}

/**
 * Picks the frames of a time lapse: the first one, then the first at or after each interval. The schedule
 * follows a fixed grid, so camera jitter does not slow the rate down; a gap longer than an interval (the
 * camera paused) restarts the grid instead of letting a burst of frames through. Not thread-safe.
 */
class FrameSelector(private val intervalNanos: Long) {

    init {
        require(intervalNanos > 0) { "interval must be positive" }
    }

    private var nextDue: Long? = null

    fun keep(timestampNanos: Long): Boolean {
        val due = nextDue
        if (due != null && timestampNanos < due) return false
        nextDue = if (due == null || timestampNanos - due >= intervalNanos) {
            timestampNanos + intervalNanos
        } else {
            due + intervalNanos
        }
        return true
    }
}
