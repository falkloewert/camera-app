package de.falkloewert.cameraapp.core.ui.format

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Zoom ratio formatter implementing `docs/DESIGN-SYSTEM.md` §3:
 * - Decimal point as the app is English only (#214), another [Locale] brings its own separator; multiplication sign `×` (`\u00D7`).
 * - `< 1.0`: keeps the leading zero (`0.5`, `0.9`, active `0.7×`; #269).
 * - `1.0 ..< 10.0`: at most 1 decimal place with trailing `.0` stripped (`1×`, `2`, `6.7×`).
 * - `>= 10.0`: rounded integer (`10×`, `17×`) so every value fits inside the 44 dp zoom circle.
 * - `isActive = true` appends `×`; `isActive = false` omits `×` (e.g. `0.5 · 1× · 2 · 5`).
 */
object ZoomFormatter {
    const val MULTIPLICATION_SIGN: Char = '\u00D7'
    const val MIN_ZOOM_RATIO: Float = 0.1f
    const val MAX_ZOOM_RATIO: Float = 999f

    fun format(
        zoomRatio: Float,
        isActive: Boolean,
        locale: Locale = Locale.ENGLISH,
    ): String {
        val clamped = clampZoom(zoomRatio)
        val decimal = BigDecimal(clamped.toString())
        val oneDecimal = decimal.setScale(1, RoundingMode.HALF_UP)
        val decimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator

        // Round the original value at high zoom so 10.49 does not become 10.5 and then 11.
        val rounded = if (oneDecimal >= BigDecimal.TEN) decimal.setScale(0, RoundingMode.HALF_UP) else oneDecimal
        val number = rounded.stripTrailingZeros().toPlainString().replace('.', decimalSeparator)
        return if (isActive) "$number$MULTIPLICATION_SIGN" else number
    }

    private fun clampZoom(zoomRatio: Float): Float = when {
        zoomRatio.isNaN() -> MIN_ZOOM_RATIO
        else -> zoomRatio.coerceIn(MIN_ZOOM_RATIO, MAX_ZOOM_RATIO)
    }
}
