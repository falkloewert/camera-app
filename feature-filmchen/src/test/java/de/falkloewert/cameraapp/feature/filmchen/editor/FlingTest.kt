package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FlingTest {
    private var way = 0f
    private var ends = 0

    private fun TestScope.fling(limit: Float = Float.MAX_VALUE) = Fling(
        CoroutineScope(coroutineContext + object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(16)
                return onFrame(testScheduler.currentTime * 1_000_000)
            }
        }),
        exponentialDecay(),
        minVelocity = 1_000f,
        glide = { dx ->
            way = (way + dx).coerceAtMost(limit)
            way < limit
        },
        end = { ends++ },
    )

    @Test fun aSlowSwipeStopsWhereTheFingerLeaves() = runTest {
        fling().release(-900f)
        assertEquals(1, ends)
        advanceUntilIdle()
        assertEquals(0f, way)
        assertEquals(1, ends)
    }

    @Test fun aFastSwipeGlidesOnInItsDirectionAndEndsOnce() = runTest {
        fling().release(-3_000f)
        assertEquals(0, ends)
        advanceUntilIdle()
        assertTrue("$way", way < -500f)
        assertEquals(1, ends)
    }

    @Test fun aTouchStopsTheGlideAtOnceAndOnlyThatTouchCaughtIt() = runTest {
        val fling = fling()
        fling.release(3_000f)
        advanceTimeBy(100)
        fling.touch()
        val stopped = way
        assertTrue(stopped > 0f)
        assertTrue(fling.caught)
        advanceUntilIdle()
        assertEquals(stopped, way)
        assertEquals(1, ends)
        fling.touch()
        assertFalse(fling.caught)
        assertEquals(1, ends)
    }

    @Test fun theGlideEndsAtTheEndOfTheTimeline() = runTest {
        val fling = fling(limit = 100f)
        fling.release(3_000f)
        advanceTimeBy(200)
        assertEquals(100f, way)
        assertEquals(1, ends)
        fling.touch()
        assertFalse(fling.caught)
    }
}
