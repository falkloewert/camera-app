package de.falkloewert.cameraapp.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ModeBarTest {
    private val widths = listOf(64, 112, 80)

    @Test
    fun pillWidthIsContinuousWhenThePagerSwitchesTheNearestPage() {
        assertEquals(76f, modeLabelWidth(widths, 0, 0.25f), 0f)
        assertEquals(88f, modeLabelWidth(widths, 0, 0.5f), 0f)
        assertEquals(88f, modeLabelWidth(widths, 1, -0.5f), 0f)
        assertEquals(100f, modeLabelWidth(widths, 1, -0.25f), 0f)
        assertEquals(112f, modeLabelWidth(widths, 1, 0f), 0f)
        assertEquals(96f, modeLabelWidth(widths, 1, 0.5f), 0f)
    }

    @Test
    fun endsAndSingleModeKeepTheirOwnWidth() {
        assertEquals(64f, modeLabelWidth(widths, 0, -0.1f), 0f)
        assertEquals(80f, modeLabelWidth(widths, 2, 0.1f), 0f)
        assertEquals(64f, modeLabelWidth(listOf(64), 0, 0f), 0f)
    }

    @Test
    fun userSwipeSelectsImmediatelyOnReleaseWithoutWaitingForSettle() {
        val tracker = ModeBarSwipeTracker()
        // Dragging past midpoint does not fire while finger is still down.
        assertNull(tracker.onPagerState(isDragged = true, isScrolling = true, targetPage = 1, settledPage = 0, active = 0, canScroll = true))
        // Lifting the finger commits immediately via targetPage while snap animation is still running.
        assertEquals(1, tracker.onPagerState(isDragged = false, isScrolling = true, targetPage = 1, settledPage = 0, active = 0, canScroll = true))
        // Settling on page 1 does not double-fire.
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = false, targetPage = 1, settledPage = 1, active = 1, canScroll = true))
    }

    @Test
    fun quickFlingCommitsOnceTargetPageAdvances() {
        val tracker = ModeBarSwipeTracker()
        assertNull(tracker.onPagerState(isDragged = true, isScrolling = true, targetPage = 0, settledPage = 0, active = 0, canScroll = true))
        // Finger lifts before crossing midpoint; targetPage is still 0.
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = true, targetPage = 0, settledPage = 0, active = 0, canScroll = true))
        // Fling crosses midpoint: targetPage becomes 1 and fires immediately.
        assertEquals(1, tracker.onPagerState(isDragged = false, isScrolling = true, targetPage = 1, settledPage = 0, active = 0, canScroll = true))
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = false, targetPage = 1, settledPage = 1, active = 1, canScroll = true))
    }

    @Test
    fun cancelledDragClearsPendingStateAndDoesNotSelect() {
        val tracker = ModeBarSwipeTracker()
        assertNull(tracker.onPagerState(isDragged = true, isScrolling = true, targetPage = 0, settledPage = 0, active = 0, canScroll = true))
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = true, targetPage = 0, settledPage = 0, active = 0, canScroll = true))
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = false, targetPage = 0, settledPage = 0, active = 0, canScroll = true))
        assertFalse(tracker.userDragPending)
    }

    @Test
    fun externalActiveSyncNeverTriggersSelection() {
        val tracker = ModeBarSwipeTracker()
        tracker.onTapOrExternalSync()
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = true, targetPage = 2, settledPage = 0, active = 0, canScroll = true))
        assertNull(tracker.onPagerState(isDragged = false, isScrolling = false, targetPage = 2, settledPage = 2, active = 2, canScroll = true))
    }
}
