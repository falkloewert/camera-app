package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.DualLayout

/** Vertical band along the left edge of the viewfinder for the focus sliders (#112). */
internal enum class SliderBand { TOP, CENTER, BOTTOM }

/**
 * Both sliders always sit on the left edge so the right edge stays free for the expandable rail.
 * Vertically centered by default; when warm/cold is absent (Dual mode) and the selfie bubble occupies a left corner,
 * the single brightness slider moves to the free half of the left edge so it never overlaps the bubble.
 */
internal fun sliderBand(corner: BubbleCorner?, hasWarmth: Boolean): SliderBand {
    if (hasWarmth) return SliderBand.CENTER
    return when (corner) {
        BubbleCorner.TOP_LEFT -> SliderBand.BOTTOM
        BubbleCorner.BOTTOM_LEFT -> SliderBand.TOP
        else -> SliderBand.CENTER
    }
}

/** Gap of the badge and the sliders to the edges of the viewfinder, in dp. */
internal const val FOCUS_EDGE_GAP_DP = 8f

/**
 * Distance of the badge from the top of the viewfinder in dp. The badge sits in the top left corner; a bubble there
 * (the dual default) would be covered, so the badge goes just below it. [viewfinderHeightDp] is the height of the
 * viewfinder, the bubble is a share of it.
 */
internal fun badgeTopOffsetDp(corner: BubbleCorner?, size: BubbleSize, viewfinderAspect: Float, viewfinderHeightDp: Float): Float {
    if (corner != BubbleCorner.TOP_LEFT) return FOCUS_EDGE_GAP_DP
    return DualLayout.bubble(corner, size, viewfinderAspect).bottom * viewfinderHeightDp + FOCUS_EDGE_GAP_DP
}
