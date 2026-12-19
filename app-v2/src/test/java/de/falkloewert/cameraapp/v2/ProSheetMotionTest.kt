package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.gestures.snapTo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProSheetMotionTest {
    @Test
    fun pullFromDockFollowsFingerAndCanBeReversedBeforeRelease() = runTest {
        val sheet = ProSheetMotion(450f, this)
        assertFalse(sheet.visible)
        sheet.position.dispatchRawDelta(-90f)
        assertTrue(sheet.visible)
        assertEquals(360f, sheet.position.requireOffset(), 0f)
        sheet.position.dispatchRawDelta(40f)
        assertEquals(400f, sheet.position.requireOffset(), 0f)
        sheet.position.dispatchRawDelta(200f)
        assertEquals(450f, sheet.position.requireOffset(), 0f)
        assertFalse(sheet.visible)
    }

    @Test
    fun pullingDownDoesNotDiscardTheSessionUntilTheSheetSettlesClosed() = runTest {
        val sheet = ProSheetMotion(500f, this)
        sheet.position.snapTo(true)
        sheet.position.dispatchRawDelta(300f)
        assertEquals(300f, sheet.position.requireOffset(), 0f)
        assertTrue(sheet.visible)
        sheet.position.dispatchRawDelta(-400f)
        assertEquals(0f, sheet.position.requireOffset(), 0f)
        assertTrue(sheet.visible)
        sheet.position.snapTo(false)
        assertFalse(sheet.visible)
    }

    @Test
    fun heldSheetStaysOnTheFingerPastTheThresholdAndAtTheBottom() = runTest {
        val sheet = ProSheetMotion(500f, this)
        sheet.position.snapTo(true)
        sheet.dragStarted()
        sheet.position.dispatchRawDelta(350f)
        assertEquals(350f, sheet.position.requireOffset(), 0f)
        assertTrue(sheet.visible)
        sheet.position.dispatchRawDelta(300f)
        assertEquals(500f, sheet.position.requireOffset(), 0f)
        assertTrue(sheet.visible)
        sheet.position.dispatchRawDelta(-200f)
        assertEquals(300f, sheet.position.requireOffset(), 0f)
        assertTrue(sheet.visible)
        sheet.position.snapTo(false)
        sheet.dragEnded()
        assertFalse(sheet.visible)
    }
}
