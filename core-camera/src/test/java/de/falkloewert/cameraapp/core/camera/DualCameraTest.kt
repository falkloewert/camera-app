package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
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
    fun noDualChangeOrSwapWhileRecordingButTheBubbleMoves() {
        val recording = bound(CaptureMode.VIDEO, dual = true, recording = true)
        assertEquals(CameraErrorCode.NOT_READY, reduce(recording, CameraAction.SetDual(false)).state.lastRejection?.code)
        assertEquals(CameraErrorCode.NOT_READY, reduce(recording, CameraAction.SelectLens(LensFacing.FRONT)).state.lastRejection?.code)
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
        val topRight = DualLayout.bubble(BubbleCorner.TOP_RIGHT, aspect)
        assertEquals(1f - DualLayout.MARGIN, topRight.right, 1e-6f)
        assertEquals(DualLayout.MARGIN * aspect, topRight.top, 1e-6f)
        val bottomLeft = DualLayout.bubble(BubbleCorner.BOTTOM_LEFT, aspect)
        assertEquals(DualLayout.MARGIN, bottomLeft.left, 1e-6f)
        assertEquals(1f - DualLayout.MARGIN * aspect, bottomLeft.bottom, 1e-6f)
        for (corner in BubbleCorner.entries) {
            val rect = DualLayout.bubble(corner, aspect)
            assertEquals(corner, DualLayout.nearestCorner(rect.left + rect.width / 2, rect.top + rect.height / 2))
        }
    }

    @Test
    fun placementUndoesTheTurnAndMirrorOfTheViewfinder() {
        // A bubble right of center and above it on screen.
        val rect = BubbleRect(left = 0.6f, top = 0.1f, width = 0.3f, height = 0.3f)
        // On screen: x = 0.5, y = 0.5 (y up).
        assertEquals(BubblePlacement(0.5f, 0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect, 0, mirrored = false)))
        // The screen shows the frame turned clockwise by 90: screen right is frame top.
        assertEquals(BubblePlacement(-0.5f, 0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect, 90, mirrored = false)))
        assertEquals(BubblePlacement(-0.5f, -0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect, 180, mirrored = false)))
        assertEquals(BubblePlacement(0.5f, -0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect, 270, mirrored = false)))
        // Mirrored after the turn: the frame's left/right is swapped first.
        assertEquals(BubblePlacement(-0.5f, -0.5f, 0.3f, 0.3f), round(DualLayout.placement(rect, 90, mirrored = true)))
        // A non-square bubble swaps its scales when the frame lies sideways.
        val wide = BubbleRect(0f, 0f, 0.4f, 0.2f)
        val sideways = DualLayout.placement(wide, 90, mirrored = false)
        assertEquals(0.2f, sideways.scaleX, 1e-6f)
        assertEquals(0.4f, sideways.scaleY, 1e-6f)
    }

    private fun round(p: BubblePlacement) = BubblePlacement(r(p.offsetX), r(p.offsetY), r(p.scaleX), r(p.scaleY))

    private fun r(v: Float) = Math.round(v * 1000f) / 1000f + 0f
}
