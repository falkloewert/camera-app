package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.PreviewReading
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal val proTiles = listOf(
    Control.PRO_BRIGHTNESS, Control.PRO_WARMTH, Control.PRO_FOCUS, Control.PRO_ISO,
    Control.PRO_SHUTTER,
)

internal data class RulerValue(val control: Control, val step: Int, val min: Int, val max: Int) {
    private val range get() = min.toFloat()..max.toFloat()

    /** Where the scale stands under the finger, between two steps too; it sticks at zero. */
    fun dragTo(deltaSteps: Float): Float {
        val raw = magneticZeroInverse(step.toFloat(), range) + deltaSteps
        return magneticZero(raw.coerceIn(range), range)
    }

    fun drag(deltaSteps: Float): Int = dragTo(deltaSteps).roundToInt()
}

internal fun CameraScreenState.ruler(control: Control): RulerValue? {
    if (!canOpenPro || !ControlMap.allows(screenMode, control)) return null
    return when (control) {
        Control.PRO_BRIGHTNESS -> exposure?.takeIf { it.min < it.max }?.let { RulerValue(control, it.index, it.min, it.max) }
        Control.PRO_WARMTH -> warmth?.let { RulerValue(control, (it * WARMTH_STEPS).roundToInt(), -WARMTH_STEPS, WARMTH_STEPS) }
        else -> null
    }
}

/**
 * Brightness off neutral as text, e.g. "+0.3 EV"; "0" at neutral. With [warmthText] the only place that writes these
 * values: chip, ruler and TalkBack always name the same number.
 */
internal fun exposureText(ev: Float?, locale: Locale = Locale.ENGLISH): String {
    val value = ev ?: 0f
    val tenths = (abs(value) * 10).roundToInt()
    return if (tenths == 0) "0" else signOf(value) + String.format(locale, "%.1f EV", tenths / 10f)
}

/** Warm/cold from -1 to 1 as text, e.g. "−50 %". Percent, because one step is 5 %: one decimal would show two steps alike. */
internal fun warmthText(warmth: Float?): String {
    val value = warmth ?: 0f
    val percent = (abs(value) * 100).roundToInt()
    return if (percent == 0) "0" else "${signOf(value)}$percent %"
}

/** The value above the ruler, the same number as in the chip. */
internal fun rulerText(value: RulerValue, badge: AdjustmentBadge?): String =
    if (value.control == Control.PRO_BRIGHTNESS) exposureText(badge?.exposureEv) else warmthText(value.step.toFloat() / WARMTH_STEPS)

/** The real minus sign, like the ruler's button; TalkBack may skip a hyphen. */
private fun signOf(value: Float) = if (value < 0) "\u2212" else "+"

/** Real optical focal length, not an assumed lens name or full-frame equivalent. */
internal fun PreviewReading.infoLine(locale: Locale = Locale.ENGLISH): String {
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
