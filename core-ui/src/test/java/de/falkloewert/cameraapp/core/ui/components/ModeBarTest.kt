package de.falkloewert.cameraapp.core.ui.components

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeBarTest {
    @Test
    fun labelsKeepTheSameGapWhateverTheirLength() {
        val widths = listOf(34, 44, 76, 40)
        val centers = modeLabelCenters(widths, 42f)
        for (i in 1..3) assertEquals(42f, centers[i] - centers[i - 1] - (widths[i] + widths[i - 1]) / 2f, 0.001f)
        for (i in 0..3) assertEquals(0f, modeLabelPosition(centers, i, i, 0f), 0f)
        // No jump where the pager switches to the next page.
        assertEquals(modeLabelPosition(centers, 3, 1, 0.5f), modeLabelPosition(centers, 3, 2, -0.5f), 0.001f)
    }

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
    fun aLongLastLabelDoesNotSpreadTheShortModesOrBreakTheSnap() {
        val widths = listOf(34, 45, 39, 160)
        val centers = modeLabelCenters(widths, 42f)
        // The short modes sit exactly where they would without the long one (#135).
        assertEquals(modeLabelCenters(widths.dropLast(1), 42f), centers.dropLast(1))
        for (i in widths.indices) assertEquals(0f, modeLabelPosition(centers, i, i, 0f), 0f)
        assertEquals(modeLabelPosition(centers, 3, 2, 0.5f), modeLabelPosition(centers, 3, 3, -0.5f), 0.001f)
    }

    private var active = 1
    private val requests = mutableListOf<Int>()
    private val animations = mutableListOf<Int>()
    private val selection = ModeBarSelection({ active }) { requests += it }

    private suspend fun sync() {
        selection.syncToActive { animations += it }
    }

    private suspend fun pager(page: Int?, enabled: Boolean = true, update: () -> Unit = {}) {
        var rejected = false
        selection.onPagerState(page, enabled, update) { rejected = true }
        if (rejected) sync()
    }

    @Test
    fun acceptedTapSelectsImmediatelyAndOnlyConfirmationMovesThePager() = runBlocking {
        selection.onTap(2)
        assertEquals(listOf(2), requests)
        assertTrue(animations.isEmpty())

        active = 2
        sync()
        pager(2)
        selection.onTap(2)
        assertEquals(listOf(2), animations)
        assertEquals(listOf(2), requests)
    }

    @Test
    fun rejectedTapLeavesThePagerOnTheActiveMode() = runBlocking {
        selection.onTap(0)
        pager(active)
        assertEquals(listOf(0), requests)
        assertTrue(animations.isEmpty())
    }

    @Test
    fun swipeSelectsOnceAfterSettlingAndAllowsTimeForConfirmation() = runBlocking {
        pager(null)
        assertTrue(requests.isEmpty())
        pager(2) {
            assertEquals(listOf(2), requests)
            active = 2
        }
        pager(2)
        assertEquals(listOf(2), requests)
        assertTrue(animations.isEmpty())
    }

    @Test
    fun reversalDuringFlingSelectsOnlyTheFinalPage() = runBlocking {
        pager(null) // Drag toward 2.
        pager(null) // Reverse toward 0 before settling.
        assertTrue(requests.isEmpty())
        pager(0) { active = 0 }
        assertEquals(listOf(0), requests)
    }

    @Test
    fun cancelledDragDoesNothing() = runBlocking {
        pager(null)
        pager(1)
        assertTrue(requests.isEmpty())
        assertTrue(animations.isEmpty())
    }

    @Test
    fun talkBackPageLeftAndPageRightNeedNoDrag() = runBlocking {
        pager(0) { active = 0 }
        pager(1) { active = 1 }
        assertEquals(listOf(0, 1), requests)
        assertTrue(animations.isEmpty())
    }

    @Test
    fun rejectedSwipeReturnsToActiveWithoutSelectingAgain() = runBlocking {
        pager(2)
        assertEquals(listOf(1), animations)
        pager(null)
        pager(1)
        assertEquals(listOf(2), requests)
    }

    @Test
    fun disabledPagerReturnsToActiveWithoutSelecting() = runBlocking {
        pager(0, enabled = false)
        assertEquals(listOf(1), animations)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun externalSyncIgnoresOldPageAndReleasesGuardForNextSwipe() = runBlocking {
        active = 2
        selection.syncToActive { target ->
            assertEquals(2, target)
            pager(1)
            pager(null)
            pager(2)
        }
        pager(2)
        assertTrue(requests.isEmpty())
        assertTrue(animations.isEmpty())
        pager(1) { active = 1 }
        assertEquals(listOf(1), requests)
    }
}
