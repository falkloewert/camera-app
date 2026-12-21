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

    /** Zero-allocation check that four channel gains are finite and strictly positive. */
    fun isValid(red: Float, greenEven: Float, greenOdd: Float, blue: Float): Boolean =
        red.isFinite() && red > 0f &&
            greenEven.isFinite() && greenEven > 0f &&
            greenOdd.isFinite() && greenOdd > 0f &&
            blue.isFinite() && blue > 0f

    /** True when [rggb] holds four finite, strictly positive channel gains that [shift] can safely scale. */
    fun isValid(rggb: FloatArray): Boolean =
        rggb.size == 4 && isValid(rggb[0], rggb[1], rggb[2], rggb[3])

    /**
     * Warm raises red and lowers blue, cold the other way; green stays. No gain ends below 1 (a lower gain
     * would tint clipped highlights): then all channels rise together, keeping the hue.
     */
    fun shift(rggb: FloatArray, warmth: Float): FloatArray {
        require(isValid(rggb)) { "need 4 finite positive gains, got ${rggb.contentToString()}" }
        val safeWarmth = warmth.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val factor = 2f.pow(safeWarmth * MAX_STOPS)
        val shifted = floatArrayOf(rggb[0] * factor, rggb[1], rggb[2], rggb[3] / factor)
        val lowest = shifted.min()
        return if (lowest < 1f) FloatArray(4) { shifted[it] / lowest } else shifted
    }
}
