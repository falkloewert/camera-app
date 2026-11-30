package de.falkloewert.cameraapp.core.camera

import kotlin.math.pow

/**
 * Color gains for a warmth shift on top of the auto white balance, as Camera2 `COLOR_CORRECTION_GAINS`
 * (red, green even, green odd, blue). Plain floats keep it free of Camera2 types for JVM tests.
 */
object WarmthGains {

    /**
     * Gain change of red and blue at full warmth, in stops, in opposite directions. Measured on the Pixel 9
     * Pro: its tone curve amplifies the shift, 0.4 turned blue to almost black at full warmth.
     */
    const val MAX_STOPS = 0.15f

    /**
     * Warm raises red and lowers blue, cold the other way; green stays. No gain ends below 1 (a lower gain
     * would tint clipped highlights): then all channels rise together, keeping the hue.
     */
    fun shift(rggb: FloatArray, warmth: Float): FloatArray {
        require(rggb.size == 4) { "need 4 gains, got ${rggb.size}" }
        val factor = 2f.pow(warmth.coerceIn(-1f, 1f) * MAX_STOPS)
        val shifted = floatArrayOf(rggb[0] * factor, rggb[1], rggb[2], rggb[3] / factor)
        val lowest = shifted.min()
        return if (lowest < 1f) FloatArray(4) { shifted[it] / lowest } else shifted
    }
}
