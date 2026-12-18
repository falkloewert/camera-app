package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.PreviewReading
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

internal val proTiles = listOf(
    Control.PRO_BRIGHTNESS, Control.PRO_SHADOWS, Control.PRO_WARMTH, Control.PRO_FOCUS,
    Control.PRO_EXPOSURE, Control.PRO_ISO, Control.PRO_SHUTTER,
)

internal data class RulerValue(val control: Control, val step: Int, val min: Int, val max: Int) {
    private val range get() = min.toFloat()..max.toFloat()
    fun drag(deltaSteps: Float): Int {
        val raw = magneticZeroInverse(step.toFloat(), range) + deltaSteps
        return magneticZero(raw.coerceIn(range), range).roundToInt()
    }
}

internal fun CameraScreenState.ruler(control: Control): RulerValue? {
    if (!canOpenPro || !ControlMap.allows(screenMode, control)) return null
    return when (control) {
        Control.PRO_BRIGHTNESS -> exposure?.takeIf { it.min < it.max }?.let { RulerValue(control, it.index, it.min, it.max) }
        Control.PRO_WARMTH -> warmth?.let { RulerValue(control, (it * WARMTH_STEPS).roundToInt(), -WARMTH_STEPS, WARMTH_STEPS) }
        else -> null
    }
}

/** Real optical focal length, not an assumed lens name or full-frame equivalent. */
internal fun PreviewReading.infoLine(locale: Locale = Locale.getDefault()): String {
    val number = DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale))
    val auto = if (autoExposure) " A" else ""
    return buildList {
        val lens = listOfNotNull(
            focalLengthMm?.takeIf { it.isFinite() && it > 0 }?.let { "${number.format(it)} mm" },
            aperture?.takeIf { it.isFinite() && it > 0 }?.let { "ƒ/${number.format(it)}" },
        ).joinToString(" ")
        if (lens.isNotEmpty()) add(lens)
        if (autofocus) add("AF")
        else focusDiopters?.takeIf { it.isFinite() && it >= 0 }?.let { add(if (it == 0f) "∞" else "${number.format(it)} dpt") }
        exposureNs?.takeIf { it > 0 }?.let {
            val seconds = it / 1e9
            val time = if (seconds <= 0.5) "1/${(1 / seconds).roundToInt()}" else number.format(seconds)
            add("$time s$auto")
        }
        iso?.takeIf { it > 0 }?.let { add("ISO $it$auto") }
    }.joinToString("  ·  ")
}
