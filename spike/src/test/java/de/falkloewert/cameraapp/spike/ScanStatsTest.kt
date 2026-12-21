package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.scan.Sample
import de.falkloewert.cameraapp.spike.scan.ScanStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanStatsTest {
    private val sample = Sample(
        10, 640, 480, intArrayOf(640, 480), floatArrayOf(520f, 520f), floatArrayOf(320f, 240f),
        floatArrayOf(0.1f, 0f, -0.5f), floatArrayOf(0f, 0f, 0f, 1f),
    )

    @Test fun comparesCpuImageToAndroidCameraClockAndDeduplicatesByArFrame() {
        val stats = ScanStats()
        stats.record(16_000_000, true, 10) { sample }
        stats.record(16_000_000, true, 11) { error("duplicate AR frame") }
        stats.record(49_000_000, true, 33_000_000) { sample.copy(timestamp = 16_000_000) }
        stats.record(82_000_000, true, 0) { sample.copy(timestamp = 0) }
        assertEquals(1, stats.matched)
        assertEquals(1, stats.repeats)
        assertEquals(2, stats.mismatch)
    }

    @Test fun sameFrameWithMeasuredClockOffsetIsUsableButStaleAndFarImagesAreRejected() {
        val stats = ScanStats()
        val sensor = 1_000_000_000L
        val ar = sensor + 16_093_621
        val image = sensor + 15_189_186
        stats.record(ar, true, sensor) { sample.copy(timestamp = image) }
        stats.record(ar + 1, true, sensor) { sample.copy(timestamp = image) }
        stats.record(ar + 33_000_000, true, sensor + 33_000_000) { sample.copy(timestamp = ar + 38_000_001) }
        stats.record(ar + 66_000_000, true, sensor + 66_000_000) { sample.copy(timestamp = ar + 61_000_000) }
        assertEquals(2, stats.matched)
        assertEquals(2, stats.mismatch)
    }

    @Test fun startupAndRepeatedFramesDoNotAcquireImagesOrCountAsTrackingLoss() {
        val stats = ScanStats()
        stats.record(0, true) { error("startup") }
        stats.record(10, true) { sample }
        stats.record(10, false) { error("duplicate") }
        stats.record(9, true) { error("out of order") }
        assertEquals(1, stats.matched)
        assertEquals(2, stats.repeats)
        assertEquals(0, stats.losses)
        assertTrue(stats.report().contains("10 / 0 / -50"))
    }

    @Test fun onlyTransitionsOutOfTrackingCountAsLoss() {
        val stats = ScanStats()
        listOf(false, true, false, false, true, false).forEachIndexed { index, tracked ->
            val t = 10L + index
            stats.record(t, tracked) {
                check(tracked)
                sample.copy(timestamp = t)
            }
        }
        assertEquals(2, stats.losses)
        assertEquals(4, stats.untracked)
        assertEquals(2, stats.matched)
        assertTrue(stats.report().contains("2 / 6"))
    }

    @Test fun separatesMissingAndMisalignedImagesFromBadCalibrationOrPose() {
        val stats = ScanStats()
        stats.record(1, true) { null }
        stats.record(2, true) { sample.copy(timestamp = 33_000_002) }
        val invalid = listOf(
            sample.copy(width = 480),
            sample.copy(focal = floatArrayOf(0f, 500f)),
            sample.copy(center = floatArrayOf(Float.NaN, 240f)),
            sample.copy(position = floatArrayOf(1f, 0f, Float.POSITIVE_INFINITY)),
            sample.copy(rotation = FloatArray(4)),
        )
        invalid.forEachIndexed { index, bad ->
            val t = index + 3L
            stats.record(t, true) { bad.copy(timestamp = t) }
        }
        assertEquals(0, stats.matched)
        assertEquals(1, stats.missing)
        assertEquals(1, stats.mismatch)
        assertEquals(invalid.size, stats.invalid)
    }
}
