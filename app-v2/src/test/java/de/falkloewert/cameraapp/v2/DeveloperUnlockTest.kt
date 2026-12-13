package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.v2.DeveloperUnlock.Tap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperUnlockTest {

    @Test
    fun sevenTapsUnlockAndEveryTapFromTheFirstSaysHowManyAreLeft() {
        val unlock = DeveloperUnlock(unlocked = false)

        val taps = List(8) { unlock.tap() }

        assertEquals((6 downTo 1).map { Tap.Left(it) } + Tap.NowOn + Tap.AlreadyOn, taps)
    }

    @Test
    fun anUnlockedAreaOnlySaysSo() {
        assertEquals(Tap.AlreadyOn, DeveloperUnlock(unlocked = true).tap())
    }

    @Test
    fun theAgentControlCountsOnlyWhileUnlocked() {
        assertFalse(DeveloperSettings(unlocked = false, agentControl = true).agentControlOn)
        assertTrue(DeveloperSettings(unlocked = true, agentControl = true).agentControlOn)
    }
}
