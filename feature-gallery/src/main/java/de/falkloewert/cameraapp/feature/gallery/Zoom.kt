package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [scale] 1 = the whole picture fits the view; [offset] moves its middle away from the view's middle, in pixels. */
internal data class Zoom(val scale: Float = 1f, val offset: Offset = Offset.Zero)

/** A picture of [image] pixels in a [view]: how far it zooms and where it lies. Pure, see ZoomTest. */
internal data class ZoomArea(val view: Size, val image: IntSize) {
    private val fit = min(view.width / image.width, view.height / image.height)

    /** The picture's size at scale 1. */
    val fitted = Size(image.width * fit, image.height * fit)

    /** Far enough to see single pixels, also in a panorama many times wider than the screen. */
    val maxScale = max(MIN_MAX_SCALE, PIXEL_SCALE / fit)

    /** A double tap fills the view, at least [DOUBLE_TAP_SCALE]. */
    val doubleTapScale = max(DOUBLE_TAP_SCALE, max(view.width / fitted.width, view.height / fitted.height)).coerceAtMost(maxScale)

    /** [zoom] kept in range: no smaller than the view, no gap at an edge while the picture is larger than the view. */
    fun clamp(zoom: Zoom): Zoom {
        val scale = zoom.scale.coerceIn(1f, maxScale)
        val x = max(0f, (fitted.width * scale - view.width) / 2)
        val y = max(0f, (fitted.height * scale - view.height) / 2)
        return Zoom(scale, Offset(zoom.offset.x.coerceIn(-x, x), zoom.offset.y.coerceIn(-y, y)))
    }

    /** Scaled by [factor] around the point [at] of the view, which then moves by [pan]. */
    fun transform(zoom: Zoom, at: Offset, factor: Float, pan: Offset): Zoom {
        val scale = (zoom.scale * factor).coerceIn(1f, maxScale)
        val anchor = at - Offset(view.width / 2, view.height / 2)
        return clamp(Zoom(scale, anchor + (zoom.offset - anchor) * (scale / zoom.scale) + pan))
    }

    /** Where the picture lies in the view. */
    fun place(zoom: Zoom): Rect {
        val size = fitted * zoom.scale
        return Rect(Offset((view.width - size.width) / 2 + zoom.offset.x, (view.height - size.height) / 2 + zoom.offset.y), size)
    }

    /** The part of the picture inside the view, in its own pixels; null if none is. */
    fun visible(zoom: Zoom): Region? {
        val place = place(zoom)
        val perPixel = place.width / image.width
        val left = ((max(0f, place.left) - place.left) / perPixel).toInt().coerceIn(0, image.width)
        val top = ((max(0f, place.top) - place.top) / perPixel).toInt().coerceIn(0, image.height)
        val right = ((min(view.width, place.right) - place.left) / perPixel).roundToInt().coerceIn(0, image.width)
        val bottom = ((min(view.height, place.bottom) - place.top) / perPixel).roundToInt().coerceIn(0, image.height)
        return Region(left, top, right - left, bottom - top).takeIf { it.width > 0 && it.height > 0 }
    }

    private companion object {
        const val MIN_MAX_SCALE = 5f
        const val PIXEL_SCALE = 1.5f
        const val DOUBLE_TAP_SCALE = 2.5f
    }
}

/** A part of a picture, in pixels. */
internal data class Region(val left: Int, val top: Int, val width: Int, val height: Int)

/** The [zoom] of one picture on screen; [area] is null until the picture's size is known. */
@Stable
internal class ZoomState {
    var area by mutableStateOf<ZoomArea?>(null)
        private set
    var zoom by mutableStateOf(Zoom())
        private set
    val zoomed get() = zoom.scale > 1f

    fun show(area: ZoomArea) {
        if (area == this.area) return
        // The picture at another size (the phone turned): the old offset would mean nothing.
        this.area = area
        zoom = Zoom()
    }

    fun transform(at: Offset, factor: Float, pan: Offset) {
        // Compose has no centre for the event that lifts the last finger; it would make the offset NaN and the photo vanish.
        if (at.isSpecified) area?.let { zoom = it.transform(zoom, at, factor, pan) }
    }

    fun reset() {
        zoom = Zoom()
    }

    suspend fun toggle(at: Offset) {
        val area = area ?: return
        val from = zoom
        val to = if (zoomed) Zoom() else area.transform(from, at, area.doubleTapScale / from.scale, Offset.Zero)
        animate(0f, 1f, animationSpec = tween(ZOOM_MS)) { t, _ ->
            zoom = Zoom(from.scale + (to.scale - from.scale) * t, from.offset + (to.offset - from.offset) * t)
        }
    }

    private companion object {
        const val ZOOM_MS = 250
    }
}
