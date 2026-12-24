package de.falkloewert.cameraapp.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderTransitionTest {

    @Test
    fun frameStaysVisibleUntilTheNewSessionStreams() {
        val transition = ViewfinderTransition()
        assertTrue(transition.begin(oldStreaming = true))
        assertEquals(ViewfinderTransition.Phase.WAITING, transition.phase)
        val cycle = transition.cycle
        assertTrue(transition.frameArrived(cycle))
        assertTrue(transition.hasFrame)
        // The old session stops (unbind), then the new one streams.
        transition.streamState(false)
        assertEquals(ViewfinderTransition.Phase.WAITING, transition.phase)
        assertTrue(transition.hasFrame)
        transition.streamState(true)
        assertEquals(ViewfinderTransition.Phase.STREAMING, transition.phase)
        assertTrue(transition.hasFrame)
    }

    @Test
    fun leavingDualDoesNotTakeTheOldStreamForTheNewSession() {
        val transition = ViewfinderTransition()
        assertTrue("nothing rebinds", transition.newSessionStreams(viewStreams = true, strict = true))
        transition.begin(oldStreaming = true)
        assertFalse("still the dual stream", transition.newSessionStreams(viewStreams = true, strict = true))
        transition.streamState(false)
        assertFalse(transition.newSessionStreams(viewStreams = false, strict = true))
        transition.streamState(true)
        assertTrue(transition.newSessionStreams(viewStreams = true, strict = true))
        transition.clear()
        assertTrue(transition.newSessionStreams(viewStreams = true, strict = true))
    }

    @Test
    fun repeatedSwitchesCaptureAgainAndShowTheFrameEveryTime() {
        val transition = ViewfinderTransition()
        repeat(5) { switch ->
            assertTrue("switch ${switch + 1} needs a capture", transition.begin(oldStreaming = true))
            val cycle = transition.cycle
            assertFalse("stale capture is dropped", transition.frameArrived(cycle - 1))
            assertTrue(transition.frameArrived(cycle))
            assertTrue(transition.hasFrame)
            transition.streamState(false)
            transition.streamState(true)
            assertTrue(transition.streaming)
            transition.clear()
            assertFalse(transition.hasFrame)
            assertEquals(ViewfinderTransition.Phase.IDLE, transition.phase)
        }
    }

    @Test
    fun oldSessionFramesDoNotRevealTheNewSession() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = true)
        val cycle = transition.cycle
        transition.frameArrived(cycle)
        // A frame still arriving from the old session before it closes must not end the wait.
        transition.streamState(true)
        assertEquals(ViewfinderTransition.Phase.WAITING, transition.phase)
        transition.streamState(false)
        transition.streamState(true)
        assertEquals(ViewfinderTransition.Phase.STREAMING, transition.phase)
    }

    @Test
    fun anOldSessionThatWasNotStreamingRevealsOnItsFirstStream() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = false)
        transition.frameArrived(transition.cycle)
        transition.streamState(true)
        assertEquals(ViewfinderTransition.Phase.STREAMING, transition.phase)
    }

    @Test
    fun aRebindDuringTheFadeKeepsTheHeldFrame() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = true)
        val first = transition.cycle
        assertTrue(transition.frameArrived(first))
        transition.streamState(false)
        transition.streamState(true)
        assertTrue(transition.streaming)

        // New switch before clear(): the picture on screen stays, no second capture.
        assertFalse(transition.begin(oldStreaming = true))
        val second = transition.cycle
        assertTrue(second > first)
        assertEquals(ViewfinderTransition.Phase.WAITING, transition.phase)
        assertTrue(transition.hasFrame)
        assertFalse(transition.frameArrived(second))
    }

    @Test
    fun lateCaptureOfASupersededRebindIsDropped() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = true)
        val first = transition.cycle
        assertTrue(transition.begin(oldStreaming = true))
        val second = transition.cycle
        assertFalse(transition.frameArrived(first))
        assertFalse(transition.hasFrame)
        assertTrue(transition.frameArrived(second))
    }

    @Test
    fun aCaptureThatFinishesAfterTheNewSessionStreamsIsDropped() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = true)
        val cycle = transition.cycle
        transition.streamState(false)
        transition.streamState(true)
        assertTrue(transition.streaming)
        assertFalse(transition.frameArrived(cycle))
        assertFalse(transition.hasFrame)
    }

    @Test
    fun clearDropsLateCapturesAndAllowsTheNextRebind() {
        val transition = ViewfinderTransition()
        transition.begin(oldStreaming = true)
        val cycle = transition.cycle
        transition.clear()
        assertFalse(transition.frameArrived(cycle))
        assertFalse(transition.hasFrame)
        assertTrue(transition.begin(oldStreaming = true))
        assertEquals(cycle + 1, transition.cycle)
        assertTrue(transition.frameArrived(transition.cycle))
    }

    @Test
    fun streamReportsOutsideARebindDoNothing() {
        val transition = ViewfinderTransition()
        transition.streamState(false)
        transition.streamState(true)
        assertEquals(ViewfinderTransition.Phase.IDLE, transition.phase)
        assertFalse(transition.streaming)
    }
}
