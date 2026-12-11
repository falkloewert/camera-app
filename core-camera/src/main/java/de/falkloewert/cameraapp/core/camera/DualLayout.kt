package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import kotlin.math.abs

/** Viewfinder corner the selfie bubble of the dual camera sits in, as the upright portrait viewfinder shows it. */
enum class BubbleCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/**
 * Size of the dual bubble: [scale] is its width and height relative to the viewfinder. Changed by a pinch on the
 * bubble (Issue #70), live without rebind.
 */
enum class BubbleSize(val scale: Float) {
    SMALL(0.22f),
    MEDIUM(0.3f),
    LARGE(0.4f),
    ;

    /** One step larger ([steps] > 0) or smaller, stopping at the ends. */
    fun stepped(steps: Int): BubbleSize = entries[(ordinal + steps).coerceIn(0, entries.size - 1)]
}

/**
 * Look of the dual bubble: corner rounding ([cornerRatio], CameraX `roundedCornerRatio`, 1 rounds with half the
 * shorter side) and whether it has a white [border]. The arrows of the selected bubble step through them in a
 * ring, live without rebind (Issue #70). Circle and star need an own compositor, see Issue #70.
 */
enum class BubbleStyle(val cornerRatio: Float, val border: Boolean) {
    CAPSULE(1f, true),
    CAPSULE_PLAIN(1f, false),
    ROUNDED(0.3f, true),
    ROUNDED_PLAIN(0.3f, false),
    SQUARE_PLAIN(0f, false),
    ;

    /** [steps] on in the ring, the last wraps to the first and back. */
    fun stepped(steps: Int): BubbleStyle = entries[Math.floorMod(ordinal + steps, entries.size)]

    /**
     * [steps] on in the ring of the [allowed] looks only (the ones the settings sheet ticks): each step goes to the
     * next allowed look in that direction, so a look that is not allowed (just unticked) moves on to the next
     * allowed one instead of staying. Nothing allowed leaves it as it is.
     */
    fun steppedIn(allowed: Set<BubbleStyle>, steps: Int): BubbleStyle {
        if (allowed.isEmpty()) return this
        val direction = if (steps < 0) -1 else 1
        var look = this
        repeat(kotlin.math.abs(steps)) {
            do look = look.stepped(direction) while (look !in allowed)
        }
        return look
    }
}

/**
 * Border color of the bubble looks that have a border (Issue #70): white as before, or one of three signal-free
 * colors, none like the focus yellow or the recording red (docs/DESIGN-SYSTEM.md §2.2). [argb] is what CameraX draws.
 */
