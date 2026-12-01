package de.falkloewert.cameraapp.core.camera

import kotlin.math.roundToInt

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

    /** Bubble frame in [corner] of a viewfinder of width to height [viewfinderAspect]. */
    fun bubble(corner: BubbleCorner, viewfinderAspect: Float): BubbleRect {
        val marginX = MARGIN
        val marginY = MARGIN * viewfinderAspect
        val right = corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT
        val bottom = corner == BubbleCorner.BOTTOM_LEFT || corner == BubbleCorner.BOTTOM_RIGHT
        return BubbleRect(
            left = if (right) 1f - marginX - BUBBLE_SCALE else marginX,
            top = if (bottom) 1f - marginY - BUBBLE_SCALE else marginY,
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

    /** Corner a bubble dropped with its center at ([x], [y]) in viewfinder fractions snaps to. */
    fun nearestCorner(x: Float, y: Float): BubbleCorner = when {
        y < 0.5f -> if (x < 0.5f) BubbleCorner.TOP_LEFT else BubbleCorner.TOP_RIGHT
        else -> if (x < 0.5f) BubbleCorner.BOTTOM_LEFT else BubbleCorner.BOTTOM_RIGHT
    }

    /**
     * [rect] in the frame CameraX composites. The viewfinder shows that frame turned clockwise by
     * [rotationDegrees] (a multiple of 90) and then, with [mirrored], flipped left to right; the placement undoes
     * both, so the bubble lands where [rect] says on screen.
     */
    fun placement(rect: BubbleRect, rotationDegrees: Int, mirrored: Boolean): BubblePlacement {
        // Center in viewfinder NDC, y up, then without the mirror.
        val x = (2f * (rect.left + rect.width / 2f) - 1f) * if (mirrored) -1f else 1f
        val y = 1f - 2f * (rect.top + rect.height / 2f)
        val quarterTurns = Math.floorMod((rotationDegrees / 90f).roundToInt(), 4)
        // Undo the clockwise turn: turn counterclockwise, (x, y) -> (-y, x) per quarter.
        val (fx, fy) = when (quarterTurns) {
            0 -> x to y
            1 -> -y to x
            2 -> -x to -y
            else -> y to -x
        }
        val sideways = quarterTurns % 2 == 1
        return BubblePlacement(
            offsetX = fx,
            offsetY = fy,
            scaleX = if (sideways) rect.height else rect.width,
            scaleY = if (sideways) rect.width else rect.height,
        )
    }
}
