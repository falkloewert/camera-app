package de.falkloewert.cameraapp.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoScrubTest {
    @Test
    fun scalesStayStrictlyMonotonicAcrossEveryDuration() {
        val trackDp = 280f
        for (durationMs in listOf(500L, 1_000L, 2_000L, 5_000L, 15_000L, 60_000L, 600_000L, 3_600_000L)) {
            val session = ScrubSession(durationMs, trackDp, startPositionMs = 0L, downXDp = 0f, anchorYDp = 0f)
            assertTrue("duration=$durationMs fine=${session.fineScale}", session.fineScale > 0.0)
            assertTrue(
                "duration=$durationMs fine=${session.fineScale} < slow=${session.slowScale}",
                session.fineScale < session.slowScale,
            )
            assertTrue(
                "duration=$durationMs slow=${session.slowScale} <= 0.5",
                session.slowScale <= 0.5,
            )
            assertTrue(
                "duration=$durationMs barSlow=${session.barSlowScale} >= fine=${session.fineScale}",
                session.barSlowScale >= session.fineScale,
            )
            assertTrue(
                "duration=$durationMs barSlow=${session.barSlowScale} < 1.0",
                session.barSlowScale < 1.0,
            )
        }
    }

    @Test
    fun thumbDeadZonePreservesExactFrameWhileOutsideJumps() {
        // 10 s on 200 dp => thumb at 5 s sits at 100 dp.
        val inside = ScrubSession(10_000L, 200f, startPositionMs = 5_000L, downXDp = 120f, anchorYDp = 24f)
        assertFalse(inside.jumpedOnDown)
        assertEquals(5_000L, inside.positionMs)

        val outside = ScrubSession(10_000L, 200f, startPositionMs = 5_000L, downXDp = 150f, anchorYDp = 24f)
        assertTrue(outside.jumpedOnDown)
        assertEquals(7_500L, outside.positionMs)
    }

    @Test
    fun verticalGearUsesHysteresisWithoutChatter() {
        assertEquals(ScrubGear.NORMAL, nextScrubGear(ScrubGear.NORMAL, 63f))
        assertEquals(ScrubGear.SLOW, nextScrubGear(ScrubGear.NORMAL, 64f))
        // Stays in SLOW down to 54 dp, drops back below 54 dp.
        assertEquals(ScrubGear.SLOW, nextScrubGear(ScrubGear.SLOW, 55f))
        assertEquals(ScrubGear.NORMAL, nextScrubGear(ScrubGear.SLOW, 53f))
        // Enters FINE at 128 dp, stays until below 118 dp.
        assertEquals(ScrubGear.FINE, nextScrubGear(ScrubGear.SLOW, 128f))
        assertEquals(ScrubGear.FINE, nextScrubGear(ScrubGear.FINE, 119f))
        assertEquals(ScrubGear.SLOW, nextScrubGear(ScrubGear.FINE, 117f))
        // Direct jump across both thresholds works in either direction.
        assertEquals(ScrubGear.FINE, nextScrubGear(ScrubGear.NORMAL, 150f))
        assertEquals(ScrubGear.NORMAL, nextScrubGear(ScrubGear.FINE, 20f))
    }

    @Test
    fun slowHorizontalDragMovesLessThanFastDragOnBar() {
        val slow = ScrubSession(60_000L, 300f, startPositionMs = 10_000L, downXDp = 50f, anchorYDp = 24f)
        val fast = ScrubSession(60_000L, 300f, startPositionMs = 10_000L, downXDp = 50f, anchorYDp = 24f)
        // Same 30 dp travel: slow takes 3 s (10 dp/s), fast takes 100 ms (300 dp/s).
        var slowX = 50f
        repeat(30) {
            slowX += 1f
            slow.move(slowX, 24f, dxDp = 1f, dtMs = 100L)
        }
        var fastX = 50f
        repeat(10) {
            fastX += 3f
            fast.move(fastX, 24f, dxDp = 3f, dtMs = 10L)
        }
        val slowDelta = slow.positionMs - 10_000L
        val fastDelta = fast.positionMs - 10_000L
        // Fast drag starts at full speed immediately (first sample initializes EMA, not 0).
        assertEquals(6_000L, fastDelta)
        assertTrue("expected slowDelta ($slowDelta) << fastDelta ($fastDelta)", slowDelta < fastDelta / 3)
    }

    @Test
    fun liftedGearsIgnoreHorizontalSpeed() {
        val s1 = ScrubSession(60_000L, 300f, startPositionMs = 20_000L, downXDp = 100f, anchorYDp = 200f)
        val s2 = ScrubSession(60_000L, 300f, startPositionMs = 20_000L, downXDp = 100f, anchorYDp = 200f)
        // Lift 140 dp into FINE gear, then drag 20 dp slowly vs fast: both move the exact same distance.
        val r1 = s1.move(100f, 60f, dxDp = 0f, dtMs = 16L)
        assertTrue(r1.gearChanged)
        assertEquals(ScrubGear.FINE, r1.gear)
        s2.move(100f, 60f, dxDp = 0f, dtMs = 16L)

        var x1 = 100f
        repeat(20) {
            x1 += 1f
            s1.move(x1, 60f, dxDp = 1f, dtMs = 100L) // 10 dp/s
        }
        var x2 = 100f
        repeat(4) {
            x2 += 5f
            s2.move(x2, 60f, dxDp = 5f, dtMs = 10L) // 500 dp/s
        }
        assertEquals(s1.positionMs, s2.positionMs)
        // 20 dp at 15 ms/dp = 300 ms.
        assertEquals(20_300L, s1.positionMs)
    }

    @Test
    fun subMillisecondIncrementsAccumulateWithoutStalling() {
        // 1 s video on 300 dp => base 3.33 ms/dp, fineScale 0.25 => 0.833 ms/dp.
        // 0.4 dp per event is 0.333 ms/event, which would round to 0 ms every step if accumulated as Long.
        val session = ScrubSession(1_000L, 300f, startPositionMs = 0L, downXDp = 0f, anchorYDp = 200f)
        session.move(0f, 60f, dxDp = 0f, dtMs = 16L) // enter FINE
        var x = 0f
        repeat(150) {
            x += 0.4f
            session.move(x, 60f, dxDp = 0.4f, dtMs = 16L)
        }
        // 60 dp * 0.833 ms/dp = 50 ms.
        assertEquals(50L, session.positionMs)
    }

    @Test
    fun reachingTrackEndsInNormalZoneReachesExactZeroAndEndWithoutDivisionByZero() {
        val session = ScrubSession(60_000L, 300f, startPositionMs = 30_000L, downXDp = 150f, anchorYDp = 24f)
        // Slow drag creates lag behind finger, then reaching right end hits exact durationMs.
        var x = 150f
        repeat(30) {
            x += 1f
            session.move(x, 24f, dxDp = 1f, dtMs = 100L)
        }
        assertTrue(session.positionMs < 36_000L)
        val atEnd = session.move(300f, 24f, dxDp = 120f, dtMs = 100L)
        assertEquals(60_000L, atEnd.positionMs)
        val pastEnd = session.move(340f, 24f, dxDp = 40f, dtMs = 50L)
        assertEquals(60_000L, pastEnd.positionMs)
        val atStart = session.move(0f, 24f, dxDp = -340f, dtMs = 200L)
        assertEquals(0L, atStart.positionMs)
        val pastStart = session.move(-20f, 24f, dxDp = -20f, dtMs = 50L)
        assertEquals(0L, pastStart.positionMs)
    }

    @Test
    fun velocityScaleInterpolatesLogarithmically() {
        val min = 0.01
        assertEquals(min, velocityScale(10.0, min), 1e-6)
        assertEquals(min, velocityScale(20.0, min), 1e-6)
        // Midpoint speed (80 dp/s) lands at geometric mean sqrt(0.01) = 0.10, not arithmetic 0.505.
        assertEquals(0.10, velocityScale(80.0, min), 1e-6)
        assertEquals(1.0, velocityScale(140.0, min), 1e-6)
        assertEquals(1.0, velocityScale(300.0, min), 1e-6)
    }
}