enum class BubbleBorderColor(val argb: Int) {
    WHITE(0xFFFFFFFF.toInt()),
    BLUE(0xFF4FA3FF.toInt()),
    GREEN(0xFF4CD08A.toInt()),
    VIOLET(0xFFB388FF.toInt()),
}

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
 * Geometry of the dual camera: the bubble is the whole frame of the other camera scaled down by [BubbleSize.scale].
 * CameraX squeezes the bubble camera into the bubble frame, so the bubble keeps the aspect of the frame (a
 * portrait capsule, Falk's decision 2026-12-01) instead of a circle that would squash faces.
 */
object DualLayout {

    /** Spread (or squeeze) of a pinch on the bubble that takes it one size step larger (or smaller). */
    const val PINCH_STEP = 1.25f

    /** Extra pull of the handle (in viewfinder fractions) beyond a threshold before the size steps, see [handleSize]. */
    const val HANDLE_HYSTERESIS = 0.01f

    /** Gap between bubble and viewfinder edge, relative to the viewfinder width (the same in pixels both ways). */
    const val MARGIN = 0.04f

    /** Border of the bubble relative to half its shorter side. */
    const val BORDER_RATIO = 0.04f

    /**
     * Zoom of the frame after a live swap (see `CameraUiState.liveSwapped`): CameraX offers no control of the
     * camera that joined as bubble, so the engine enlarges its picture in the composition instead. That is a
     * crop of the video stream, so it stops at 3x.
     */
    val SWAPPED_ZOOM = ZoomRange(1f, 3f)

    /**
     * Bubble frame of [size] in [corner] of a viewfinder of width to height [viewfinderAspect]. The bottom corners lie behind
     * the host's controls (Falk 2026-12-01: in the clip they belong into the corner).
     */
    fun bubble(corner: BubbleCorner, size: BubbleSize, viewfinderAspect: Float): BubbleRect {
        val scale = size.scale
        val marginX = MARGIN
        val marginY = MARGIN * viewfinderAspect
        val right = corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT
        val bottom = corner == BubbleCorner.BOTTOM_LEFT || corner == BubbleCorner.BOTTOM_RIGHT
        return BubbleRect(
            left = if (right) 1f - marginX - scale else marginX,
            top = if (bottom) 1f - marginY - scale else marginY,
            width = scale,
            height = scale,
        )
    }

    /** Bubble frame of [size] centered at ([x], [y]) in viewfinder fractions, kept between the corners. */
    fun bubbleAt(x: Float, y: Float, size: BubbleSize, viewfinderAspect: Float): BubbleRect {
        val topLeft = bubble(BubbleCorner.TOP_LEFT, size, viewfinderAspect)
        val bottomRight = bubble(BubbleCorner.BOTTOM_RIGHT, size, viewfinderAspect)
        return BubbleRect(
            left = (x - size.scale / 2f).coerceIn(topLeft.left, bottomRight.left),
            top = (y - size.scale / 2f).coerceIn(topLeft.top, bottomRight.top),
            width = size.scale,
            height = size.scale,
        )
    }

    /**
     * Size steps a pinch on the bubble makes when its fingers spread by [zoom] since the last step: +1 from
     * [PINCH_STEP] on, -1 from its inverse on, else 0 (the pinch goes on from the same baseline).
     */
    fun pinchSteps(zoom: Float): Int = when {
        zoom >= PINCH_STEP -> 1
        zoom <= 1f / PINCH_STEP -> -1
        else -> 0
    }

    /**
     * Clockwise turn that makes a snapshot of the window upright for the way the phone is held: the window shows
     * it at [displayRotation], the photo wants [targetRotation] (both `Surface.ROTATION_*`; ROTATION_90 means
     * turned counterclockwise, so the picture turns back clockwise by the difference).
     */
    fun snapshotTurn(displayRotation: Int, targetRotation: Int): Int = Math.floorMod(90 * (displayRotation - targetRotation), 360)

    /**
     * Size the handle of a selected bubble asks for, grabbed at [from] and pulled [inward] toward the viewfinder
     * center (in fractions of the viewfinder, the mean of both directions; negative outward): the bubble grows from
     * its corner, so its inner edge moves by the change of [BubbleSize.scale]; the nearest size wins, but leaves the
     * [shown] one only once it is [HANDLE_HYSTERESIS] nearer, so a finger resting on a threshold does not flicker.
     */
    fun handleSize(from: BubbleSize, inward: Float, shown: BubbleSize = from): BubbleSize {
        val wanted = from.scale + inward
        val nearest = BubbleSize.entries.minBy { abs(it.scale - wanted) }
        return if (abs(nearest.scale - wanted) + HANDLE_HYSTERESIS < abs(shown.scale - wanted)) nearest else shown
    }

    /** Corner a bubble dropped with its center at ([x], [y]) in viewfinder fractions snaps to: the nearest. */
    fun nearestCorner(x: Float, y: Float): BubbleCorner = when {
        y < 0.5f -> if (x < 0.5f) BubbleCorner.TOP_LEFT else BubbleCorner.TOP_RIGHT
        else -> if (x < 0.5f) BubbleCorner.BOTTOM_LEFT else BubbleCorner.BOTTOM_RIGHT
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
