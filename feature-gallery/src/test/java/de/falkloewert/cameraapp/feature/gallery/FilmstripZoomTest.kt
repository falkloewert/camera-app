package de.falkloewert.cameraapp.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmstripZoomTest {
    @Test
    fun anchoredSliderHasNoJumpNeverReversesAndReachesBothEnds() {
        // Large offset (> 40 dp): finger at 200 dp, thumb at 100 dp on 300 dp track.
        val width = 300f
        val xF = 200f
        val xT = 100f
        assertEquals(xT, mapAnchoredSlider(xF, xF, xT, width), 1e-4f)

        // Moving left toward thumb must ALWAYS move thumb left (never backward against the finger!).
        var prev = mapAnchoredSlider(xF, xF, xT, width)
        for (x in 199 downTo 0) {
            val cur = mapAnchoredSlider(x.toFloat(), xF, xT, width)
            assertTrue("reversed at x=$x: cur=$cur > prev=$prev", cur <= prev)
            prev = cur
        }
        assertEquals(0f, prev, 1e-4f)

        // Moving right must always move thumb right and reach exact width.
        prev = mapAnchoredSlider(xF, xF, xT, width)
        for (x in 201..300) {
            val cur = mapAnchoredSlider(x.toFloat(), xF, xT, width)
            assertTrue("reversed at x=$x: cur=$cur < prev=$prev", cur >= prev)
            prev = cur
        }
        assertEquals(width, prev, 1e-4f)

        // Anchor right at the right edge (xF == width, xT == 250): pushing 24 dp past still reaches exact width.
        assertEquals(width, mapAnchoredSlider(width + 24f, width, 250f, width), 1e-4f)
        // Anchor right at the left edge (xF == 0, xT == 50): pushing 24 dp past left reaches 0.
        assertEquals(0f, mapAnchoredSlider(-24f, 0f, 50f, width), 1e-4f)
    }

    @Test
    fun deadZonePreservesPositionAndOutsideJumpsOneToOne() {
        val inside = FineScrubSession(60_000L, 300f, 380f, startPositionMs = 12_000L, downXDp = 75f, startTimeMs = 0L)
        assertFalse(inside.jumpedOnDown)
        assertEquals(12_000L, inside.positionMs)

        val outside = FineScrubSession(60_000L, 300f, 380f, startPositionMs = 12_000L, downXDp = 150f, startTimeMs = 0L)
        assertTrue(outside.jumpedOnDown)
        assertEquals(30_000L, outside.positionMs)
        // Exact 1:1 after jump.
        assertEquals(40_000L, outside.moveTo(200f, uptimeMs = 50L, livePositionMs = outside.positionMs).positionMs)
    }

    @Test
    fun slowContinuousDragOpensFilmstripAndPreloadsEarly() {
        val session = FineScrubSession(60_000L, 300f, 380f, startPositionMs = 20_000L, downXDp = 100f, startTimeMs = 0L)
        session.beginDrag(20_000L)
        var preloaded = false
        var opened = false
        // 120 Hz continuous slow drag (~25 dp/s): 0.2 dp every 8 ms (stays within 14 dp for 380 ms).
        var x = 100f
        var t = 0L
        repeat(60) {
            t += 8L
            x += 0.2f
            val step = session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs)
            if (step.preloadDue) preloaded = true
            if (step.stripToggled && step.stripOpen) opened = true
        }
        assertTrue("expected preload at 120 ms", preloaded)
        assertTrue("expected filmstrip open at 380 ms", opened)
        assertTrue(session.stripOpen)
    }

    @Test
    fun exitSwipeThresholdAllows250DpPerSecAndRejects16DpLiftJitterButExitsOn600DpPerSec() {
        val session = FineScrubSession(60_000L, 300f, 380f, startPositionMs = 20_000L, downXDp = 100f, startTimeMs = 0L)
        // Open filmstrip via dwell.
        val openStep = session.tick(FineScrubSession.DWELL_TRIGGER_MS, livePositionMs = 20_000L)
        assertTrue(openStep.stripToggled && openStep.stripOpen)

        // 250 dp/s over 60 dp (240 ms): stays inside the filmstrip (only 25 dp per 100 ms < 48 dp)!
        var x = 100f
        var t = FineScrubSession.DWELL_TRIGGER_MS
        repeat(15) {
            t += 16L
            x += 4f // 4 dp / 16 ms = 250 dp/s
            val s = session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs)
            assertTrue("exited too early at step $it", s.stripOpen)
        }

        // Lift-off jitter of 16 dp in 16 ms: stays inside the filmstrip (16 dp < 48 dp)!
        t += 120L
        session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs)
        t += 16L
        x += 16f
        assertTrue(session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs).stripOpen)

        // Deliberate brisk swipe at 600 dp/s (60 dp over 100 ms): cleanly exits back to normal slider with no jump!
        t += 150L
        session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs)
        val posBeforeSwipe = session.positionMs
        var exited = false
        repeat(6) {
            t += 16L
            x += 9.6f // 600 dp/s
            val s = session.moveTo(x, uptimeMs = t, livePositionMs = session.positionMs)
            if (s.stripToggled && !s.stripOpen) {
                exited = true
                // No sudden jump on exit: moved smoothly forward.
                assertTrue(s.positionMs >= posBeforeSwipe)
            }
        }
        assertTrue("expected brisk 600 dp/s swipe to exit filmstrip", exited)
        assertFalse(session.stripOpen)

        // After exiting, reaching right end of slider reaches exact durationMs (60_000 ms).
        val atEnd = session.moveTo(300f, uptimeMs = t + 50L, livePositionMs = session.positionMs)
        assertEquals(60_000L, atEnd.positionMs)
        val atStart = session.moveTo(0f, uptimeMs = t + 100L, livePositionMs = session.positionMs)
        assertEquals(0L, atStart.positionMs)
    }

    @Test
    fun edgeAutoScrollInFilmstripReachesVideoEndEvenWhenStartedNearEdge() {
        val session = FineScrubSession(60_000L, 300f, 380f, startPositionMs = 54_000L, downXDp = 270f, startTimeMs = 0L)
        session.tick(FineScrubSession.DWELL_TRIGGER_MS, livePositionMs = 54_000L)
        assertTrue(session.stripOpen)

        // Push 40 dp past the slider's right end (into › margin) and tick until end is reached.
        var t = FineScrubSession.DWELL_TRIGGER_MS + 16L
        session.moveTo(340f, uptimeMs = t, livePositionMs = session.positionMs)
        repeat(200) {
            t += 16L
            session.tick(t, livePositionMs = session.positionMs)
        }
        assertEquals(60_000L, session.positionMs)
    }

    @Test
    fun edgeFadeStrengthIsZeroOnceVideoEndIsInsideWindow() {
        val msPerDp = 5_000.0 / 380.0
        // Video end is inside or flush with strip => overflow <= 0 => fade = 0.
        assertEquals(0f, edgeFadeStrength(-500.0, msPerDp), 1e-6f)
        assertEquals(0f, edgeFadeStrength(0.0, msPerDp), 1e-6f)
        // Half of 40 dp overflow => 0.5 strength.
        assertEquals(0.5f, edgeFadeStrength(20.0 * msPerDp, msPerDp), 1e-4f)
        // >= 40 dp overflow => full 1.0 fade.
        assertEquals(1f, edgeFadeStrength(40.0 * msPerDp, msPerDp), 1e-6f)
        assertEquals(1f, edgeFadeStrength(50_000.0, msPerDp), 1e-6f)
    }

    @Test
    fun shortVideosUnder1500MsNeverOpenFilmstrip() {
        for (dur in listOf(0L, 400L, 1_499L)) {
            val s = FineScrubSession(dur, 300f, 380f, startPositionMs = 0L, downXDp = 100f, startTimeMs = 0L)
            assertFalse("dur=$dur", s.canOpenStrip)
            val tick = s.tick(1_000L, livePositionMs = 0L)
            assertFalse(tick.stripOpen)
            assertFalse(tick.stripToggled)
        }
        val at1500 = FineScrubSession(1_500L, 300f, 380f, startPositionMs = 0L, downXDp = 100f, startTimeMs = 0L)
        assertTrue(at1500.canOpenStrip)
        assertEquals(500.0, at1500.fineVisibleMs, 1e-6)
    }

    @Test
    fun targetBoxFillsShortSideAndCapsUltraWide() {
        assertEquals(192 to 108, targetBox(1920, 1080, 108))
        assertEquals(108 to 192, targetBox(1080, 1920, 108))
        assertEquals(216 to 108, targetBox(4000, 1000, 108))
        assertEquals(108 to 108, targetBox(0, 0, 108))
    }
}
