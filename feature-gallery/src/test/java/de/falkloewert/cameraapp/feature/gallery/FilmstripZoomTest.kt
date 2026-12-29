package de.falkloewert.cameraapp.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmstripZoomTest {
    @Test
    fun timeUnderStationaryFingerStaysConstantThroughoutZoomIn() {
        val zoom = FilmstripZoom()
        // 60 s video on 300 dp strip, touch outside dead zone at 40% (120 dp => 24_000 ms).
        assertTrue(zoom.down(downXDp = 120f, trackWidthDp = 300f, livePositionMs = 0L, liveDurationMs = 60_000L))
        assertEquals(24_000L, zoom.positionMs)

        // Dwell triggers zoom after 380 ms.
        val trigger = zoom.tick(FilmstripZoom.DWELL_TRIGGER_MS)
        assertTrue(trigger.zoomEntered)
        assertTrue(zoom.zoomed)

        // Advance zoom-in frame by frame (16 ms): time under finger stays exact 24_000 ms and cursor stays at 0.40!
        repeat(20) {
            zoom.tick(16L)
            assertEquals("step $it time drifted", 24_000L, zoom.positionMs)
            assertEquals("step $it cursorFrac drifted", 0.4f, zoom.cursorFrac, 0.002f)
            assertTrue(zoom.windowStartMs >= 0.0)
            assertTrue(zoom.windowStartMs + zoom.visibleMs <= 60_000.0 + 1e-6)
        }
        assertEquals(1.0, zoom.zoomProgress, 1e-6)
        assertEquals(4_000.0, zoom.visibleMs, 1.0)
        // Moving right 15 dp (5% of 300 dp) inside 4 s window moves cursor 1:1 by 200 ms.
        assertEquals(24_200L, zoom.moveTo(135f, zoom.positionMs))
        assertEquals(0.45f, zoom.cursorFrac, 0.002f)
    }

    @Test
    fun cursorStaysInsideZeroToOneDuringZoomOutAtStartAndEnd() {
        for (targetX in listOf(0f, 3f, 150f, 297f, 300f)) {
            val zoom = FilmstripZoom()
            zoom.down(downXDp = targetX, trackWidthDp = 300f, livePositionMs = 30_000L, liveDurationMs = 60_000L)
            zoom.tick(FilmstripZoom.DWELL_TRIGGER_MS)
            repeat(20) { zoom.tick(16L) }
            assertEquals(1.0, zoom.zoomProgress, 1e-6)

            // Move to an inner point near the end (e.g. 58 s inside 56..60 s window) and release.
            if (targetX >= 297f) zoom.moveTo(150f, zoom.positionMs)
            val finalPos = zoom.positionMs
            zoom.up()

            repeat(25) {
                zoom.tick(16L)
                val frac = zoom.cursorFrac
                assertTrue("targetX=$targetX step=$it frac=$frac out of 0..1", frac in 0f..1f)
                assertTrue("windowStart=${zoom.windowStartMs} < 0", zoom.windowStartMs >= -1e-6)
                assertTrue("windowEnd > dur", zoom.windowStartMs + zoom.visibleMs <= 60_000.0 + 1e-6)
                assertEquals(finalPos, zoom.positionMs)
            }
            assertEquals(0.0, zoom.zoomProgress, 1e-6)
            assertEquals(0.0, zoom.windowStartMs, 1e-6)
            assertEquals(60_000.0, zoom.visibleMs, 1e-6)
        }
    }

    @Test
    fun deadZoneUsesGrabOffsetWithoutJumpEvenIfVideoPlayedBeforeZoom() {
        val zoom = FilmstripZoom()
        // 60 s video, cursor at 6 dp (1_200 ms), finger lands 18 dp away at 24 dp (inside 24 dp dead zone).
        assertFalse(zoom.down(downXDp = 24f, trackWidthDp = 300f, livePositionMs = 1_200L, liveDurationMs = 60_000L))
        assertEquals(1_200L, zoom.positionMs)

        // Simulate playing video advancing by 350 ms before dwell triggers at 380 ms:
        // grab offset locks to livePositionMs (1_550 ms) with zero jump and windowStart >= 0!
        val entered = zoom.tick(FilmstripZoom.DWELL_TRIGGER_MS, livePositionMs = 1_550L)
        assertTrue(entered.zoomEntered)
        assertEquals(1_550L, zoom.positionMs)
        repeat(20) {
            zoom.tick(16L, livePositionMs = zoom.positionMs)
            assertEquals(1_550L, zoom.positionMs)
            assertTrue("windowStart went negative: ${zoom.windowStartMs}", zoom.windowStartMs >= 0.0)
            assertTrue(zoom.cursorFrac in 0f..1f)
        }
    }

    @Test
    fun reGrabMidZoomOutUsesCurrentWindowAndZoomsBackIn() {
        val zoom = FilmstripZoom()
        zoom.down(downXDp = 150f, trackWidthDp = 300f, livePositionMs = 0L, liveDurationMs = 60_000L)
        zoom.tick(FilmstripZoom.DWELL_TRIGGER_MS)
        repeat(20) { zoom.tick(16L) } // fully zoomed around 30_000 ms (28..32 s)
        zoom.up()
        repeat(6) { zoom.tick(16L) } // partway through zoom-out
        val midVisible = zoom.visibleMs
        val midStart = zoom.windowStartMs
        assertTrue(zoom.zoomProgress in 0.1..0.9)

        // Touch at 75% of the currently visible window (far from 50% cursor): jumps inside current window, not 0..60 s.
        val expected = (midStart + 0.75 * midVisible).toLong()
        assertTrue(zoom.down(downXDp = 225f, trackWidthDp = 300f, livePositionMs = zoom.positionMs, liveDurationMs = 60_000L))
        assertEquals(expected.toDouble(), zoom.positionMs.toDouble(), 5.0)
        assertTrue(zoom.zoomed) // immediately resumes zoom-in without waiting 380 ms again
        repeat(20) { zoom.tick(16L) }
        assertEquals(1.0, zoom.zoomProgress, 1e-6)
        assertEquals(expected.toDouble(), zoom.positionMs.toDouble(), 5.0)
    }

    @Test
    fun edgeScrollOnlyTriggersPastStripEndsAndWorksDuringZoomAnimation() {
        val zoom = FilmstripZoom()
        zoom.down(downXDp = 150f, trackWidthDp = 300f, livePositionMs = 0L, liveDurationMs = 60_000L)
        zoom.tick(FilmstripZoom.DWELL_TRIGGER_MS) // zoom starts (still animating p < 1)

        // 20 dp from right edge (280 dp) is INSIDE the strip: no auto-scroll!
        zoom.moveTo(280f, zoom.positionMs)
        val insideStart = zoom.windowStartMs
        zoom.tick(100L)
        // Zoom-in moves windowStart to keep cursor pinned, NOT past-edge scroll; verify once settled it stays still:
        repeat(20) { zoom.tick(16L) }
        val settledStart = zoom.windowStartMs
        val settledPos = zoom.positionMs
        repeat(10) { zoom.tick(50L) }
        assertEquals(settledStart, zoom.windowStartMs, 1e-6)
        assertEquals(settledPos, zoom.positionMs)

        // Now push 30 dp PAST the right end (330 dp): window pans forward while cursor stays clamped at 1.0!
        zoom.moveTo(330f, zoom.positionMs)
        val beforePan = zoom.positionMs
        repeat(10) {
            val tick = zoom.tick(50L)
            assertTrue(tick.positionChanged)
            assertEquals(1f, zoom.cursorFrac, 1e-6f)
        }
        assertTrue("expected forward pan: ${zoom.positionMs} > $beforePan", zoom.positionMs > beforePan + 500L)

        // Also test edge scroll mid-zoom-animation on a fresh session:
        val midAnim = FilmstripZoom()
        midAnim.down(downXDp = 290f, trackWidthDp = 300f, livePositionMs = 0L, liveDurationMs = 60_000L)
        midAnim.tick(FilmstripZoom.DWELL_TRIGGER_MS)
        midAnim.moveTo(-24f, midAnim.positionMs) // push past left end during zoom-in animation
        val beforeLeft = midAnim.positionMs
        repeat(8) { midAnim.tick(20L) }
        assertTrue("expected left pan during animation", midAnim.positionMs < beforeLeft)
        assertEquals(0f, midAnim.cursorFrac, 1e-6f)
    }

    @Test
    fun handlesEdgeCaseDurationsCleanly() {
        // 0 ms and 400 ms: never zoom, never crash, cursor stays 0..1.
        for (dur in listOf(0L, 400L)) {
            val z = FilmstripZoom()
            z.down(downXDp = 150f, trackWidthDp = 300f, livePositionMs = 0L, liveDurationMs = dur)
            val tick = z.tick(500L)
            assertFalse("dur=$dur should not zoom", tick.zoomEntered)
            assertFalse("dur=$dur zoomed", z.zoomed)
            assertEquals(0.0, z.zoomProgress, 1e-6)
            assertTrue(z.cursorFrac in 0f..1f)
        }

        // 1_500 ms: zooms 3x to 500 ms window.
        val short1500 = FilmstripZoom()
        short1500.down(150f, 300f, 0L, 1_500L)
        assertTrue(short1500.tick(FilmstripZoom.DWELL_TRIGGER_MS).zoomEntered)
        repeat(20) { short1500.tick(16L) }
        assertEquals(500.0, short1500.visibleMs, 1.0)

        // 6_000 ms: zooms 3x to 2_000 ms window.
        val medium6s = FilmstripZoom()
        medium6s.down(150f, 300f, 0L, 6_000L)
        assertTrue(medium6s.tick(FilmstripZoom.DWELL_TRIGGER_MS).zoomEntered)
        repeat(20) { medium6s.tick(16L) }
        assertEquals(2_000.0, medium6s.visibleMs, 1.0)

        // 10 minutes (600_000 ms): zooms to 4_000 ms window cleanly with logarithmic easing.
        val long10m = FilmstripZoom()
        long10m.down(150f, 300f, 0L, 600_000L)
        assertTrue(long10m.tick(FilmstripZoom.DWELL_TRIGGER_MS).zoomEntered)
        repeat(20) { long10m.tick(16L) }
        assertEquals(4_000.0, long10m.visibleMs, 1.0)
        assertEquals(300_000L, long10m.positionMs)
    }

    @Test
    fun targetBoxFillsShortSideAndCapsUltraWide() {
        // 16:9 landscape at 108 px strip height => height 108, width 192.
        assertEquals(192 to 108, targetBox(1920, 1080, 108))
        // 9:16 portrait at 108 px strip height => width 108, height 192.
        assertEquals(108 to 192, targetBox(1080, 1920, 108))
        // Ultra-wide capped at 2x strip height.
        assertEquals(216 to 108, targetBox(4000, 1000, 108))
        // Unknown dimensions fall back to square.
        assertEquals(108 to 108, targetBox(0, 0, 108))
    }

    @Test
    fun frameBucketsSnapToCleanGrid() {
        assertEquals(500L, frameBucketMs(6_000.0, 8))
        assertEquals(5_000L, frameBucketMs(60_000.0, 8))
        assertEquals(250L, frameBucketMs(4_000.0, 8))
    }
}
