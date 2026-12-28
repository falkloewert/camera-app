package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tap and swipe sequences on the mode bar (#328), with an app that answers late, early or not at all. */
@OptIn(ExperimentalCoroutinesApi::class)
class ModeBarStateTest {
    private val ids = listOf("foto", "nacht", "astro", "pano")
    private val requests = mutableListOf<String>()

    /** What the app shows, [delayMs] after it accepted a request. */
    private inner class Bar(private val test: TestScope, private val delayMs: Long = 32, private val accepts: (String) -> Boolean = { true }) {
        var shown = "foto"
        var modes = ids
        private val clock = BroadcastFrameClock()

        /** The frame under way takes until then. */
        var busyUntil = 0L
        val state = ModeBarState(test.backgroundScope + clock)

        init {
            test.backgroundScope.launch {
                while (true) {
                    delay(maxOf(16, busyUntil - test.currentTime))
                    clock.sendFrame(test.currentTime * 1_000_000)
                }
            }
            update()
        }

        var locked = -1
        fun update(enabled: Boolean = true) = state.update(modes, shown, enabled, ::request, locked)

        private fun request(id: String) {
            requests += id
            if (!accepts(id)) return
            test.backgroundScope.launch {
                delay(delayMs)
                shown = id
                update()
            }
        }

        fun tap(id: String) = state.choose(ids.indexOf(id))

        /** A finger [x] px beside the middle; all labels are 58 px wide and 100 px apart in this test. */
        fun press(x: Float) = state.choose(modeLabelAt(modes.indices.map { it * 100f }, modes.map { 58 }, 42f, state.position, x))

        fun rests(id: String) {
            test.advanceTimeBy(2_000)
            assertEquals(id, shown)
            assertEquals(ids.indexOf(id).toFloat(), state.position, 0f)
        }
    }

    private fun bar(delayMs: Long = 32, accepts: (String) -> Boolean = { true }, body: TestScope.(Bar) -> Unit) = runTest { body(Bar(this, delayMs, accepts)) }

    @Test
    fun lockedLabelExplainsWithoutMovingAndDragsPassItBothWays() = bar(accepts = { it != "nacht" }) { bar ->
        bar.locked = 1
        bar.update()
        bar.tap("nacht")
        advanceTimeBy(120)
        assertEquals(0f, bar.state.position, 0f)
        for (direction in listOf(1, -1)) {
            bar.state.dragStarted()
            bar.state.dragBy(0.7f * direction)
            bar.state.dragStopped(direction)
            bar.rests(if (direction > 0) "astro" else "foto")
        }
        assertEquals(listOf("nacht", "astro", "foto"), requests)
    }

    @Test
    fun restComesAfterTheLastGlide() = bar { bar ->
        bar.tap("nacht")
        var rested = false
        backgroundScope.launch { bar.state.awaitRest(); rested = true }
        advanceTimeBy(200)
        bar.tap("astro")
        advanceTimeBy(250)
        assertTrue(!rested)
        advanceTimeBy(500)
        assertTrue(rested)
        assertEquals(2f, bar.state.position, 0f)
    }

    /** The first tap after the start took one long frame on the Pixel, and the strip leapt to 85 % of its way (#374). */
    @Test
    fun aLongFrameHoldsTheGlideUpInsteadOfSkippingIt() = bar { bar ->
        bar.tap("nacht")
        advanceTimeBy(20)
        bar.busyUntil = currentTime + 200
        advanceTimeBy(205)
        assertTrue("${bar.state.position}", bar.state.position in 0.01f..0.3f)
        bar.rests("nacht")
    }

    @Test
    fun aTapMovesThePillBeforeTheAppAnswers() = bar(delayMs = 250) { bar ->
        bar.tap("nacht")
        assertEquals(listOf("nacht"), requests)
        advanceTimeBy(100)
        assertEquals("foto", bar.shown)
        assertTrue(bar.state.position > 0f)
        bar.rests("nacht")
    }

    /** Falk's double tap on Nacht went back to Foto. While Nacht is still under the finger, the second tap is for it too. */
    @Test
    fun aQuickDoubleTapStaysOnTheTappedMode() = bar(delayMs = 200) { bar ->
        bar.press(100f)
        advanceTimeBy(50)
        bar.press(100f)
        bar.rests("nacht")
        assertEquals(listOf("nacht"), requests)
    }

    /** Falk 2026-12-24: tapping on and on at one place goes on mode by mode, no tap is swallowed. */
    @Test
    fun tappingOnAtOnePlaceGoesOnModeByMode() {
        for (gap in listOf(130L, 200L, 300L)) bar(delayMs = 200) { bar ->
            requests.clear()
            repeat(3) {
                bar.press(100f)
                advanceTimeBy(gap)
            }
            bar.rests("pano")
            assertEquals(listOf("nacht", "astro", "pano"), requests)
        }
    }

    /** The finger aims at the place where the last label stood before the strip moved on. */
    @Test
    fun aTapAtTheOldPlaceOfTheOutermostModeCounts() {
        for (gap in listOf(50L, 130L, 250L, 400L)) bar { bar ->
            bar.modes = ids.dropLast(1)
            bar.update()
            requests.clear()
            bar.press(100f)
            advanceTimeBy(gap)
            bar.press(200f)
            bar.rests("astro")
            assertEquals(listOf("nacht", "astro"), requests)
        }
    }

    @Test
    fun aFastSequenceEndsAtTheLastModeWithoutGoingBackInBetween() {
        for (delay in listOf(0L, 16L, 90L, 280L)) for (gap in listOf(30L, 110L, 250L, 340L)) bar(delay) { bar ->
            requests.clear()
            bar.tap("nacht")
            advanceTimeBy(gap)
            bar.tap("astro")
            advanceTimeBy(gap)
            bar.tap("foto")
            var last = bar.state.position
            // The late answers for Nacht and Astro must not pull the pill off its way to Foto.
            repeat(60) {
                advanceTimeBy(16)
                assertTrue("$delay/$gap", bar.state.position <= last)
                last = bar.state.position
            }
            bar.rests("foto")
            assertEquals(listOf("nacht", "astro", "foto"), requests)
        }
    }

    /** The old mode is still on screen when the finger comes back to it. */
    @Test
    fun backToTheOldModeBeforeTheAppAnsweredIsARequestToo() = bar(delayMs = 200) { bar ->
        bar.tap("nacht")
        advanceTimeBy(50)
        bar.tap("foto")
        assertEquals(listOf("nacht", "foto"), requests)
        bar.rests("foto")
    }

    @Test
    fun aRefusedChoiceGoesBackToTheModeOfTheApp() = bar(accepts = { it != "astro" }) { bar ->
        bar.tap("astro")
        advanceTimeBy(200)
        assertTrue(bar.state.position > 0f)
        bar.rests("foto")
        assertEquals(listOf("astro"), requests)
    }

    @Test
    fun aSwipeSelectsOnceItHasSettled() = bar { bar ->
        bar.state.dragStarted()
        bar.state.dragBy(1.6f)
        bar.state.dragStopped(0)
        advanceTimeBy(100)
        assertTrue(requests.isEmpty())
        bar.rests("astro")
        assertEquals(listOf("astro"), requests)
    }

    @Test
    fun aQuickReleaseGoesOnInItsDirection() = bar { bar ->
        bar.state.dragStarted()
        bar.state.dragBy(1.2f)
        bar.state.dragStopped(1)
        bar.rests("astro")
        bar.state.dragStarted()
        bar.state.dragBy(-0.2f)
        bar.state.dragStopped(-1)
        bar.rests("nacht")
    }

    @Test
    fun aTapDuringTheGlideOfASwipeWins() = bar { bar ->
        bar.state.dragStarted()
        bar.state.dragBy(2.7f)
        bar.state.dragStopped(0)
        advanceTimeBy(50)
        bar.tap("foto")
        bar.rests("foto")
    }

    @Test
    fun aSwipeDuringTheGlideOfATapWins() = bar { bar ->
        bar.tap("nacht")
        advanceTimeBy(100)
        bar.state.dragStarted()
        bar.state.dragBy(3f)
        bar.state.dragStopped(0)
        bar.rests("pano")
        assertEquals(listOf("nacht", "pano"), requests)
    }

    @Test
    fun aDragThatEndsWhereItBeganSelectsNothing() = bar { bar ->
        bar.state.dragStarted()
        bar.state.dragBy(0.3f)
        bar.state.dragStopped(0)
        bar.rests("foto")
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aChangeOfTheAppMovesThePillWithoutSelecting() = bar { bar ->
        bar.shown = "astro"
        bar.update()
        bar.rests("astro")
        // Another world or lens: a new strip, there at once.
        bar.modes = listOf("astro", "pano")
        bar.update()
        assertEquals(0f, bar.state.position, 0f)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aLockedBarTakesNothingAndReturnsFromADrag() = bar { bar ->
        bar.state.dragStarted()
        bar.state.dragBy(1f)
        bar.update(enabled = false)
        bar.state.dragStopped(0)
        bar.tap("astro")
        bar.rests("foto")
        assertTrue(requests.isEmpty())
    }
}
