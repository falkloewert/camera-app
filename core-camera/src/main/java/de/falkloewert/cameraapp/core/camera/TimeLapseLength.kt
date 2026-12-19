package de.falkloewert.cameraapp.core.camera

/** What the chosen time-lapse length targets: the finished clip, the camera run, or neither. */
enum class TimeLapseLengthMode { UNLIMITED, FILM, RECORDING }

/**
 * Time-lapse length (#219): „Film“ targets the finished clip length (recording = clip x factor), „Recording“ targets
 * the active camera run (clip = recording / factor). The chosen durations are wishes kept per mode, so switching
 * between Film and Recording keeps both values.
 */
object TimeLapseLength {
    const val DEFAULT_FILM_MS = 10_000L
    const val DEFAULT_RECORDING_MS = 30 * 60_000L

    const val MIN_FILM_MS = 1_000L
    const val MAX_FILM_MS = 120_000L
    const val MIN_RECORDING_MS = 60_000L
    const val MAX_RECORDING_MS = 24 * 60 * 60_000L

    /** Fine-wheel marks in ms (the suggested presets: film 5/10/15/30/60 s). */
    val FILM_MARKS_MS = listOf(5_000L, 10_000L, 15_000L, 30_000L, 60_000L)

    /** Fine-wheel marks in ms (the suggested presets: 5/10/30 min, 1/2/8 h). */
    val RECORDING_MARKS_MS = listOf(
        5 * 60_000L, 10 * 60_000L, 30 * 60_000L,
        60 * 60_000L, 2 * 60 * 60_000L, 8 * 60 * 60_000L,
    )

    fun clamp(mode: TimeLapseLengthMode, durationMs: Long): Long = when (mode) {
        TimeLapseLengthMode.FILM -> durationMs.coerceIn(MIN_FILM_MS, MAX_FILM_MS)
        TimeLapseLengthMode.RECORDING -> durationMs.coerceIn(MIN_RECORDING_MS, MAX_RECORDING_MS)
        TimeLapseLengthMode.UNLIMITED -> durationMs.coerceAtLeast(0)
    }

    /** Active recording time needed to reach the target; null for an unlimited recording. */
    fun targetRecordingMs(mode: TimeLapseLengthMode, filmMs: Long, recordingMs: Long, factor: Int): Long? = when (mode) {
        TimeLapseLengthMode.UNLIMITED -> null
        TimeLapseLengthMode.FILM -> filmMs * factor
        TimeLapseLengthMode.RECORDING -> recordingMs
    }

    /** Length of the finished clip at the target; null for an unlimited recording. */
    fun resultingClipMs(mode: TimeLapseLengthMode, filmMs: Long, recordingMs: Long, factor: Int): Long? = when (mode) {
        TimeLapseLengthMode.UNLIMITED -> null
        TimeLapseLengthMode.FILM -> filmMs
        TimeLapseLengthMode.RECORDING -> recordingMs / factor
    }
}
