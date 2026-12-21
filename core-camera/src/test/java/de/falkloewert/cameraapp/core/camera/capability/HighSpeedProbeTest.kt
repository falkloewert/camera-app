package de.falkloewert.cameraapp.core.camera.capability

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class HighSpeedProbeTest {

    private class CountingDispatcher : CoroutineDispatcher() {
        var dispatches = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches++
            block.run()
        }
    }

    @Test
    fun emptyQualitiesSkipsProbeDispatcherCompletely() = runBlocking {
        val main = CountingDispatcher()
        val profiles = probeHighSpeedProfiles(emptyList(), main) { error("should not probe") }
        assertTrue(profiles.isEmpty())
        assertEquals(0, main.dispatches)
    }

    @Test
    fun probesEachQualityInItsOwnMainDispatchAndSortsRanges() = runBlocking {
        val main = CountingDispatcher()
        val profiles = probeHighSpeedProfiles(listOf(VideoQuality.HD, VideoQuality.FHD), main) { quality ->
            when (quality) {
                VideoQuality.HD -> listOf(FpsRange(240, 240), FpsRange(30, 120), FpsRange(120, 120))
                VideoQuality.FHD -> listOf(FpsRange(30, 240), FpsRange(120, 120))
                else -> emptyList()
            }
        }
        assertEquals(2, main.dispatches)
        assertEquals(
            listOf(
                HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(30, 120), FpsRange(120, 120), FpsRange(240, 240))),
                HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(120, 120), FpsRange(30, 240))),
            ),
            profiles,
        )
    }

    @Test
    fun perQualityFailureFallsBackToEmptyRangesWithoutAffectingOtherQualities() = runBlocking {
        val main = CountingDispatcher()
        val profiles = probeHighSpeedProfiles(listOf(VideoQuality.FHD, VideoQuality.HD), main) { quality ->
            if (quality == VideoQuality.FHD) throw IllegalStateException("unsupported combination")
            listOf(FpsRange(120, 120))
        }
        assertEquals(2, main.dispatches)
        assertEquals(
            listOf(
                HighSpeedProfile(VideoQuality.FHD, emptyList()),
                HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(120, 120))),
            ),
            profiles,
        )
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsRethrownInsteadOfSwallowed() {
        runBlocking {
            val main = CountingDispatcher()
            probeHighSpeedProfiles(listOf(VideoQuality.FHD), main) {
                throw CancellationException("cancelled")
            }
        }
    }
}
