package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeCameraEngineTest {

    private val engine = FakeCameraEngine()

    private fun bound(): FakeCameraEngine = engine.also { it.dispatch(bindPreviewAction()) }

    @Test
    fun exposesGivenCapabilities() {
        assertTrue(engine.capabilities.value.isScanned)
        assertEquals(2, engine.capabilities.value.cameras.size)
    }

    @Test
    fun bindPreviewBindsWithRangeOfLens() {
        bound()
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
        assertEquals(ZoomRange(0.5f, 30f), engine.state.value.zoomRange)
    }

    @Test
    fun switchingLensRebindsWithNewRange() {
        bound().dispatch(CameraAction.SelectLens(LensFacing.FRONT))
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
        // The front camera (1x to 4x, no lens data) is a single lens: at most 2x digital.
        assertEquals(ZoomRange(1f, 2f), engine.state.value.zoomRange)
    }

    @Test
    fun switchingLensDuringVideoRecordingGivesOneClip() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        engine.dispatch(CameraAction.SelectLens(LensFacing.FRONT))
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
        assertTrue(engine.state.value.isRecording)
        engine.dispatch(CameraAction.SelectLens(LensFacing.BACK))
        engine.dispatch(CameraAction.StopRecording)
        assertEquals(false, engine.state.value.isRecording)
        assertEquals(CameraResult.Saved("content://fake/video/1", CaptureMode.VIDEO), engine.state.value.lastResult)
    }

    @Test
    fun failedLensSwitchSavesTheRunningClip() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        engine.nextFailure = CameraError(CameraErrorCode.BIND_FAILED)
        engine.dispatch(CameraAction.SelectLens(LensFacing.FRONT))
        assertEquals(BindingStatus.FAILED, engine.state.value.binding)
        assertEquals(false, engine.state.value.isRecording)
        assertEquals(CameraResult.Saved("content://fake/video/1", CaptureMode.VIDEO), engine.state.value.lastResult)
        assertEquals(ShutterTrigger.RECORDING_STOP, engine.state.value.lastTrigger)
    }

    @Test
    fun photoGivesDeterministicUris() {
        bound()
        engine.dispatch(CameraAction.CapturePhoto)
        engine.dispatch(CameraAction.CapturePhoto)
        assertEquals(CameraResult.Saved("content://fake/photo/2", CaptureMode.PHOTO), engine.state.value.lastResult)
    }

    @Test
    fun focusIsLoggedAndChangesNothing() {
        val before = bound().state.value
        val point = meteringPoint()
        engine.dispatch(CameraAction.FocusAt(point))
        assertEquals(CameraAction.FocusAt(point), engine.actions.last())
        assertEquals(before, engine.state.value)
    }

    @Test
    fun shutterTriggersFollowPhotoAndRecording() {
        bound().dispatch(CameraAction.CapturePhoto)
        assertEquals(ShutterTrigger.PHOTO, engine.state.value.lastTrigger)
        engine.dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        assertEquals(ShutterTrigger.RECORDING_START, engine.state.value.lastTrigger)
        engine.dispatch(CameraAction.StopRecording)
        assertEquals(ShutterTrigger.RECORDING_STOP, engine.state.value.lastTrigger)
        assertEquals(3, engine.state.value.triggerSeq)
    }

    @Test
    fun slowMotionZoomsOneToTwoXAndOtherModesGetTheirRangeBack() {
        bound().dispatch(CameraAction.SetZoom(0.5f))
        engine.dispatch(CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        assertEquals(1f, engine.state.value.zoomRatio, 0f)
        assertEquals(ZoomRange(1f, 2f), engine.state.value.zoomRange)
        engine.dispatch(CameraAction.SetZoom(0.5f))
        assertEquals(1f, engine.state.value.zoomRatio, 0f)
        engine.dispatch(CameraAction.SelectMode(CaptureMode.PHOTO))
        assertEquals(ZoomRange(0.5f, 30f), engine.state.value.zoomRange)
    }

    @Test
    fun slowMotionRecordingRoundTrip() {
        bound()
        engine.dispatch(CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        engine.dispatch(CameraAction.StartRecording)
        assertTrue(engine.state.value.isRecording)
        engine.dispatch(CameraAction.StopRecording)
        assertEquals(false, engine.state.value.isRecording)
        assertEquals(CameraResult.Saved("content://fake/video/1", CaptureMode.SLOW_MOTION), engine.state.value.lastResult)
    }

    @Test
    fun nextFailureFailsBindOnce() {
        val error = CameraError(CameraErrorCode.BIND_FAILED, "scripted")
        engine.nextFailure = error
        engine.dispatch(bindPreviewAction())
        assertEquals(BindingStatus.FAILED, engine.state.value.binding)
        assertEquals(CameraResult.Failed(error), engine.state.value.lastResult)
        engine.dispatch(bindPreviewAction())
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
    }

    @Test
    fun nextFailureFailsCaptureOnce() {
        bound()
        engine.nextFailure = CameraError(CameraErrorCode.CAPTURE_FAILED)
        engine.dispatch(CameraAction.CapturePhoto)
        assertEquals(CameraErrorCode.CAPTURE_FAILED, (engine.state.value.lastResult as CameraResult.Failed).error.code)
    }

    @Test
    fun rejectedActionsAreStillLogged() {
        engine.dispatch(CameraAction.CapturePhoto)
        assertEquals(listOf<CameraAction>(CameraAction.CapturePhoto), engine.actions)
        assertEquals(CameraErrorCode.NOT_READY, engine.state.value.lastRejection?.code)
        assertEquals(null, engine.state.value.lastResult)
    }

    @Test
    fun unbindDuringRecordingEndsItWithSavedFile() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        engine.dispatch(CameraAction.UnbindPreview)
        val state = engine.state.value
        assertEquals(false, state.isRecording)
        assertEquals(BindingStatus.UNBOUND, state.binding)
        val saved = state.lastResult as CameraResult.Saved
        assertEquals(CaptureMode.VIDEO, saved.mode)
        // The real engine stops the recording before it unbinds, so the clip ends cleanly.
        assertNull(saved.endReason)
    }

    @Test
    fun lifecycleStopWithoutExplicitStopSavesAsInterrupted() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        engine.simulateLifecycleStop()
        val saved = engine.state.value.lastResult as CameraResult.Saved
        assertEquals(CameraErrorCode.RECORDING_INTERRUPTED, saved.endReason?.code)
        assertEquals(false, engine.state.value.isRecording)
    }

    @Test
    fun lifecycleStopWithoutRecordingDoesNothing() {
        bound().simulateLifecycleStop()
        assertNull(engine.state.value.lastResult)
    }

    @Test
    fun cameraErrorAndRecoveryAreVisibleInState() {
        bound().simulateCameraUnavailable(CameraErrorCode.CAMERA_IN_USE)
        assertEquals(BindingStatus.UNAVAILABLE, engine.state.value.binding)
        assertEquals(CameraErrorCode.CAMERA_IN_USE, engine.state.value.cameraError?.code)
        engine.simulateCameraRecovered()
        assertEquals(BindingStatus.BOUND, engine.state.value.binding)
    }

    @Test
    fun rebindDuringRecordingEndsItWithSavedFileAndBindsAgain() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        engine.dispatch(CameraAction.StartRecording)
        engine.dispatch(bindPreviewAction())
        val state = engine.state.value
        assertEquals(false, state.isRecording)
        assertEquals(BindingStatus.BOUND, state.binding)
        assertTrue(state.lastResult is CameraResult.Saved)
    }

    @Test
    fun rebindDoesNotConsumeScriptedFailureForRecording() {
        bound().dispatch(CameraAction.SelectMode(CaptureMode.VIDEO))
        engine.dispatch(CameraAction.StartRecording)
        val error = CameraError(CameraErrorCode.BIND_FAILED)
        engine.nextFailure = error
        engine.dispatch(bindPreviewAction())
        assertEquals(BindingStatus.FAILED, engine.state.value.binding)
        assertEquals(CameraResult.Failed(error), engine.state.value.lastResult)
    }

    @Test
    fun targetRotationIsStored() {
        bound().dispatch(CameraAction.SetTargetRotation(1))
        assertEquals(1, engine.state.value.targetRotation)
    }

    @Test
    fun zoomIsClampedToLensRange() {
        bound().dispatch(CameraAction.SetZoom(100f))
        assertEquals(30f, engine.state.value.zoomRatio, 0f)
    }

    @Test
    fun slowMotionRateRebindsToBound() {
        val e = bound()
        e.dispatch(CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        e.dispatch(CameraAction.SetSlowMotionRate(120))
        assertEquals(120, e.state.value.slowMotionFps)
        assertEquals(BindingStatus.BOUND, e.state.value.binding)
    }
}
