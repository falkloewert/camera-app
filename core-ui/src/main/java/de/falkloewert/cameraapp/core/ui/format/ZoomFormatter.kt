package de.falkloewert.cameraapp.core.ui.format

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Localized zoom ratio formatter implementing `docs/DESIGN-SYSTEM.md` §3:
 * - Uses locale-specific decimal separator (`,` in DE, `.` in US) and multiplication sign `×` (`\u00D7`).
 * - `< 1.0`: drops leading zero (`,5`, `,9`, active `,7×`).
 * - `1.0 ..< 10.0`: at most 1 decimal place with trailing `.0` stripped (`1×`, `2`, `6,7×`).
 * - `>= 10.0`: rounded integer (`10×`, `17×`) so every value fits inside the 44 dp zoom circle.
 * - `isActive = true` appends `×`; `isActive = false` omits `×` (e.g. `,5 · 1× · 2 · 5`).
 */
object ZoomFormatter {
    const val MULTIPLICATION_SIGN: Char = '\u00D7'
    const val MIN_ZOOM_RATIO: Float = 0.1f
    const val MAX_ZOOM_RATIO: Float = 999f

    fun format(
        zoomRatio: Float,
        isActive: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val clamped = clampZoom(zoomRatio)
        val decimal = BigDecimal(clamped.toString())
        val oneDecimal = decimal.setScale(1, RoundingMode.HALF_UP)
        val decimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator

        val formattedNumber = when {
            oneDecimal >= BigDecimal.TEN -> {
                decimal.setScale(0, RoundingMode.HALF_UP).toPlainString()
            }

            oneDecimal < BigDecimal.ONE -> {
                val tenths = oneDecimal.movePointRight(1).intValueExact()
                "$decimalSeparator$tenths"
            }

            else -> {
                val tenthsTotal = oneDecimal.movePointRight(1).intValueExact()
                val whole = tenthsTotal / 10
                val fraction = tenthsTotal % 10
                if (fraction == 0) {
                    whole.toString()
                } else {
                    "$whole$decimalSeparator$fraction"
                }
            }
        }

        return if (isActive) {
            "$formattedNumber$MULTIPLICATION_SIGN"
        } else {
            formattedNumber
        }
    }

    /**
     * Formats a zoom value for the floating zoom badge (always displays `×`).
     */
    fun formatBadge(
        zoomRatio: Float,
        locale: Locale = Locale.getDefault(),
    ): String = format(zoomRatio = zoomRatio, isActive = true, locale = locale)

    private fun clampZoom(zoomRatio: Float): Float = when {
        zoomRatio.isNaN() -> MIN_ZOOM_RATIO
        else -> zoomRatio.coerceIn(MIN_ZOOM_RATIO, MAX_ZOOM_RATIO)
    }
}
