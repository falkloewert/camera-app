package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange

/** Viewfinder corner the selfie bubble of the dual camera sits in, as the upright portrait viewfinder shows it. */
enum class BubbleCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/** Bubble frame in fractions of the viewfinder (0..1, origin top left). */
data class BubbleRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/**
 * Where the bubble camera goes in the composited frame (CameraX `CompositionSettings`): offset of its center and
 * scale, in normalized device coordinates of the frame (-1..1, y up).
 */
data class BubblePlacement(val offsetX: Float, val offsetY: Float, val scaleX: Float, val scaleY: Float)

/**
 * Geometry of the dual camera: the bubble is the whole frame of the other camera scaled down by [BUBBLE_SCALE].
 * CameraX squeezes the bubble camera into the bubble frame, so the bubble keeps the aspect of the frame (a
 * portrait capsule, Falk's decision 2026-12-01) instead of a circle that would squash faces.
 */
object DualLayout {

    /** Bubble width and height relative to the viewfinder. */
    const val BUBBLE_SCALE = 0.3f

    /** Gap between bubble and viewfinder edge, relative to the viewfinder width (the same in pixels both ways). */
    const val MARGIN = 0.04f

    /** Rounded ends: CameraX `roundedCornerRatio` 1 rounds with half the shorter side. */
    const val CORNER_RATIO = 1f

    /** Border of the bubble relative to half its shorter side. */
    const val BORDER_RATIO = 0.04f

    /**
     * Zoom of the frame after a live swap (see `CameraUiState.liveSwapped`): CameraX offers no control of the
     * camera that joined as bubble, so the engine enlarges its picture in the composition instead. That is a
     * crop of the video stream, so it stops at 3x.
     */
    val SWAPPED_ZOOM = ZoomRange(1f, 3f)

    /**
     * Bubble frame in [corner] of a viewfinder of width to height [viewfinderAspect], the bottom corners above
     * [floor] (see `CameraUiState.bubbleFloor`).
     */
    fun bubble(corner: BubbleCorner, viewfinderAspect: Float, floor: Float = 1f): BubbleRect {
        val marginX = MARGIN
        val marginY = MARGIN * viewfinderAspect
        val right = corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT
        val bottom = corner == BubbleCorner.BOTTOM_LEFT || corner == BubbleCorner.BOTTOM_RIGHT
        return BubbleRect(
            left = if (right) 1f - marginX - BUBBLE_SCALE else marginX,
            top = if (bottom) (floor - marginY - BUBBLE_SCALE).coerceAtLeast(marginY) else marginY,
            width = BUBBLE_SCALE,
            height = BUBBLE_SCALE,
        )
    }

    /** Bubble frame centered at ([x], [y]) in viewfinder fractions, kept between the corners. */
    fun bubbleAt(x: Float, y: Float, viewfinderAspect: Float, floor: Float = 1f): BubbleRect {
        val topLeft = bubble(BubbleCorner.TOP_LEFT, viewfinderAspect, floor)
        val bottomRight = bubble(BubbleCorner.BOTTOM_RIGHT, viewfinderAspect, floor)
        return BubbleRect(
            left = (x - BUBBLE_SCALE / 2f).coerceIn(topLeft.left, bottomRight.left),
            top = (y - BUBBLE_SCALE / 2f).coerceIn(topLeft.top, bottomRight.top),
            width = BUBBLE_SCALE,
            height = BUBBLE_SCALE,
        )
    }

    /**
     * Clockwise turn that makes a snapshot of the window upright for the way the phone is held: the window shows
     * it at [displayRotation], the photo wants [targetRotation] (both `Surface.ROTATION_*`; ROTATION_90 means
     * turned counterclockwise, so the picture turns back clockwise by the difference).
     */
    fun snapshotTurn(displayRotation: Int, targetRotation: Int): Int = Math.floorMod(90 * (displayRotation - targetRotation), 360)

    /**
     * Corner a bubble dropped with its center at ([x], [y]) in viewfinder fractions snaps to: the nearer of the top
     * and bottom corner (the bottom ones above [floor]), left or right of the middle.
     */
    fun nearestCorner(x: Float, y: Float, viewfinderAspect: Float, floor: Float = 1f): BubbleCorner {
        val top = bubble(BubbleCorner.TOP_LEFT, viewfinderAspect, floor)
        val bottom = bubble(BubbleCorner.BOTTOM_LEFT, viewfinderAspect, floor)
        val middle = (top.top + top.height / 2f + bottom.top + bottom.height / 2f) / 2f
        return when {
            y < middle -> if (x < 0.5f) BubbleCorner.TOP_LEFT else BubbleCorner.TOP_RIGHT
            else -> if (x < 0.5f) BubbleCorner.BOTTOM_LEFT else BubbleCorner.BOTTOM_RIGHT
        }
    }

    /**
     * [rect] in the frame CameraX composites. CameraX turns both cameras upright before it composites (measured on
     * the Pixel 9 Pro, CameraX 1.7.0), and the viewfinder shows that frame as it is, so the frame is the viewfinder.
     */
    fun placement(rect: BubbleRect): BubblePlacement = BubblePlacement(
        offsetX = 2f * (rect.left + rect.width / 2f) - 1f,
        offsetY = 1f - 2f * (rect.top + rect.height / 2f),
        scaleX = rect.width,
        scaleY = rect.height,
    )
}
