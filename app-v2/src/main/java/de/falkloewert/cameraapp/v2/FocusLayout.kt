package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.DualLayout

/** Edge of the viewfinder a focus slider stands at (#112). */
internal enum class SliderSide { START, END }

/**
 * Where the brightness slider stands (#112, Pixel Camera style): vertically centered on the right edge (while
 * warm/cold sits on the left edge). When warm/cold is absent (e.g. Dual mode) and a bubble sits on the right edge,
 * brightness moves to the free left edge so it never overlaps the bubble.
 */
internal fun brightnessSide(corner: BubbleCorner?, hasWarmth: Boolean): SliderSide {
    if (hasWarmth) return SliderSide.END
    return if (corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT) SliderSide.START else SliderSide.END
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
