package de.falkloewert.cameraapp.core.camera

/**
 * Time lapse: the camera runs at its normal rate, only one frame per [frameIntervalNanos] reaches the
 * recording ([FrameSelector]), and the saved clip plays those frames at [PLAYBACK_FPS], so it runs `factor`
 * times faster than real time.
 */
object TimeLapse {

    /** Speed-ups offered, fixed when the recording starts, up to a growing plant (#217, #377). */
    val FACTORS = listOf(2, 3, 5, 6, 8, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600, 900, 1800, 3600)

    /** What two given times may come to (#377), any value in between: from hardly faster to a day in three seconds. */
    val RANGE = 2.0..28_800.0

    const val DEFAULT_FACTOR = 5.0

    const val PLAYBACK_FPS = 30

    /** Real time between two kept frames: 5x keeps 6 frames per second, 1800x one a minute. */
    fun frameIntervalNanos(factor: Double): Long = (factor * 1_000_000_000L / PLAYBACK_FPS).toLong()

    /** Frames per second the camera kept, below 1 for the slow ones. */
    fun captureFps(factor: Double): Float = (PLAYBACK_FPS / factor).toFloat()

    /** Expected clip length of a recording that ran [recordingMs]. */
    fun clipDurationMs(recordingMs: Long, factor: Double): Long = (recordingMs.coerceAtLeast(0) / factor).toLong()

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
 * camera stood still) restarts the grid instead of letting a burst of frames through. Not thread-safe but for [paused].
 */
class FrameSelector(private val intervalNanos: Long) {

    init {
        require(intervalNanos > 0) { "interval must be positive" }
    }

    private var nextDue: Long? = null
    private var pausedSince: Long? = null

    /**
     * The recording is paused (#219): nothing is kept and the time does not count. Going on, the next frame is due after
     * what was left of its interval; at 1800x a frame lost in the pause would cost a whole minute.
     */
    @Volatile
    var paused = false

    fun keep(timestampNanos: Long): Boolean {
        if (paused) {
            if (pausedSince == null) pausedSince = timestampNanos
            return false
        }
        pausedSince?.let { since ->
            nextDue = nextDue?.plus(timestampNanos - since)
            pausedSince = null
        }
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
