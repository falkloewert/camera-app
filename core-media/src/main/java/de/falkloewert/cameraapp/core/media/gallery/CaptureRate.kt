package de.falkloewert.cameraapp.core.media.gallery

import java.util.Locale
import kotlin.math.roundToInt

/** Slow motions and time lapses are both saved at this rate. */
const val CAPTURE_FILE_FPS = 30f

/** "120 fps" for a slow motion, "30×" for a time lapse taken at [fps]; null if [fps] fits neither. */
fun captureRateText(slowMotion: Boolean, timeLapse: Boolean, fps: Float?): String? = when {
    fps == null || !fps.isFinite() || fps <= 0f -> null
    slowMotion && fps >= 60f -> "${fps.roundToInt()} fps"
    timeLapse && fps < CAPTURE_FILE_FPS -> "${"%.1f".format(Locale.US, CAPTURE_FILE_FPS / fps).removeSuffix(".0")}×"
    else -> null
}
