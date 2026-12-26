package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTest {
    private val view = Size(1000f, 2000f)
    private val photo = ZoomArea(view, IntSize(3000, 4000))
    private val panorama = ZoomArea(view, IntSize(18_000, 3_000))

    @Test
    fun theWholePictureFitsAndLiesInTheMiddle() {
        assertEquals(Size(1000f, 4000f / 3), photo.fitted)
        assertEquals(view.height / 2, photo.place(Zoom()).center.y, 0.5f)
        assertEquals(Region(0, 0, 3000, 4000), photo.visible(Zoom()))
    }

    @Test
    fun thePointUnderTheFingersStaysThere() {
        val at = Offset(400f, 900f)
        fun pictureAt(zoom: Zoom) = photo.place(zoom).let { Offset((at.x - it.left) / it.width, (at.y - it.top) / it.height) }
        val before = pictureAt(Zoom())
        val zoomed = photo.transform(Zoom(), at, 3f, Offset.Zero)
        assertEquals(3f, zoomed.scale, 0f)
        assertEquals(before.x, pictureAt(zoomed).x, 0.001f)
        assertEquals(before.y, pictureAt(zoomed).y, 0.001f)
    }

    @Test
    fun noGapAtTheEdgesAndNeverSmallerThanTheView() {
        val right = photo.clamp(Zoom(3f, Offset(99_999f, 99_999f)))
        assertEquals(0f, photo.place(right).left, 0.01f)
        assertEquals(0f, photo.place(right).top, 0.01f)
        assertEquals(Zoom(), photo.clamp(Zoom(0.3f, Offset(50f, 50f))))
        // Not yet as tall as the view: stays in the middle.
        assertEquals(0f, photo.clamp(Zoom(1.2f, Offset(0f, 80f))).offset.y, 0f)
    }

    @Test
    fun aPanoramaZoomsToItsPixelsAndADoubleTapFillsTheScreen() {
        assertTrue(panorama.fitted.width * panorama.maxScale >= 18_000)
        assertEquals(view.height, panorama.fitted.height * panorama.doubleTapScale, 1f)
        assertEquals(2.5f, photo.doubleTapScale, 0f)
    }

    @Test
    fun onlyThePartInTheViewIsVisible() {
        val zoomed = panorama.clamp(Zoom(panorama.doubleTapScale, Offset.Zero))
        val part = panorama.visible(zoomed)!!
        assertEquals(1_500, part.width, 2)
        assertEquals(18_000 / 2, part.left + part.width / 2, 2)
        assertEquals(3_000, part.height, 2)
    }

    /** The event that lifts the last finger has no centre; the photo used to vanish after it. */
    @Test
    fun liftingTheFingerKeepsThePhotoWhereItIs() {
        val state = ZoomState().apply { show(photo) }
        state.transform(Offset(500f, 1000f), 3f, Offset(40f, 0f))
        val before = state.zoom

        state.transform(Offset.Unspecified, 1f, Offset.Zero)

        assertEquals(before, state.zoom)
        assertEquals(Offset(40f, 0f), state.zoom.offset)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertTrue("$expected but was $actual", kotlin.math.abs(expected - actual) <= tolerance)
}
