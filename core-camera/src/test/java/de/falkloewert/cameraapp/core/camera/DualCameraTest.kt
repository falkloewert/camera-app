package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualCameraTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true)

    private fun bound(mode: CaptureMode = CaptureMode.PHOTO, dual: Boolean = false, recording: Boolean = false) = CameraUiState(
        binding = BindingStatus.BOUND,
        mode = mode,
        dual = dual,
        zoomRange = ZoomRange(0.5f, 30f),
        isRecording = recording,
    )

    private fun reduce(state: CameraUiState, action: CameraAction, capabilities: CameraCapabilities = caps) =
        CameraStateReducer.reduce(state, action, capabilities)

    @Test
    fun onlyRapidSwitchesWaitForTheBubbleBeforeClosing() {
        assertEquals(500L, dualWarmupRemaining(0))
        assertEquals(260L, dualWarmupRemaining(240))
        assertEquals(0L, dualWarmupRemaining(500))
        assertEquals(0L, dualWarmupRemaining(10_000))
    }

    @Test
    fun dualCanStartLateAndGetsAFreshDeadlineAfterBackgrounding() {
        val gate = DualPreviewStart()
        assertEquals(DualPreviewStart.Status.WAIT, gate.check(0, true, false))
        assertEquals(DualPreviewStart.Status.WAIT, gate.check(1_501, true, false))
        assertEquals(DualPreviewStart.Status.WAIT, gate.check(2_000, false, true))
        assertEquals(DualPreviewStart.Status.WAIT, gate.check(20_000, true, false))
        assertEquals(DualPreviewStart.Status.WAIT, gate.check(23_999, true, false))
        assertEquals(DualPreviewStart.Status.TIMEOUT, gate.check(24_000, true, false))
        assertEquals(DualPreviewStart.Status.READY, gate.check(24_000, true, true))
    }

    @Test
    fun stalledDualReturnsToTheSameSingleModeOnlyWhileStarting() {
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            val starting = reduce(bound(mode), CameraAction.SetDual(true)).state
            val fallback = CameraStateReducer.reduce(starting, CameraEvent.DualStartTimedOut)
            assertFalse(fallback.dual)
            assertEquals(mode, fallback.mode)
            assertEquals(BindingStatus.BINDING, fallback.binding)
            assertEquals(CameraErrorCode.DUAL_TIMEOUT, fallback.lastRejection?.code)
            assertEquals(starting.rejectionSeq + 1, fallback.rejectionSeq)
            for (other in listOf(fallback, bound(mode, true), bound(mode, true, true), starting.copy(binding = BindingStatus.UNBOUND))) {
                assertEquals(other, CameraStateReducer.reduce(other, CameraEvent.DualStartTimedOut))
            }
        }
    }

    @Test
    fun dualNeedsADeviceThatRunsBackAndFrontTogether() {
        val r = reduce(bound(), CameraAction.SetDual(true), FakeCameraEngine.DEFAULT_CAPABILITIES)
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, r.state.lastRejection?.code)
        val unscanned = reduce(bound(), CameraAction.SetDual(true), caps.copy(isScanned = false))
        assertEquals(CameraErrorCode.NOT_READY, unscanned.state.lastRejection?.code)
    }

    @Test
    fun dualRebindsAndKeepsPhotoOrVideo() {
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            val r = reduce(bound(mode), CameraAction.SetDual(true))
            assertTrue(r.accepted)
            assertTrue(r.state.dual)
            assertEquals(mode, r.state.mode)
            assertEquals(BindingStatus.BINDING, r.state.binding)
        }
        val off = reduce(bound(dual = true), CameraAction.SetDual(false))
        assertTrue(off.accepted)
        assertFalse(off.state.dual)
        assertFalse(reduce(bound(dual = true), CameraAction.SetDual(true)).accepted)
    }

    @Test
    fun dualFromSlowMotionOrTimeLapseIsVideoAndThoseModesEndIt() {
        for (mode in listOf(CaptureMode.SLOW_MOTION, CaptureMode.TIME_LAPSE)) {
            assertEquals(CaptureMode.VIDEO, reduce(bound(mode), CameraAction.SetDual(true)).state.mode)
            assertFalse(reduce(bound(CaptureMode.VIDEO, dual = true), CameraAction.SelectMode(mode)).state.dual)
        }
        // The Foto/Video switch keeps the dual camera.
        assertTrue(reduce(bound(CaptureMode.VIDEO, dual = true), CameraAction.SelectMode(CaptureMode.PHOTO)).state.dual)
    }

    @Test
    fun noDualChangeWhileRecordingButTheBubbleMoves() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(CameraErrorCode.NOT_READY, reduce(recording, CameraAction.SetDual(false)).state.lastRejection?.code)
        val moved = reduce(recording, CameraAction.SetBubbleCorner(BubbleCorner.BOTTOM_LEFT))
        assertTrue(moved.accepted)
        assertEquals(BubbleCorner.BOTTOM_LEFT, moved.state.bubbleCorner)
        assertEquals(BindingStatus.BOUND, moved.state.binding)
        assertFalse(reduce(moved.state, CameraAction.SetBubbleCorner(BubbleCorner.BOTTOM_LEFT)).accepted)
        assertEquals(
            CameraErrorCode.NOT_READY,
            reduce(bound(recording = true), CameraAction.SetDual(true)).state.lastRejection?.code,
        )
    }

    /** Recording or not, the running pair only changes its composition; the ranges of the frame camera follow (#302). */
    @Test
    fun aSwapOfTheBoundPairNeverRebinds() {
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            for (recording in listOf(false, true)) {
                val before = bound(mode, dual = true, recording = recording).copy(zoomRatio = 3f, exposureEv = 1f)
                val swapped = reduce(before, CameraAction.SelectLens(LensFacing.FRONT))
                assertTrue(swapped.accepted)
                assertEquals(LensFacing.FRONT, swapped.state.lens)
                assertEquals(BindingStatus.BOUND, swapped.state.binding)
                assertEquals(1f, swapped.state.zoomRatio, 0f)
                val exposure = ExposureRange(-4, 4, 0.5f)
                val offered = CameraStateReducer.reduce(swapped.state, CameraEvent.DualSwapped(ZoomRange(0.9f, 8f), exposure))
                assertEquals(ZoomRange(0.9f, 8f), offered.zoomRange)
                assertEquals(exposure, offered.exposureRange)
                assertEquals(1f, offered.exposureEv, 0f)
                assertTrue(reduce(offered, CameraAction.SetExposure(3)).accepted)
                assertTrue(reduce(offered, CameraAction.FocusAt(meteringPoint())).accepted)
                assertEquals(8f, reduce(offered, CameraAction.SetZoom(20f)).state.zoomRatio, 0f)
            }
        }
    }

    @Test
    fun theEndOfASwappedClipKeepsTheBinding() {
        val swapped = bound(CaptureMode.VIDEO, dual = true, recording = true).copy(lens = LensFacing.FRONT)
        val ended = CameraStateReducer.reduce(swapped, CameraEvent.Finished(CameraResult.Saved("v", CaptureMode.VIDEO)))
        assertEquals(BindingStatus.BOUND, ended.binding)
        // Stopping: the clip is being closed, no swap any more.
        assertFalse(reduce(swapped.copy(isStopping = true), CameraAction.SelectLens(LensFacing.BACK)).accepted)
    }

    /** A dead pair is no pair to swap: the tap rebinds, as the way out. */
    @Test
    fun aSwapOfAnUnavailablePairRebinds() {
        val dead = bound(dual = true).copy(binding = BindingStatus.UNAVAILABLE)
        assertEquals(BindingStatus.BINDING, reduce(dead, CameraAction.SelectLens(LensFacing.FRONT)).state.binding)
    }

    @Test
    fun theDualTorchLightsWhereverTheBackCameraIs() {
        val lit = bound(CaptureMode.VIDEO, dual = true).copy(torch = true)
        assertTrue(CameraStateReducer.torchActive(lit, caps))
        assertTrue(CameraStateReducer.torchActive(lit.copy(lens = LensFacing.FRONT), caps))
    }

    /** The buttons answer at once, the engine lets the running bind finish and follows the last wish (#185, #283). */
    @Test
    fun tapsWhileTheDualCameraBindsChangeTheWishAtOnce() {
        val binding = bound(dual = true).copy(binding = BindingStatus.BINDING)
        for (action in listOf(
            CameraAction.SelectLens(LensFacing.FRONT),
            CameraAction.SelectMode(CaptureMode.VIDEO),
            CameraAction.SetDual(false),
            CameraAction.SetNightMode(true),
        )) {
            val r = reduce(binding, action)
            assertTrue("$action", r.accepted)
            assertEquals("$action", BindingStatus.BINDING, r.state.binding)
        }
        assertEquals(LensFacing.FRONT, reduce(binding, CameraAction.SelectLens(LensFacing.FRONT)).state.lens)
    }

    @Test
    fun rapidDualTapsFlipEveryTimeAndTheLastOneCounts() {
        var state = bound()
        repeat(5) { tap ->
            val r = reduce(state, CameraAction.SetDual(!state.dual))
            assertTrue(r.accepted)
            assertEquals(tap % 2 == 0, r.state.dual)
            assertEquals(BindingStatus.BINDING, r.state.binding)
            state = r.state
        }
        assertTrue(state.dual)
        // A start that timed out after the user already left dual changes nothing.
        val left = reduce(state, CameraAction.SetDual(false)).state
        assertEquals(left, CameraStateReducer.reduce(left, CameraEvent.DualStartTimedOut))
    }

    @Test
    fun theBottomCornersSitInTheRealCorners() {
        val aspect = 9f / 16f
        val bottom = DualLayout.bubble(BubbleCorner.BOTTOM_LEFT, BubbleSize.MEDIUM, aspect)
        assertEquals(1f - DualLayout.MARGIN * aspect, bottom.bottom, 1e-6f)
        assertEquals(bottom, DualLayout.bubbleAt(0f, 1f, BubbleSize.MEDIUM, aspect))
        assertEquals(BubbleCorner.BOTTOM_RIGHT, DualLayout.nearestCorner(0.8f, 0.6f))
    }

    @Test
    fun swapPutsTheOtherCameraInTheFrameAtOneX() {
        val r = reduce(bound(dual = true).copy(zoomRatio = 5f), CameraAction.SelectLens(LensFacing.FRONT))
        assertTrue(r.accepted)
        assertTrue(r.state.dual)
        assertEquals(LensFacing.FRONT, r.state.lens)
        assertEquals(1f, r.state.zoomRatio, 0f)
    }

    @Test
    fun noNightAndNoFlashInADualPhoto() {
        val dark = bound(dual = true).copy(sceneDark = true)
        assertFalse(CameraStateReducer.nightActive(dark, caps))
        assertTrue(CameraStateReducer.nightActive(dark.copy(dual = false), caps))
        val flash = bound(dual = true).copy(settings = CaptureSettings(light = LightMode.FLASH))
        assertFalse(CameraStateReducer.flashActive(flash, caps, nightSession = false))
        assertTrue(CameraStateReducer.flashActive(flash.copy(dual = false), caps, nightSession = false))
    }

    @Test
    fun aDualPhotoBeingSavedDoesNotBlockTheModeButANightShotDoes() {
        val savingDual = bound(dual = true).copy(photosInProgress = 1)
        assertTrue(reduce(savingDual, CameraAction.SetDual(false)).accepted)
        val night = bound().copy(photosInProgress = 1, nightCaptureRunning = true)
        assertEquals(CameraErrorCode.NOT_READY, reduce(night, CameraAction.SetDual(true)).state.lastRejection?.code)
    }

    @Test
    fun aFailedDualBindFallsBackToTheSingleCamera() {
        val failed = CameraStateReducer.reduce(
            bound(dual = true).copy(binding = BindingStatus.BINDING),
            CameraEvent.BindFailed(CameraError(CameraErrorCode.BIND_FAILED, "front in use")),
        )
        assertEquals(BindingStatus.FAILED, failed.binding)
        assertFalse(failed.dual)
    }

    @Test
    fun snapshotTurnsUprightForTheWayThePhoneIsHeld() {
        // Portrait window: ROTATION_90 (turned counterclockwise) turns the picture back clockwise by 270.
        assertEquals(0, DualLayout.snapshotTurn(displayRotation = 0, targetRotation = 0))
        assertEquals(270, DualLayout.snapshotTurn(displayRotation = 0, targetRotation = 1))
        assertEquals(180, DualLayout.snapshotTurn(displayRotation = 0, targetRotation = 2))
        assertEquals(90, DualLayout.snapshotTurn(displayRotation = 0, targetRotation = 3))
        // A window that turned with the phone (large screen) is upright already.
        assertEquals(0, DualLayout.snapshotTurn(displayRotation = 1, targetRotation = 1))
    }

    @Test
    fun fakeEngineBindsDualAndTakesItsPhoto() {
        val engine = FakeCameraEngine(caps)
        engine.dispatch(CameraAction.SetDual(true))
        assertTrue(engine.state.value.dual)
        engine.dispatch(bindPreviewAction())
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
        engine.dispatch(CameraAction.CapturePhoto)
        assertTrue(engine.state.value.lastResult is CameraResult.Saved)
    }

    @Test
    fun bubbleSitsInItsCornerWithTheSameGapBothWays() {
        val aspect = 9f / 16f
        val topRight = DualLayout.bubble(BubbleCorner.TOP_RIGHT, BubbleSize.MEDIUM, aspect)
        assertEquals(1f - DualLayout.MARGIN, topRight.right, 1e-6f)
        assertEquals(DualLayout.MARGIN * aspect, topRight.top, 1e-6f)
        val bottomLeft = DualLayout.bubble(BubbleCorner.BOTTOM_LEFT, BubbleSize.MEDIUM, aspect)
        assertEquals(DualLayout.MARGIN, bottomLeft.left, 1e-6f)
        assertEquals(1f - DualLayout.MARGIN * aspect, bottomLeft.bottom, 1e-6f)
        for (corner in BubbleCorner.entries) {
            val rect = DualLayout.bubble(corner, BubbleSize.MEDIUM, aspect)
            assertEquals(corner, DualLayout.nearestCorner(rect.left + rect.width / 2, rect.top + rect.height / 2))
        }
    }

    @Test
    fun aDraggedBubbleStaysInsideTheCornerMarginsAndMovesOnlyWhileDual() {
        val aspect = 9f / 16f
        assertEquals(DualLayout.bubble(BubbleCorner.TOP_LEFT, BubbleSize.MEDIUM, aspect), DualLayout.bubbleAt(-1f, -1f, BubbleSize.MEDIUM, aspect))
        assertEquals(DualLayout.bubble(BubbleCorner.BOTTOM_RIGHT, BubbleSize.MEDIUM, aspect), DualLayout.bubbleAt(2f, 2f, BubbleSize.MEDIUM, aspect))
        val middle = DualLayout.bubbleAt(0.5f, 0.5f, BubbleSize.MEDIUM, aspect)
        assertEquals(0.5f, middle.left + middle.width / 2, 1e-6f)
        val dual = bound(dual = true)
        val moved = reduce(dual, CameraAction.MoveBubble(0.5f, 0.5f))
        assertTrue(moved.accepted)
        assertEquals(dual, moved.state)
        assertFalse(reduce(bound(), CameraAction.MoveBubble(0.5f, 0.5f)).accepted)
        assertFalse(reduce(dual, CameraAction.MoveBubble(Float.NaN, 0.5f)).accepted)
    }

    @Test
    fun theBubbleResizesLiveAlsoWhileRecordingAndKeepsItsSizeAfterDual() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(BubbleSize.MEDIUM, recording.bubbleSize)
        val resized = reduce(recording, CameraAction.SetBubbleSize(BubbleSize.LARGE))
        assertTrue(resized.accepted)
        assertEquals(BubbleSize.LARGE, resized.state.bubbleSize)
        assertEquals(BindingStatus.BOUND, resized.state.binding)
        assertTrue(resized.state.isRecording)
        assertFalse(reduce(resized.state, CameraAction.SetBubbleSize(BubbleSize.LARGE)).accepted)
        val off = reduce(bound(dual = true).copy(settings = CaptureSettings(bubbleSize = BubbleSize.SMALL)), CameraAction.SetDual(false)).state
        assertEquals(BubbleSize.SMALL, off.bubbleSize)
    }

    @Test
    fun theBubbleChangesItsLookLiveAlsoWhileRecordingAndKeepsItAfterDual() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(BubbleStyle.CAPSULE, recording.bubbleStyle)
        val styled = reduce(recording, CameraAction.SetBubbleStyle(BubbleStyle.SQUARE_PLAIN))
        assertTrue(styled.accepted)
        assertEquals(BubbleStyle.SQUARE_PLAIN, styled.state.bubbleStyle)
        assertEquals(BindingStatus.BOUND, styled.state.binding)
        assertTrue(styled.state.isRecording)
        assertFalse(reduce(styled.state, CameraAction.SetBubbleStyle(BubbleStyle.SQUARE_PLAIN)).accepted)
        val off = reduce(bound(dual = true).copy(settings = CaptureSettings(bubbleStyle = BubbleStyle.ROUNDED)), CameraAction.SetDual(false)).state
        assertEquals(BubbleStyle.ROUNDED, off.bubbleStyle)
    }

    @Test
    fun theArrowsStepThroughTheLooksInARingStartingWithTodaysCapsule() {
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.entries.first())
        assertEquals(1f, BubbleStyle.CAPSULE.cornerRatio)
        assertTrue(BubbleStyle.CAPSULE.border)
        assertEquals(BubbleStyle.CAPSULE_PLAIN, BubbleStyle.CAPSULE.stepped(1))
        assertEquals(BubbleStyle.SQUARE_PLAIN, BubbleStyle.CAPSULE.stepped(-1))
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.SQUARE_PLAIN.stepped(1))
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.CAPSULE.stepped(BubbleStyle.entries.size))
        // Every look differs from the others.
        assertEquals(BubbleStyle.entries.size, BubbleStyle.entries.map { it.cornerRatio to it.border }.toSet().size)
    }

    @Test
    fun theArrowsSkipTheLooksTheSheetUnticked() {
        val some = setOf(BubbleStyle.CAPSULE, BubbleStyle.ROUNDED, BubbleStyle.SQUARE_PLAIN)
        assertEquals(BubbleStyle.ROUNDED, BubbleStyle.CAPSULE.steppedIn(some, 1))
        assertEquals(BubbleStyle.SQUARE_PLAIN, BubbleStyle.ROUNDED.steppedIn(some, 1))
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.SQUARE_PLAIN.steppedIn(some, 1))
        assertEquals(BubbleStyle.SQUARE_PLAIN, BubbleStyle.CAPSULE.steppedIn(some, -1))
        assertEquals(BubbleStyle.SQUARE_PLAIN, BubbleStyle.CAPSULE.steppedIn(some, 2))
        // A look that is not ticked moves on to the next ticked one in either direction.
        assertEquals(BubbleStyle.ROUNDED, BubbleStyle.CAPSULE_PLAIN.steppedIn(some, 1))
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.CAPSULE_PLAIN.steppedIn(some, -1))
        // One look alone stays; all ticked is the plain ring.
        assertEquals(BubbleStyle.ROUNDED, BubbleStyle.ROUNDED.steppedIn(setOf(BubbleStyle.ROUNDED), 1))
        assertEquals(BubbleStyle.ROUNDED, BubbleStyle.CAPSULE.steppedIn(setOf(BubbleStyle.ROUNDED), -1))
        for (steps in -7..7) {
            assertEquals(BubbleStyle.CAPSULE.stepped(steps), BubbleStyle.CAPSULE.steppedIn(BubbleStyle.entries.toSet(), steps))
        }
        // Nothing ticked cannot happen; it stays where it is instead of looping.
        assertEquals(BubbleStyle.CAPSULE, BubbleStyle.CAPSULE.steppedIn(emptySet(), 1))
    }

    @Test
    fun unTickingTheShownLookMovesOnAndOneLookAlwaysStaysTicked() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(BubbleStyle.entries.toSet(), recording.settings.bubbleLooks)
        val without = BubbleStyle.entries.toSet() - BubbleStyle.CAPSULE
        val moved = reduce(recording, CameraAction.SetBubbleLooks(without))
        assertTrue(moved.accepted)
        assertEquals(without, moved.state.settings.bubbleLooks)
        assertEquals(BubbleStyle.CAPSULE_PLAIN, moved.state.bubbleStyle)
        assertTrue(moved.state.isRecording)
        assertEquals(BindingStatus.BOUND, moved.state.binding)
        // A ticked look stays shown when other looks go.
        val keeps = reduce(moved.state, CameraAction.SetBubbleLooks(setOf(BubbleStyle.CAPSULE_PLAIN, BubbleStyle.SQUARE_PLAIN)))
        assertEquals(BubbleStyle.CAPSULE_PLAIN, keeps.state.bubbleStyle)
        // The last tick cannot go, the same set is no change.
        assertFalse(reduce(keeps.state, CameraAction.SetBubbleLooks(emptySet())).accepted)
        assertFalse(reduce(keeps.state, CameraAction.SetBubbleLooks(keeps.state.settings.bubbleLooks)).accepted)
        val last = reduce(keeps.state, CameraAction.SetBubbleLooks(setOf(BubbleStyle.SQUARE_PLAIN)))
        assertEquals(BubbleStyle.SQUARE_PLAIN, last.state.bubbleStyle)
    }

    @Test
    fun theBorderColorChangesLiveAlsoWhileRecordingAndNoneIsYellowOrRed() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(BubbleBorderColor.WHITE, recording.settings.bubbleBorderColor)
        val blue = reduce(recording, CameraAction.SetBubbleBorderColor(BubbleBorderColor.BLUE))
        assertTrue(blue.accepted)
        assertEquals(BubbleBorderColor.BLUE, blue.state.settings.bubbleBorderColor)
        assertTrue(blue.state.isRecording)
        assertFalse(reduce(blue.state, CameraAction.SetBubbleBorderColor(BubbleBorderColor.BLUE)).accepted)
        // Focus yellow and recording red (DESIGN-SYSTEM §2.2) stay signals.
        val signals = listOf(0xFFFEE75C.toInt(), 0xFFE53935.toInt())
        assertTrue(BubbleBorderColor.entries.none { it.argb in signals })
        assertEquals(BubbleBorderColor.entries.size, BubbleBorderColor.entries.map { it.argb }.toSet().size)
    }

    @Test
    fun theHandleSnapsToTheNearestSizeAndStopsAtTheEnds() {
        assertEquals(BubbleSize.MEDIUM, DualLayout.handleSize(BubbleSize.MEDIUM, 0f))
        assertEquals(BubbleSize.MEDIUM, DualLayout.handleSize(BubbleSize.MEDIUM, 0.03f))
        assertEquals(BubbleSize.LARGE, DualLayout.handleSize(BubbleSize.MEDIUM, 0.06f))
        assertEquals(BubbleSize.SMALL, DualLayout.handleSize(BubbleSize.MEDIUM, -0.05f))
        assertEquals(BubbleSize.LARGE, DualLayout.handleSize(BubbleSize.SMALL, 1f))
        assertEquals(BubbleSize.SMALL, DualLayout.handleSize(BubbleSize.LARGE, -1f))
        // Just past a threshold the shown size holds, so a resting finger does not flicker; further on it steps.
        assertEquals(BubbleSize.MEDIUM, DualLayout.handleSize(BubbleSize.MEDIUM, 0.051f, shown = BubbleSize.MEDIUM))
        assertEquals(BubbleSize.LARGE, DualLayout.handleSize(BubbleSize.MEDIUM, 0.051f, shown = BubbleSize.LARGE))
        assertEquals(BubbleSize.LARGE, DualLayout.handleSize(BubbleSize.MEDIUM, 0.045f, shown = BubbleSize.LARGE))
        assertEquals(BubbleSize.MEDIUM, DualLayout.handleSize(BubbleSize.MEDIUM, 0.035f, shown = BubbleSize.LARGE))
    }

    @Test
    fun everySizeSitsInItsCornerWithTheSameGap() {
        val aspect = 3f / 4f
        val sizes = BubbleSize.entries.map { it.scale }
        assertEquals(sizes.sorted(), sizes)
        for (size in BubbleSize.entries) {
            val topRight = DualLayout.bubble(BubbleCorner.TOP_RIGHT, size, aspect)
            assertEquals(size.scale, topRight.width, 1e-6f)
            assertEquals(1f - DualLayout.MARGIN, topRight.right, 1e-6f)
            assertEquals(DualLayout.MARGIN * aspect, topRight.top, 1e-6f)
            val bottomLeft = DualLayout.bubble(BubbleCorner.BOTTOM_LEFT, size, aspect)
            assertEquals(1f - DualLayout.MARGIN * aspect, bottomLeft.bottom, 1e-6f)
            assertEquals(bottomLeft, DualLayout.bubbleAt(0f, 1f, size, aspect))
            for (corner in BubbleCorner.entries) {
                val rect = DualLayout.bubble(corner, size, aspect)
                assertEquals(corner, DualLayout.nearestCorner(rect.left + rect.width / 2, rect.top + rect.height / 2))
            }
        }
    }

    @Test
    fun aPinchOnTheBubbleStepsItsSizeAndStopsAtTheEnds() {
        assertEquals(0, DualLayout.pinchSteps(1.1f))
        assertEquals(0, DualLayout.pinchSteps(0.9f))
        assertEquals(1, DualLayout.pinchSteps(DualLayout.PINCH_STEP))
        assertEquals(-1, DualLayout.pinchSteps(1f / DualLayout.PINCH_STEP))
        assertEquals(BubbleSize.LARGE, BubbleSize.MEDIUM.stepped(1))
        assertEquals(BubbleSize.SMALL, BubbleSize.MEDIUM.stepped(-1))
        assertEquals(BubbleSize.LARGE, BubbleSize.LARGE.stepped(1))
        assertEquals(BubbleSize.SMALL, BubbleSize.SMALL.stepped(-1))
    }

    @Test
    fun placementIsTheBubbleInNormalizedCoordinatesWithYUp() {
        val rect = BubbleRect(left = 0.6f, top = 0.1f, width = 0.3f, height = 0.3f)
        assertEquals(BubblePlacement(0.5f, 0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect)))
        val bottomLeft = BubbleRect(left = 0.1f, top = 0.6f, width = 0.3f, height = 0.3f)
        assertEquals(BubblePlacement(-0.5f, -0.5f, 0.3f, 0.3f), round(DualLayout.placement(bottomLeft)))
    }

    private fun round(p: BubblePlacement) = BubblePlacement(r(p.offsetX), r(p.offsetY), r(p.scaleX), r(p.scaleY))

    private fun r(v: Float) = Math.round(v * 1000f) / 1000f + 0f
}
