package de.falkloewert.cameraapp.core.camera

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

class LatestCallTest {
    // Unconfined: a call runs as soon as it is submitted, and those submitted from within it wait.
    private val calls = LatestCall(CoroutineScope(Dispatchers.Unconfined), EmptyCoroutineContext)
    private val done = mutableListOf<Int>()

    @Test
    fun onlyTheNewestWaitingCallRuns() {
        calls.submit {
            (2..4).forEach { n -> calls.submit { done += n } }
            done += 1
        }
        assertEquals(listOf(1, 4), done)
    }

    @Test
    fun aDroppedCallNeverRuns() {
        calls.submit {
            calls.submit { done += 2 }
            calls.drop()
            done += 1
        }
        assertEquals(listOf(1), done)
    }
}
