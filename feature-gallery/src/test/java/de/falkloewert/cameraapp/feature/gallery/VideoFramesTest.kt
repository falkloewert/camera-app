package de.falkloewert.cameraapp.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFramesTest {
    @Test
    fun sliderHitsTheSameFileTimeFromEitherDirectionAndClampsAtBothEnds() {
        // 1080 px emulator, track spans x=152..928. Include the two end points of the device drags.
        val points = listOf(0, 152, 475, 540, 895, 928, 1080, 895, 540, 475, 152)
        assertEquals(
            listOf(0L, 0L, 4995L, 6000L, 11490L, 12000L, 12000L, 11490L, 6000L, 4995L, 0L),
            points.map { sliderTimeMs(it - 147f, 786, 5f, 12_000L) },
        )
        assertEquals(0L, sliderTimeMs(1f, 0, 5f, 12_000L))
    }

    @Test
    fun fixedStripSamplesTheWholeFileAtCellCenters() {
        assertEquals(listOf(125_000L, 375_000L, 625_000L, 875_000L), previewTimesUs(1000L, 4))
        assertEquals(listOf(500L), previewTimesUs(1L, 1))
        assertTrue(previewTimesUs(0L, 4).isEmpty())
        assertTrue(previewTimesUs(1000L, 0).isEmpty())
        val longClip = previewTimesUs(7_200_000L, 16)
        assertEquals(225_000_000L, longClip.first())
        assertEquals(6_975_000_000L, longClip.last())
    }

    @Test
    fun sortsUnsortedBFramesAndStepsThroughVariableFrameRateExactly() {
        // Variable frame intervals: 0, 33, 80, 113, 160 ms (given out of order like B-frames in decode order).
        val index = VideoFrameIndex.fromSampleTimesUs(
            longArrayOf(0L, 80_000L, 33_333L, 160_000L, 113_333L),
            durationMs = 200L,
        )
        assertNotNull(index)
        index!!
        assertEquals(5, index.count)
        assertEquals(0L, index.frameAt(0))
        assertEquals(33L, index.frameAt(1))
        assertEquals(80L, index.frameAt(2))
        assertEquals(113L, index.frameAt(3))
        assertEquals(160L, index.frameAt(4))

        var t = 0L
        val forward = mutableListOf(t)
        while (index.canStep(t, 1, afterPlayback = false)) {
            t = index.step(t, 1, afterPlayback = false)
            forward += t
        }
        assertEquals(listOf(0L, 33L, 80L, 113L, 160L), forward)
        assertFalse(index.canStep(160L, 1, afterPlayback = false))

        val backward = mutableListOf(t)
        while (index.canStep(t, -1, afterPlayback = false)) {
            t = index.step(t, -1, afterPlayback = false)
            backward += t
        }
        assertEquals(listOf(160L, 113L, 80L, 33L, 0L), backward)
        assertFalse(index.canStep(0L, -1, afterPlayback = false))
    }

    @Test
    fun pauseDuringPlaybackFloorsWhileSeekCeils() {
        val index = VideoFrameIndex.fromSampleTimesUs(
            longArrayOf(0L, 33_333L, 66_667L, 100_000L, 133_333L),
            durationMs = 166L,
        )!!
        // At 50 ms (between frame 1 at 33 ms and frame 2 at 66 ms):
        // After playback pause, frame 1 is on screen => next is frame 2 (66), back is frame 0 (0).
        assertEquals(66L, index.step(50L, 1, afterPlayback = true))
        assertEquals(0L, index.step(50L, -1, afterPlayback = true))

        // After exact seek to 50 ms, frame 2 (66) is on screen => next is frame 3 (100), back is frame 1 (33).
        assertEquals(100L, index.step(50L, 1, afterPlayback = false))
        assertEquals(33L, index.step(50L, -1, afterPlayback = false))
    }

    @Test
    fun atVideoEndFirstBackStepLeavesLastFrameAndForwardIsDisabled() {
        val index = VideoFrameIndex.fromSampleTimesUs(
            longArrayOf(0L, 33_333L, 66_667L, 100_000L),
            durationMs = 133L,
        )!!
        // Player stopped at durationMs (133 ms), still showing last frame (100 ms).
        assertFalse(index.canStep(133L, 1, afterPlayback = true))
        assertTrue(index.canStep(133L, -1, afterPlayback = true))
        assertEquals(66L, index.step(133L, -1, afterPlayback = true))

        // Stepping to last frame (100 ms) disables forward without jumping to durationMs (133 ms).
        assertEquals(100L, index.step(66L, 1, afterPlayback = false))
        assertFalse(index.canStep(100L, 1, afterPlayback = false))
    }

    @Test
    fun rejectsUnalignedOrTooShortSampleTimelines() {
        assertNull(VideoFrameIndex.fromSampleTimesUs(longArrayOf(0L), durationMs = 100L))
        // Raw samples span 20 s while reported duration is 5 s (e.g. trimmed edit list): fall back to uniform.
        assertNull(VideoFrameIndex.fromSampleTimesUs(longArrayOf(0L, 10_000_000L, 20_000_000L), durationMs = 5_000L))
        // Starts more than 1 s late.
        assertNull(VideoFrameIndex.fromSampleTimesUs(longArrayOf(2_000_000L, 2_033_333L), durationMs = 5_000L))
    }

    @Test
    fun uniformFallbackStepsCleanlyAt30And60FpsWithoutDrift() {
        for (fps in listOf(30f, 60f)) {
            val index = VideoFrameIndex.uniform(durationMs = 5_000L, fps = fps)
            var t = 0L
            for (i in 1..100) {
                t = index.step(t, 1, afterPlayback = false)
                assertEquals("$fps fps step $i", index.frameAt(i), t)
            }
            for (i in 99 downTo 0) {
                t = index.step(t, -1, afterPlayback = false)
                assertEquals("$fps fps back $i", index.frameAt(i), t)
            }
            // At playback pause midway in frame 1, next is frame 2 and back is frame 0.
            val midFrame1 = (index.frameAt(1) + index.frameAt(2)) / 2
            assertEquals(index.frameAt(2), index.step(midFrame1, 1, afterPlayback = true))
            assertEquals(index.frameAt(0), index.step(midFrame1, -1, afterPlayback = true))
            // At durationMs (past last frame), forward is disabled and first back lands on second-to-last frame.
            assertFalse(index.canStep(5_000L, 1, afterPlayback = true))
            assertEquals(index.frameAt(index.lastIndex - 1), index.step(5_000L, -1, afterPlayback = true))
        }
    }
}
