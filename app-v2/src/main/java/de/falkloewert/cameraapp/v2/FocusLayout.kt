package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.DualLayout

/** Edge of the viewfinder the brightness and warm/cold sliders stand at (#112). */
internal enum class SliderSide { START, END }

/**
 * The sliders stand in the lower half of the left edge: the rail with its folded-out rows takes the top right, the
 * badge and a top bubble the top left. Only a bubble in the bottom left corner sends them to the right edge, where in
 * the lower half nothing else sits (with the rail folded out in a square viewfinder it still reaches down to there,
 * that case is not covered).
 */
internal fun sliderSide(corner: BubbleCorner?): SliderSide = if (corner == BubbleCorner.BOTTOM_LEFT) SliderSide.END else SliderSide.START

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
