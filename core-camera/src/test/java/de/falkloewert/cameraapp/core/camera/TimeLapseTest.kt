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
        assertEquals(166_666_666L, TimeLapse.frameIntervalNanos(5))
        assertEquals(4_000_000_000L, TimeLapse.frameIntervalNanos(120))
        // 1800x keeps one frame per minute.
        assertEquals(60_000_000_000L, TimeLapse.frameIntervalNanos(1800))
    }

    @Test
    fun everyIntegerFactorFromOneToOneThousandEightHundredIsSupported() {
        assertTrue(TimeLapse.isSupported(1))
        assertTrue(TimeLapse.isSupported(1800))
        assertTrue(TimeLapse.isSupported(47))
        org.junit.Assert.assertFalse(TimeLapse.isSupported(0))
        org.junit.Assert.assertFalse(TimeLapse.isSupported(-5))
        org.junit.Assert.assertFalse(TimeLapse.isSupported(1801))
    }

    @Test
    fun longIntervalsKeepOneFramePerMinuteAt1800x() {
        val selector = FrameSelector(TimeLapse.frameIntervalNanos(1800))
        assertEquals(true, selector.keep(1_000_000_000L))
        assertEquals(false, selector.keep(59_966_666_667L))
        assertEquals(true, selector.keep(61_000_000_000L))
        assertEquals(false, selector.keep(61_033_333_333L))
        assertEquals(true, selector.keep(121_000_000_000L))
    }

    @Test
    fun clipDurationAtTheUpperLimit() {
        assertEquals(2_000L, TimeLapse.clipDurationMs(3_600_000, 1800))
        assertEquals(0L, TimeLapse.clipDurationMs(1_000, 1800))
    }

    @Test
    fun fiveTimesKeepsEveryFifthFrameOfA30FpsCamera() {
        val frames = (0L until 300).map { 1_000_000_000L + it * frame }
        val kept = kept(FrameSelector(TimeLapse.frameIntervalNanos(5)), frames)
        assertEquals(60, kept.size) // 10 s at 6 fps
        assertEquals(frames.first(), kept.first())
    }

    @Test
    fun jitterDoesNotSlowTheRateDown() {
        // Frames up to 3 ms early or late: scheduling from the kept frame would often wait one frame more
        // (about 285 frames), the grid keeps one per interval.
        val frames = (0L until 3000).map { it * frame + (it * 3 % 7 - 3) * 1_000_000 }
        val kept = kept(FrameSelector(TimeLapse.frameIntervalNanos(10)), frames)
        assertTrue(kept.size in 299..301) // 100 s at 3 fps
    }

    @Test
    fun aLongGapRestartsInsteadOfBursting() {
        val selector = FrameSelector(TimeLapse.frameIntervalNanos(5))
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
        assertEquals(frames, kept(FrameSelector(TimeLapse.frameIntervalNanos(120)), frames))
    }

    @Test
    fun clipTimesAreEven30FpsInPresentationOrder() {
        // Decode order with a B-frame: 0, 3, 1, 2 in presentation ranks.
        val times = listOf(1_000_000L, 1_500_000L, 1_166_000L, 1_333_000L)
        assertEquals(listOf(0L, 100_000L, 33_333L, 66_666L), TimeLapse.clipTimesUs(times))
    }

    @Test
    fun clipDuration() {
        assertEquals(30_000L, TimeLapse.clipDurationMs(150_000, 5))
        assertEquals(30_000L, TimeLapse.clipDurationMs(3_600_000, 120))
        assertEquals(0L, TimeLapse.clipDurationMs(-1, 5))
    }

    @Test
    fun factorsAsSpecified() {
        assertEquals(listOf(5, 10, 30, 120), TimeLapse.FACTORS)
        assertTrue(TimeLapse.DEFAULT_FACTOR in TimeLapse.FACTORS)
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
