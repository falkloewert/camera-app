package de.falkloewert.cameraapp.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeLapseTest {

    private val frame = 33_333_333L // 30 fps camera

    private fun kept(selector: FrameSelector, timestamps: List<Long>) = timestamps.filter(selector::keep)

    @Test
    fun intervalPerFactor() {
        assertEquals(166_666_666L, TimeLapse.frameIntervalNanos(5.0))
        assertEquals(4_000_000_000L, TimeLapse.frameIntervalNanos(120.0))
    }

    @Test
    fun fiveTimesKeepsEveryFifthFrameOfA30FpsCamera() {
        val frames = (0L until 300).map { 1_000_000_000L + it * frame }
        val kept = kept(FrameSelector(TimeLapse.frameIntervalNanos(5.0)), frames)
        assertEquals(60, kept.size) // 10 s at 6 fps
        assertEquals(frames.first(), kept.first())
    }

    @Test
    fun jitterDoesNotSlowTheRateDown() {
        // Frames up to 3 ms early or late: scheduling from the kept frame would often wait one frame more
        // (about 285 frames), the grid keeps one per interval.
        val frames = (0L until 3000).map { it * frame + (it * 3 % 7 - 3) * 1_000_000 }
        val kept = kept(FrameSelector(TimeLapse.frameIntervalNanos(10.0)), frames)
        assertTrue(kept.size in 299..301) // 100 s at 3 fps
    }

    @Test
    fun aLongGapRestartsInsteadOfBursting() {
        val selector = FrameSelector(TimeLapse.frameIntervalNanos(5.0))
        val before = (0L until 30).map { it * frame }
        val after = (0L until 30).map { 10_000_000_000L + it * frame }
        kept(selector, before)
        val keptAfter = kept(selector, after)
        assertEquals(6, keptAfter.size)
        assertEquals(after.first(), keptAfter.first())
    }

    @Test
    fun aRealCameraRateBelowTheIntervalKeepsEveryFrame() {
        val frames = (0L until 10).map { it * 5_000_000_000L }
        assertEquals(frames, kept(FrameSelector(TimeLapse.frameIntervalNanos(120.0)), frames))
    }

    @Test
    fun aPauseMovesTheNextFrameInsteadOfLosingIt() {
        val second = 1_000_000_000L
        val selector = FrameSelector(TimeLapse.frameIntervalNanos(1800.0)) // one a minute
        assertTrue(selector.keep(0))
        selector.paused = true
        // 50 s recorded, then 30 s of pause with the due time in the middle of it.
        assertTrue(kept(selector, (50L..79L).map { it * second }).isEmpty())
        selector.paused = false
        val after = kept(selector, (80L..160L).map { it * second })
        // 10 s were left, then every minute again.
        assertEquals(listOf(90 * second, 150 * second), after)
    }

    @Test
    fun clipTimesAreEven30FpsInPresentationOrder() {
        // Decode order with a B-frame: 0, 3, 1, 2 in presentation ranks.
        val times = listOf(1_000_000L, 1_500_000L, 1_166_000L, 1_333_000L)
        assertEquals(listOf(0L, 100_000L, 33_333L, 66_666L), TimeLapse.clipTimesUs(times))
    }

    @Test
    fun clipDuration() {
        assertEquals(30_000L, TimeLapse.clipDurationMs(150_000, 5.0))
        assertEquals(30_000L, TimeLapse.clipDurationMs(3_600_000, 120.0))
        assertEquals(0L, TimeLapse.clipDurationMs(-1, 5.0))
    }

    @Test
    fun theCaptureRateSaysTheFactor() {
        assertEquals(6f, TimeLapse.captureFps(5.0))
        assertEquals(1f / 60, TimeLapse.captureFps(1800.0))
    }

    @Test
    fun factorsAsSpecified() {
        assertEquals(TimeLapse.FACTORS.sorted().distinct(), TimeLapse.FACTORS)
        assertTrue(TimeLapse.DEFAULT_FACTOR.toInt() in TimeLapse.FACTORS)
        assertTrue(TimeLapse.FACTORS.all { it.toDouble() in TimeLapse.RANGE })
        // One minute in 25 s: two given times need more than whole numbers.
        assertEquals(80_000_000L, TimeLapse.frameIntervalNanos(2.4))
    }

    @Test
    fun timeLapseSizeLimitLeavesRoomForCopyAndRefusesWhenTooTight() {
        val mb = 1024L * 1024L
        // 150 MB free -> 50 MB above 100 MB reserve -> 25 MB budget (never bumped back up to 100 MB!).
        assertEquals(25L * mb, timeLapseSizeLimitBytes(150L * mb))
        // Below reserve -> null so recording fails upfront instead of losing the finished clip on ENOSPC.
        assertNull(timeLapseSizeLimitBytes(100L * mb))
        assertNull(timeLapseSizeLimitBytes(50L * mb))
    }
}
