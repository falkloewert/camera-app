package de.falkloewert.cameraapp.core.camera

import android.view.Surface
import de.falkloewert.cameraapp.core.camera.NightTimes
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraStateReducerTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private val back = ZoomRange(0.5f, 30f)

    private fun bound(
        mode: CaptureMode = CaptureMode.PHOTO,
        lens: LensFacing = LensFacing.BACK,
        zoom: Float = 1f,
        recording: Boolean = false,
    ) = CameraUiState(
        binding = BindingStatus.BOUND,
        lens = lens,
        mode = mode,
        zoomRatio = zoom,
        zoomRange = back,
        isRecording = recording,
    )

    private fun reduce(state: CameraUiState, action: CameraAction) = CameraStateReducer.reduce(state, action, caps)

    private fun errorCode(state: CameraUiState) = state.lastRejection!!.code

    @Test
    fun bindPreviewStartsBinding() {
        val r = reduce(CameraUiState(), bindPreviewAction())
        assertTrue(r.accepted)
        assertEquals(BindingStatus.BINDING, r.state.binding)
    }

    @Test
    fun unbindClearsBinding() {
        assertEquals(BindingStatus.UNBOUND, reduce(bound(), CameraAction.UnbindPreview).state.binding)
    }

    @Test
    fun selectLensResetsZoomAndRebinds() {
        val r = reduce(bound(zoom = 5f), CameraAction.SelectLens(LensFacing.FRONT))
        assertTrue(r.accepted)
        assertEquals(LensFacing.FRONT, r.state.lens)
        assertEquals(1f, r.state.zoomRatio, 0f)
        assertEquals(BindingStatus.BINDING, r.state.binding)
    }

    @Test
    fun selectLensWhileUnboundOnlyStoresLens() {
        val r = reduce(CameraUiState(), CameraAction.SelectLens(LensFacing.FRONT))
        assertEquals(LensFacing.FRONT, r.state.lens)
        assertEquals(BindingStatus.UNBOUND, r.state.binding)
    }

    @Test
    fun selectSameLensIsIgnoredSilently() {
        val r = reduce(bound(), CameraAction.SelectLens(LensFacing.BACK))
        assertFalse(r.accepted)
        assertNull(r.state.lastRejection)
    }

    @Test
    fun selectLensWithoutCameraIsUnsupported() {
        val backOnly = caps.copy(cameras = caps.cameras.filter { it.facing == LensFacing.BACK })
        val r = CameraStateReducer.reduce(bound(), CameraAction.SelectLens(LensFacing.FRONT), backOnly)
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(r.state))
        assertEquals(LensFacing.BACK, r.state.lens)
    }

    @Test
    fun switchingToLensWithoutSlowMotionFallsBackToVideo() {
        val r = reduce(bound(mode = CaptureMode.SLOW_MOTION), CameraAction.SelectLens(LensFacing.FRONT))
        assertEquals(CaptureMode.VIDEO, r.state.mode)
    }

    @Test
    fun selectModeRebinds() {
        val r = reduce(bound(), CameraAction.SelectMode(CaptureMode.VIDEO))
        assertTrue(r.accepted)
        assertEquals(CaptureMode.VIDEO, r.state.mode)
        assertEquals(BindingStatus.BINDING, r.state.binding)
    }

    @Test
    fun slowMotionNeedsHighSpeedOnTheLens() {
        val ok = reduce(bound(), CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        assertTrue(ok.accepted)
        val rejected = reduce(bound(lens = LensFacing.FRONT), CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        assertFalse(rejected.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(rejected.state))
    }

    @Test
    fun slowMotionIsRejectedBeforeCapabilitiesAreScanned() {
        val r = CameraStateReducer.reduce(
            bound(),
            CameraAction.SelectMode(CaptureMode.SLOW_MOTION),
            CameraCapabilities.NOT_SCANNED,
        )
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun nightDualAndHighSpeedWaitForTheSecondScan() {
        val fast = caps.copy(
            isEnriched = false,
            cameras = caps.cameras.map { it.copy(supportsNight = false, highSpeed = emptyList()) },
        )
        val state = bound().copy(settings = CaptureSettings(light = LightMode.OFF))
        val actions = listOf(
            CameraAction.SetNightMode(true),
            CameraAction.SetLight(LightMode.AUTO_NIGHT),
            CameraAction.SetDual(true),
            CameraAction.SelectMode(CaptureMode.SLOW_MOTION),
            CameraAction.SetSlowMotionRate(120),
        )
        for (action in actions) {
            val early = CameraStateReducer.reduce(state, action, fast)
            assertFalse(early.accepted)
            assertEquals(action.toString(), CameraErrorCode.NOT_READY, errorCode(early.state))
            val scanned = CameraCapabilities(fast.cameras, isScanned = true)
            assertTrue(scanned.isEnriched)
            val unsupported = CameraStateReducer.reduce(state, action, scanned)
            assertEquals(action.toString(), CameraErrorCode.UNSUPPORTED, errorCode(unsupported.state))
        }
        assertTrue(CameraStateReducer.reduce(state, CameraAction.SetLight(LightMode.FLASH), fast).accepted)
        assertTrue(CameraStateReducer.reduce(state, CameraAction.SelectMode(CaptureMode.TIME_LAPSE), fast).accepted)
    }

    @Test
    fun autoNightWaitsForTheLastPhotoAndBlocksTheShutterBeforeRebinding() {
        val burst = bound().copy(sceneDark = true, photosInProgress = 2)
        val day = bindPlan(burst, caps, 1, extensionsAvailable = false)
        fun reconcile(state: CameraUiState) =
            CameraStateReducer.reconcileSession(state, day, bindPlan(state, caps, 1, extensionsAvailable = true))
        val saved = CameraEvent.Finished(CameraResult.Saved("content://x/1", CaptureMode.PHOTO))
        assertEquals(burst, reconcile(burst))
        val pending = reconcile(CameraStateReducer.reduce(burst, saved))
        assertEquals(1, pending.photosInProgress)
        assertEquals(BindingStatus.BOUND, pending.binding)
        val done = CameraStateReducer.reduce(pending, saved)
        val switching = reconcile(done)
        assertEquals(BindingStatus.BINDING, switching.binding)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(switching, CameraAction.CapturePhoto).state))
        // A later light reading can make the deferred change unnecessary.
        assertEquals(BindingStatus.BOUND, reconcile(done.copy(sceneDark = false)).binding)
    }

    @Test
    fun enrichmentWaitsForRecordingAndFinishingACarriedClipAloneDoesNotRebind() {
        val recording = bound(CaptureMode.VIDEO, recording = true)
        val session = bindPlan(recording, caps, 1, extensionsAvailable = true)
        val changed = session.copy(videoPhoto = false)
        assertEquals(recording, CameraStateReducer.reconcileSession(recording, session, changed))
        val stopped = CameraStateReducer.reduce(recording, CameraEvent.Finished(CameraResult.Saved("content://x/2", CaptureMode.VIDEO)))
        val next = bindPlan(stopped, caps, 1, extensionsAvailable = true)
        assertEquals(stopped, CameraStateReducer.reconcileSession(stopped, session, next))
        assertEquals(BindingStatus.BINDING, CameraStateReducer.reconcileSession(stopped, session, next.copy(videoPhoto = false)).binding)
    }

    @Test
    fun lensChangeIsNotReadyBeforeCapabilitiesAreScanned() {
        val r = CameraStateReducer.reduce(bound(), CameraAction.SelectLens(LensFacing.FRONT), CameraCapabilities.NOT_SCANNED)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun rejectionKeepsLastSavedResult() {
        val saved = CameraResult.Saved("content://x/1", CaptureMode.PHOTO)
        val state = bound(mode = CaptureMode.VIDEO).copy(lastResult = saved, resultSeq = 4)
        val r = reduce(state, CameraAction.CapturePhoto)
        assertEquals(saved, r.state.lastResult)
        assertEquals(4L, r.state.resultSeq)
        assertEquals(1L, r.state.rejectionSeq)
    }

    @Test
    fun equalResultsInARowGetNewSequenceNumbers() {
        val saved = CameraResult.Saved("content://x/1", CaptureMode.PHOTO)
        val first = CameraStateReducer.reduce(bound(), CameraEvent.Finished(saved))
        val second = CameraStateReducer.reduce(first, CameraEvent.Finished(saved))
        assertEquals(first.lastResult, second.lastResult)
        assertEquals(1L, first.resultSeq)
        assertEquals(2L, second.resultSeq)
    }

    @Test
    fun repeatedRejectionsGetNewSequenceNumbers() {
        val first = reduce(CameraUiState(), CameraAction.CapturePhoto).state
        val second = reduce(first, CameraAction.CapturePhoto).state
        assertEquals(first.lastRejection, second.lastRejection)
        assertEquals(listOf(1L, 2L), listOf(first.rejectionSeq, second.rejectionSeq))
    }

    @Test
    fun targetRotationIsStoredWithoutRebind() {
        val r = reduce(bound(), CameraAction.SetTargetRotation(Surface.ROTATION_90))
        assertTrue(r.accepted)
        assertEquals(Surface.ROTATION_90, r.state.targetRotation)
        assertEquals(BindingStatus.BOUND, r.state.binding)
    }

    @Test
    fun targetRotationSameValueIsIgnoredAndInvalidIsRejected() {
        assertFalse(reduce(bound(), CameraAction.SetTargetRotation(Surface.ROTATION_0)).accepted)
        val invalid = reduce(bound(), CameraAction.SetTargetRotation(7))
        assertFalse(invalid.accepted)
        assertEquals(CameraErrorCode.INVALID_ARGUMENT, errorCode(invalid.state))
    }

    private val inUse = CameraError(CameraErrorCode.CAMERA_IN_USE)

    @Test
    fun boundCameraErrorMakesBindingUnavailableUntilRecovered() {
        val unavailable = CameraStateReducer.reduce(bound(), CameraEvent.CameraUnavailable(inUse))
        assertEquals(BindingStatus.UNAVAILABLE, unavailable.binding)
        assertEquals(inUse, unavailable.cameraError)
        // Photo is not offered while the preview is dead.
        assertFalse(reduce(unavailable, CameraAction.CapturePhoto).accepted)

        val recovered = CameraStateReducer.reduce(unavailable, CameraEvent.CameraRecovered)
        assertEquals(BindingStatus.BOUND, recovered.binding)
        assertNull(recovered.cameraError)
    }

    @Test
    fun cameraEventsAreIgnoredWithoutAnActiveBinding() {
        for (binding in listOf(BindingStatus.UNBOUND, BindingStatus.BINDING, BindingStatus.FAILED)) {
            val state = CameraUiState(binding = binding)
            assertEquals(state, CameraStateReducer.reduce(state, CameraEvent.CameraUnavailable(inUse)))
        }
        val bound = bound()
        assertEquals(bound, CameraStateReducer.reduce(bound, CameraEvent.CameraRecovered))
    }

    @Test
    fun rebindAndUnbindClearTheCameraError() {
        val unavailable = CameraStateReducer.reduce(bound(), CameraEvent.CameraUnavailable(inUse))
        assertNull(reduce(unavailable, CameraAction.SelectMode(CaptureMode.VIDEO)).state.cameraError)
        assertNull(reduce(unavailable, CameraAction.UnbindPreview).state.cameraError)
        assertNull(reduce(unavailable, bindPreviewAction()).state.cameraError)
        assertNull(CameraStateReducer.reduce(unavailable, CameraEvent.Bound(back)).cameraError)
    }

    @Test
    fun unbindAndRebindKeepRecordingFlagUntilFinished() {
        val running = bound(mode = CaptureMode.VIDEO, recording = true)
        assertTrue(reduce(running, CameraAction.UnbindPreview).state.isRecording)
        assertTrue(reduce(running, bindPreviewAction()).state.isRecording)
    }

    @Test
    fun modeChangeIsBlockedWhileRecording() {
        val state = bound(mode = CaptureMode.VIDEO, recording = true)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(state, CameraAction.SelectMode(CaptureMode.PHOTO)).state))
    }

    @Test
    fun lensSwitchDuringVideoRecordingRebindsAndKeepsRecording() {
        val r = reduce(bound(mode = CaptureMode.VIDEO, zoom = 5f, recording = true), CameraAction.SelectLens(LensFacing.FRONT))
        assertTrue(r.accepted)
        assertEquals(LensFacing.FRONT, r.state.lens)
        assertEquals(CaptureMode.VIDEO, r.state.mode)
        assertEquals(BindingStatus.BINDING, r.state.binding)
        assertEquals(1f, r.state.zoomRatio, 0f)
        assertTrue(r.state.isRecording)
        // The ongoing clip is no new start: no trigger, no result.
        assertEquals(0L, r.state.triggerSeq)
        assertNull(r.state.lastResult)
    }

    @Test
    fun lensSwitchDuringSlowMotionRecordingIsBlocked() {
        val r = reduce(bound(mode = CaptureMode.SLOW_MOTION, recording = true), CameraAction.SelectLens(LensFacing.FRONT))
        assertFalse(r.accepted)
        assertEquals(LensFacing.BACK, r.state.lens)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun failedLensSwitchKeepsRecordingUntilItsClipIsSaved() {
        val switching = reduce(bound(mode = CaptureMode.VIDEO, recording = true), CameraAction.SelectLens(LensFacing.FRONT)).state
        val failed = CameraStateReducer.reduce(switching, CameraEvent.BindFailed(CameraError(CameraErrorCode.BIND_FAILED)))
        assertTrue(failed.isRecording)
        assertEquals(BindingStatus.FAILED, failed.binding)
        val saved = CameraStateReducer.reduce(failed, CameraEvent.Finished(CameraResult.Saved("content://v", CaptureMode.VIDEO)))
        assertFalse(saved.isRecording)
        assertEquals(ShutterTrigger.RECORDING_STOP, saved.lastTrigger)
        assertEquals(BindingStatus.FAILED, saved.binding)
    }

    private val dark = bound().copy(sceneDark = true)

    @Test
    fun autoNightRunsOnlyInADarkScene() {
        assertEquals(LightMode.AUTO_NIGHT, bound().settings.light)
        assertFalse(CameraStateReducer.nightActive(bound(), caps))
        assertTrue(CameraStateReducer.nightActive(dark, caps))
        assertFalse(CameraStateReducer.nightActive(dark.copy(mode = CaptureMode.VIDEO), caps))
        assertFalse(CameraStateReducer.nightActive(dark.copy(settings = CaptureSettings(light = LightMode.OFF)), caps))
        assertFalse(CameraStateReducer.nightActive(dark.copy(settings = CaptureSettings(light = LightMode.FLASH)), caps))
    }

    @Test
    fun nightModeRunsNightAlsoInABrightSceneWithoutFlash() {
        val r = reduce(bound(), CameraAction.SetNightMode(true))
        assertTrue(r.state.nightMode)
        assertEquals(BindingStatus.BINDING, r.state.binding)
        assertTrue(CameraStateReducer.nightActive(r.state, caps))
        // Auto night off or the flash wished: night mode still runs night and never flashes.
        val flash = r.state.copy(settings = CaptureSettings(light = LightMode.FLASH))
        assertTrue(CameraStateReducer.nightActive(flash, caps))
        assertFalse(CameraStateReducer.flashActive(flash, caps, nightSession = false))
    }

    @Test
    fun nightModeTurnsDualOffAndEndsWithAnyOtherModeOrDual() {
        val night = reduce(bound(CaptureMode.VIDEO).copy(dual = true), CameraAction.SetNightMode(true)).state
        assertEquals(CaptureMode.PHOTO, night.mode)
        assertFalse(night.dual)
        val bound = night.copy(binding = BindingStatus.BOUND)
        // Back to photo: the same capture mode, but night mode ends and the session rebinds.
        val photo = reduce(bound, CameraAction.SelectMode(CaptureMode.PHOTO))
        assertFalse(photo.state.nightMode)
        assertEquals(BindingStatus.BINDING, photo.state.binding)
        assertFalse(reduce(bound, CameraAction.SelectMode(CaptureMode.VIDEO)).state.nightMode)
        val dualCaps = caps.copy(supportsDual = true)
        assertFalse(CameraStateReducer.reduce(bound, CameraAction.SetDual(true), dualCaps).state.nightMode)
    }

    @Test
    fun nightModeFallsBackToPhotoOnALensWithoutNight() {
        val night = reduce(bound(), CameraAction.SetNightMode(true)).state.copy(binding = BindingStatus.BOUND)
        val front = reduce(night, CameraAction.SelectLens(LensFacing.FRONT)).state
        assertEquals(CaptureMode.PHOTO, front.mode)
        assertFalse(front.nightMode)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(bound(lens = LensFacing.FRONT), CameraAction.SetNightMode(true)).state))
    }

    @Test
    fun nightModeEndsOnALensThatRefusedNight() {
        val bothNight = caps.copy(cameras = caps.cameras.map { it.copy(supportsNight = true) })
        val night = bound().copy(nightMode = true, nightRefused = setOf(LensFacing.FRONT))
        assertFalse(CameraStateReducer.reduce(night, CameraAction.SelectLens(LensFacing.FRONT), bothNight).state.nightMode)
    }

    @Test
    fun noRingLightInNightMode() {
        val front = bound(lens = LensFacing.FRONT).copy(torch = true)
        assertTrue(CameraStateReducer.ringLightActive(front))
        assertFalse(CameraStateReducer.ringLightActive(front.copy(nightMode = true)))
    }

    @Test
    fun theNightShotKeepsTheCameraEstimateUntilSaved() {
        val shooting = reduce(bound().copy(boundNight = true), CameraAction.CapturePhoto).state
        val times = NightTimes(captureMs = 400, processingMs = 1_500)
        val estimated = CameraStateReducer.reduce(shooting, CameraEvent.CaptureEstimate(times))
        assertEquals(times, estimated.nightTimes)
        val saved = CameraStateReducer.reduce(estimated, CameraEvent.Finished(CameraResult.Saved("content://x", CaptureMode.PHOTO)))
        assertNull(saved.nightTimes)
        // A normal photo has no ring, an estimate for it is dropped.
        assertNull(CameraStateReducer.reduce(bound(), CameraEvent.CaptureEstimate(times)).nightTimes)
    }

    @Test
    fun aModeChangeWaitsForTheNightShot() {
        val shooting = bound().copy(nightMode = true, boundNight = true, nightCaptureRunning = true, photosInProgress = 1)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(shooting, CameraAction.SelectMode(CaptureMode.PHOTO)).state))
    }

    @Test
    fun nightModeBackToPhotoInTheDarkKeepsTheSession() {
        val r = reduce(dark.copy(nightMode = true), CameraAction.SelectMode(CaptureMode.PHOTO))
        assertFalse(r.state.nightMode)
        assertEquals(BindingStatus.BOUND, r.state.binding)
    }

    @Test
    fun aLensThatRefusedNightEndsNightModeAndRefusesIt() {
        val refused = bound().copy(nightRefused = setOf(LensFacing.BACK))
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(refused, CameraAction.SetNightMode(true)).state))
        val binding = bound().copy(nightMode = true, binding = BindingStatus.BINDING)
        val fellBack = CameraStateReducer.reduce(binding, CameraEvent.Bound(back, night = false, nightRefused = true))
        assertFalse(fellBack.nightMode)
    }

    @Test
    fun nightModeWaitsForAPhotoAndARecording() {
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(bound().copy(photosInProgress = 1), CameraAction.SetNightMode(true)).state))
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(bound(CaptureMode.VIDEO, recording = true), CameraAction.SetNightMode(true)).state))
    }

    @Test
    fun darkSceneRebindsOnlyWhereNightStartsOrEnds() {
        val r = reduce(bound(), CameraAction.SetSceneDark(true))
        assertTrue(r.accepted)
        assertEquals(BindingStatus.BINDING, r.state.binding)
        val back = reduce(dark, CameraAction.SetSceneDark(false))
        assertEquals(BindingStatus.BINDING, back.state.binding)
        assertFalse(back.state.sceneDark)
        // Video and a lens without night only remember it.
        val video = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.SetSceneDark(true))
        assertTrue(video.state.sceneDark)
        assertEquals(BindingStatus.BOUND, video.state.binding)
        assertEquals(BindingStatus.BOUND, reduce(bound(lens = LensFacing.FRONT), CameraAction.SetSceneDark(true)).state.binding)
        assertFalse(reduce(dark, CameraAction.SetSceneDark(true)).accepted)
    }

    @Test
    fun darkSceneWaitsForThePendingPhotoWithoutComplaint() {
        val pending = reduce(bound(), CameraAction.CapturePhoto).state
        val r = reduce(pending, CameraAction.SetSceneDark(true))
        assertFalse(r.accepted)
        assertFalse(r.state.sceneDark)
        assertNull(r.state.lastRejection)
        // Where night does not change, the measurement is taken at once.
        val off = pending.copy(settings = CaptureSettings(light = LightMode.OFF))
        assertTrue(reduce(off, CameraAction.SetSceneDark(true)).state.sceneDark)
    }

    @Test
    fun lightChoiceRebindsWhenNightStartsOrEnds() {
        val off = reduce(dark, CameraAction.SetLight(LightMode.OFF))
        assertTrue(off.accepted)
        assertEquals(BindingStatus.BINDING, off.state.binding)
        // In a bright scene auto night and flash use the same session.
        val flash = reduce(bound(), CameraAction.SetLight(LightMode.FLASH))
        assertEquals(BindingStatus.BOUND, flash.state.binding)
        assertEquals(LightMode.FLASH, flash.state.settings.light)
        // Not while a photo is processed, it would fail.
        val pending = reduce(dark, CameraAction.CapturePhoto).state
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(pending, CameraAction.SetLight(LightMode.OFF)).state))
    }

    @Test
    fun lightChoiceNeedsALensThatOffersIt() {
        val front = bound(lens = LensFacing.FRONT).copy(settings = CaptureSettings(light = LightMode.OFF))
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(front, CameraAction.SetLight(LightMode.AUTO_NIGHT)).state))
        // No flash in front: its light is the ring light, a steady torch wish (#123).
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(front, CameraAction.SetLight(LightMode.FLASH)).state))
        val notScanned = CameraStateReducer.reduce(bound(), CameraAction.SetLight(LightMode.FLASH), CameraCapabilities.NOT_SCANNED)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(notScanned.state))
        // Off is always allowed.
        assertTrue(reduce(bound(lens = LensFacing.FRONT), CameraAction.SetLight(LightMode.OFF)).accepted)
    }

    @Test
    fun aLensThatRefusedNightTakesNormalPhotosFromThenOn() {
        val refused = CameraStateReducer.reduce(
            dark.copy(binding = BindingStatus.BINDING),
            CameraEvent.Bound(back, photoAspect = PhotoAspect.RATIO_4_3, night = false, nightRefused = true),
        )
        assertEquals(setOf(LensFacing.BACK), refused.nightRefused)
        assertFalse(CameraStateReducer.nightActive(refused, caps))
        // No more rebinds for light changes, and its photos are no night shots.
        assertEquals(BindingStatus.BOUND, reduce(refused, CameraAction.SetSceneDark(false)).state.binding)
        assertFalse(reduce(refused, CameraAction.CapturePhoto).state.nightCaptureRunning)
    }

    @Test
    fun photosInProgressCountUntilTheirResults() {
        val two = reduce(reduce(bound(), CameraAction.CapturePhoto).state, CameraAction.CapturePhoto).state
        assertEquals(2, two.photosInProgress)
        val saved = CameraStateReducer.reduce(two, CameraEvent.Finished(CameraResult.Saved("content://p", CaptureMode.PHOTO)))
        assertEquals(1, saved.photosInProgress)
        val failed = CameraStateReducer.reduce(saved, CameraEvent.Finished(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED))))
        assertEquals(0, failed.photosInProgress)
        // A late clip or an extra result never goes below zero.
        val clip = CameraStateReducer.reduce(two, CameraEvent.Finished(CameraResult.Saved("content://v", CaptureMode.VIDEO)))
        assertEquals(2, clip.photosInProgress)
        assertEquals(0, CameraStateReducer.reduce(failed, CameraEvent.Finished(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED)))).photosInProgress)
    }

    @Test
    fun nightShotGivesItsShutterCueWhenSavedNotOnPress() {
        val night = bound().copy(boundNight = true)
        val pressed = reduce(night, CameraAction.CapturePhoto)
        assertTrue(pressed.accepted)
        assertTrue(pressed.state.nightCaptureRunning)
        assertEquals(0L, pressed.state.triggerSeq)

        val half = CameraStateReducer.reduce(pressed.state, CameraEvent.CaptureProgress(50))
        assertEquals(50, half.captureProgress)

        val saved = CameraStateReducer.reduce(half, CameraEvent.Finished(CameraResult.Saved("content://p", CaptureMode.PHOTO)))
        assertEquals(ShutterTrigger.PHOTO, saved.lastTrigger)
        assertEquals(1L, saved.triggerSeq)
        assertFalse(saved.nightCaptureRunning)
        assertNull(saved.captureProgress)
    }

    @Test
    fun failedNightShotEndsWithoutShutterCue() {
        val pressed = reduce(bound().copy(boundNight = true), CameraAction.CapturePhoto).state
        val failed = CameraStateReducer.reduce(pressed, CameraEvent.Finished(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED))))
        assertEquals(0L, failed.triggerSeq)
        assertFalse(failed.nightCaptureRunning)
    }

    @Test
    fun cancelingANightShotRebindsWithoutASavedPhoto() {
        val night = bound().copy(boundNight = true, nightMode = true)
        val pressed = reduce(night, CameraAction.CapturePhoto).state
        assertEquals(1, pressed.photosInProgress)
        val running = pressed.copy(
            captureProgress = 40,
            nightTimes = NightTimes(captureMs = 400, processingMs = 1_500),
        )
        val canceled = reduce(running, CameraAction.CancelNight)
        assertTrue(canceled.accepted)
        assertEquals(0, canceled.state.photosInProgress)
        assertFalse(canceled.state.nightCaptureRunning)
        assertNull(canceled.state.captureProgress)
        assertNull(canceled.state.nightTimes)
        assertEquals(BindingStatus.BINDING, canceled.state.binding)
        assertTrue(canceled.state.nightMode)
        // A second press during the running night shot is rejected instead of queueing another one.
        val second = reduce(running, CameraAction.CapturePhoto)
        assertFalse(second.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(second.state))
        assertEquals(1, second.state.photosInProgress)
        assertEquals(0L, canceled.state.triggerSeq)
    }

    @Test
    fun cancelingWithoutARunningNightShotIsIgnored() {
        val r = reduce(bound(), CameraAction.CancelNight)
        assertFalse(r.accepted)
        assertNull(r.state.lastRejection)
    }

    @Test
    fun progressOutsideANightShotIsIgnored() {
        assertNull(CameraStateReducer.reduce(bound(), CameraEvent.CaptureProgress(50)).captureProgress)
    }

    @Test
    fun unbindForgetsPendingPhotos() {
        val pending = reduce(bound(), CameraAction.CapturePhoto).state
        assertEquals(0, reduce(pending, CameraAction.UnbindPreview).state.photosInProgress)
    }

    @Test
    fun zoomIsClampedToRange() {
        assertEquals(30f, reduce(bound(), CameraAction.SetZoom(99f)).state.zoomRatio, 0f)
        assertEquals(0.5f, reduce(bound(), CameraAction.SetZoom(0.1f)).state.zoomRatio, 0f)
        assertEquals(3f, reduce(bound(), CameraAction.SetZoom(3f)).state.zoomRatio, 0f)
    }

    @Test
    fun zoomToSameValueIsIgnored() {
        assertFalse(reduce(bound(zoom = 2f), CameraAction.SetZoom(2f)).accepted)
    }

    @Test
    fun photoNeedsBoundPhotoMode() {
        assertTrue(reduce(bound(), CameraAction.CapturePhoto).accepted)
        val video = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.CapturePhoto)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(video.state))
        val unbound = reduce(CameraUiState(), CameraAction.CapturePhoto)
        assertFalse(unbound.accepted)
    }

    @Test
    fun recordingStartsOnlyInVideoModes() {
        val started = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.StartRecording)
        assertTrue(started.accepted)
        assertTrue(started.state.isRecording)
        assertFalse(reduce(bound(mode = CaptureMode.PHOTO), CameraAction.StartRecording).accepted)
        assertFalse(reduce(started.state, CameraAction.StartRecording).accepted)
    }

    @Test
    fun onlyARunningVideoRecordingPausesAndResumes() {
        val running = bound(mode = CaptureMode.VIDEO, recording = true)
        val paused = reduce(running, CameraAction.PauseRecording)
        assertTrue(paused.accepted)
        assertTrue(paused.state.isPaused)
        assertTrue(paused.state.isRecording)
        // The clip moves on to the other lens and stays paused there.
        val switched = reduce(paused.state, CameraAction.SelectLens(LensFacing.FRONT))
        assertTrue(switched.accepted)
        assertTrue(switched.state.isPaused)
        val resumed = reduce(paused.state, CameraAction.ResumeRecording)
        assertTrue(resumed.accepted)
        assertFalse(resumed.state.isPaused)
        assertFalse(reduce(running, CameraAction.ResumeRecording).accepted)
        // High-speed session: no pause. Time lapse pauses too (#219: the length target counts active time only).
        assertFalse(reduce(bound(mode = CaptureMode.SLOW_MOTION, recording = true), CameraAction.PauseRecording).accepted)
        assertTrue(reduce(bound(mode = CaptureMode.TIME_LAPSE, recording = true), CameraAction.PauseRecording).accepted)
        assertTrue(reduce(bound(mode = CaptureMode.TIME_LAPSE, recording = true), CameraAction.PauseRecording).state.isPaused)
        assertFalse(reduce(bound(mode = CaptureMode.VIDEO), CameraAction.PauseRecording).accepted)
        val stopping = reduce(paused.state, CameraAction.StopRecording).state
        assertFalse(reduce(stopping, CameraAction.ResumeRecording).accepted)
        val done = CameraStateReducer.reduce(stopping, CameraEvent.Finished(CameraResult.Saved("content://x/1", CaptureMode.VIDEO)))
        assertFalse(done.isPaused)
    }

    @Test
    fun aPhotoWhileFilmingKeepsTheRecordingAlsoPaused() {
        // #195: the session binds an image capture next to the video (boundVideoPhoto), the clip goes on.
        val running = bound(mode = CaptureMode.VIDEO, recording = true).copy(boundVideoPhoto = true)
        val shot = reduce(running, CameraAction.CapturePhoto)
        assertTrue(shot.accepted)
        assertEquals(1, shot.state.photosInProgress)
        assertTrue(shot.state.isRecording)
        // Silent: a click or a buzz would end up in the clip.
        assertEquals(ShutterTrigger.VIDEO_PHOTO, shot.state.lastTrigger)
        // The lens switch waits for the photo, like a rebind in photo mode.
        assertFalse(reduce(shot.state, CameraAction.SelectLens(LensFacing.FRONT)).accepted)
        val saved = CameraStateReducer.reduce(shot.state, CameraEvent.Finished(CameraResult.Saved("content://x/1", CaptureMode.PHOTO)))
        assertTrue(saved.isRecording)
        assertEquals(0, saved.photosInProgress)
        // A failed photo is a photo result too: the recording does not seem to end.
        val failed = CameraStateReducer.reduce(
            shot.state,
            CameraEvent.Finished(CameraResult.Failed(CameraError(CameraErrorCode.CAPTURE_FAILED, "no image capture bound"))),
        )
        assertTrue(failed.isRecording)
        assertEquals(0, failed.photosInProgress)

        val paused = reduce(running, CameraAction.PauseRecording).state
        assertTrue(reduce(paused, CameraAction.CapturePhoto).accepted)
        // The dual camera saves its composited preview, no image capture needed.
        assertTrue(reduce(bound(mode = CaptureMode.VIDEO, recording = true).copy(dual = true), CameraAction.CapturePhoto).accepted)

        // Not: a session without the image capture, a stop on its way, a lens switch binding, slow motion, time lapse.
        assertFalse(reduce(bound(mode = CaptureMode.VIDEO, recording = true), CameraAction.CapturePhoto).accepted)
        assertFalse(reduce(reduce(running, CameraAction.StopRecording).state, CameraAction.CapturePhoto).accepted)
        assertFalse(reduce(running.copy(binding = BindingStatus.BINDING), CameraAction.CapturePhoto).accepted)
        for (mode in listOf(CaptureMode.SLOW_MOTION, CaptureMode.TIME_LAPSE)) {
            val r = reduce(bound(mode = mode, recording = true).copy(boundVideoPhoto = true), CameraAction.CapturePhoto)
            assertEquals("$mode", CameraErrorCode.NOT_READY, errorCode(r.state))
        }
    }

    @Test
    fun boundReportsWhetherTheVideoSessionTakesPhotos() {
        val binding = CameraUiState(binding = BindingStatus.BINDING, mode = CaptureMode.VIDEO)
        assertTrue(CameraStateReducer.reduce(binding, CameraEvent.Bound(ZoomRange.FIXED, videoPhoto = true)).boundVideoPhoto)
        val with = binding.copy(boundVideoPhoto = true)
        assertFalse(CameraStateReducer.reduce(with, CameraEvent.Bound(ZoomRange.FIXED)).boundVideoPhoto)
    }

    @Test
    fun stopKeepsRecordingFlagUntilFinished() {
        val running = bound(mode = CaptureMode.VIDEO, recording = true)
        val r = reduce(running, CameraAction.StopRecording)
        assertTrue(r.accepted)
        assertTrue(r.state.isRecording)
        assertTrue(r.state.isStopping)
        assertFalse(reduce(r.state, CameraAction.StopRecording).accepted)
        assertFalse(reduce(bound(), CameraAction.StopRecording).accepted)
        val done = CameraStateReducer.reduce(r.state, CameraEvent.Finished(CameraResult.Saved("content://x/1", CaptureMode.VIDEO)))
        assertFalse(done.isStopping)
    }

    @Test
    fun boundEventClampsZoomToNewRange() {
        val state = CameraUiState(binding = BindingStatus.BINDING, zoomRatio = 5f)
        val after = CameraStateReducer.reduce(state, CameraEvent.Bound(ZoomRange(1f, 4f)))
        assertEquals(BindingStatus.BOUND, after.binding)
        assertEquals(4f, after.zoomRatio, 0f)
        assertEquals(ZoomRange(1f, 4f), after.zoomRange)
    }

    @Test
    fun focusIsAcceptedOnlyWhileBoundAndNeverRejectedLoudly() {
        val point = meteringPoint()
        assertTrue(reduce(bound(), CameraAction.FocusAt(point)).accepted)
        assertTrue(reduce(bound(mode = CaptureMode.VIDEO, recording = true), CameraAction.FocusAt(point)).accepted)
        assertTrue(reduce(bound(mode = CaptureMode.SLOW_MOTION), CameraAction.FocusAt(point)).accepted)

        val dead = bound().copy(binding = BindingStatus.UNAVAILABLE)
        for (state in listOf(CameraUiState(), bound().copy(binding = BindingStatus.BINDING), dead)) {
            val r = reduce(state, CameraAction.FocusAt(point))
            assertFalse(r.accepted)
            // A tap on a dead viewfinder must not turn into a snackbar.
            assertEquals(state.rejectionSeq, r.state.rejectionSeq)
        }
    }

    @Test
    fun acceptedPhotoAndRecordingStartCountAsShutterTriggers() {
        val photo = reduce(bound(), CameraAction.CapturePhoto).state
        assertEquals(ShutterTrigger.PHOTO, photo.lastTrigger)
        assertEquals(1, photo.triggerSeq)
        assertEquals(2, reduce(photo, CameraAction.CapturePhoto).state.triggerSeq)

        val start = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.StartRecording).state
        assertEquals(ShutterTrigger.RECORDING_START, start.lastTrigger)
        assertEquals(1, start.triggerSeq)
    }

    @Test
    fun rejectedActionsAreNoShutterTriggers() {
        val photoInVideo = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.CapturePhoto).state
        val recordInPhoto = reduce(bound(), CameraAction.StartRecording).state
        for (state in listOf(photoInVideo, recordInPhoto)) {
            assertNull(state.lastTrigger)
            assertEquals(0, state.triggerSeq)
        }
    }

    @Test
    fun recordingStopTriggersWhenTheFileIsClosedNotOnTheStopRequest() {
        val running = bound(mode = CaptureMode.VIDEO, recording = true)
        assertEquals(0, reduce(running, CameraAction.StopRecording).state.triggerSeq)

        val saved = CameraResult.Saved("content://x/1", CaptureMode.VIDEO)
        val after = CameraStateReducer.reduce(running, CameraEvent.Finished(saved))
        assertEquals(ShutterTrigger.RECORDING_STOP, after.lastTrigger)
        assertEquals(1, after.triggerSeq)
    }

    @Test
    fun photoResultsAreNoStopTrigger() {
        val photo = reduce(bound(), CameraAction.CapturePhoto).state
        val after = CameraStateReducer.reduce(photo, CameraEvent.Finished(CameraResult.Saved("content://x/1", CaptureMode.PHOTO)))
        assertEquals(ShutterTrigger.PHOTO, after.lastTrigger)
        assertEquals(1, after.triggerSeq)
    }

    @Test
    fun slowMotionDropsAZoomOutFromTheOtherModes() {
        val r = reduce(bound(zoom = 0.5f), CameraAction.SelectMode(CaptureMode.SLOW_MOTION))
        assertTrue(r.accepted)
        assertEquals(1f, r.state.zoomRatio, 0f)
        assertEquals(ZoomRange(1f, 30f), r.state.zoomRange)
        // Zoom in stays.
        assertEquals(1.5f, reduce(bound(zoom = 1.5f), CameraAction.SelectMode(CaptureMode.SLOW_MOTION)).state.zoomRatio, 0f)
        assertEquals(5f, reduce(bound(zoom = 5f), CameraAction.SelectMode(CaptureMode.SLOW_MOTION)).state.zoomRatio, 0f)
    }

    @Test
    fun zoomEndsAtThirtyBackAndTenFrontAndNeverBeyondTheCamera() {
        fun limits(range: ZoomRange, mode: CaptureMode = CaptureMode.PHOTO, lens: LensFacing = LensFacing.BACK) =
            CameraStateReducer.zoomLimits(range, mode, lens)
        assertEquals(back, limits(back))
        assertEquals(back, limits(ZoomRange(0.5f, 100f)))
        assertEquals(ZoomRange(1f, 8f), limits(ZoomRange(1f, 8f), CaptureMode.VIDEO))
        assertEquals(ZoomRange(0.896f, 10f), limits(ZoomRange(0.896f, 10f), CaptureMode.VIDEO, LensFacing.FRONT))
        assertEquals(ZoomRange(0.896f, 10f), limits(ZoomRange(0.896f, 20f), lens = LensFacing.FRONT))
        // Slow motion starts at 1x but ends like the others.
        assertEquals(ZoomRange(1f, 30f), limits(back, CaptureMode.SLOW_MOTION))
        assertEquals(ZoomRange.FIXED, limits(ZoomRange.FIXED, CaptureMode.SLOW_MOTION))
    }

    @Test
    fun slowMotionStaysAtOrAboveOneXWhateverTheCameraReportsOnBind() {
        val binding = bound(mode = CaptureMode.SLOW_MOTION, zoom = 0.5f).copy(binding = BindingStatus.BINDING)
        val after = CameraStateReducer.reduce(binding, CameraEvent.Bound(back))
        assertEquals(ZoomRange(1f, 30f), after.zoomRange)
        assertEquals(1f, after.zoomRatio, 0f)
        assertEquals(1f, reduce(after, CameraAction.SetZoom(0.5f)).state.zoomRatio, 0f)
        assertEquals(5f, reduce(after, CameraAction.SetZoom(5f)).state.zoomRatio, 0f)
    }

    @Test
    fun otherModesKeepTheFullRangeAfterSlowMotion() {
        val binding = bound(mode = CaptureMode.PHOTO).copy(binding = BindingStatus.BINDING)
        assertEquals(back, CameraStateReducer.reduce(binding, CameraEvent.Bound(back)).zoomRange)
    }

    @Test
    fun bindFailedEventKeepsTypedError() {
        val error = CameraError(CameraErrorCode.BIND_FAILED, "boom")
        val after = CameraStateReducer.reduce(
            bound(mode = CaptureMode.VIDEO, recording = true),
            CameraEvent.BindFailed(error),
        )
        assertEquals(BindingStatus.FAILED, after.binding)
        assertTrue(after.isRecording)
        assertEquals(CameraResult.Failed(error), after.lastResult)
    }

    @Test
    fun finishedEventEndsRecordingAndStoresResult() {
        val saved = CameraResult.Saved("content://x/1", CaptureMode.VIDEO)
        val after = CameraStateReducer.reduce(
            bound(mode = CaptureMode.VIDEO, recording = true),
            CameraEvent.Finished(saved),
        )
        assertFalse(after.isRecording)
        assertEquals(saved, after.lastResult)
    }

    @Test
    fun slowMotionRateInSlowMotionRebinds() {
        val r = reduce(bound(mode = CaptureMode.SLOW_MOTION), CameraAction.SetSlowMotionRate(120))
        assertTrue(r.accepted)
        assertEquals(120, r.state.slowMotionFps)
        assertEquals(BindingStatus.BINDING, r.state.binding)
    }

    @Test
    fun slowMotionRateInOtherModeIsOnlyStored() {
        val r = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.SetSlowMotionRate(120))
        assertTrue(r.accepted)
        assertEquals(120, r.state.slowMotionFps)
        assertEquals(BindingStatus.BOUND, r.state.binding)
    }

    @Test
    fun slowMotionRateNotOfferedIsRejected() {
        val r = reduce(bound(mode = CaptureMode.SLOW_MOTION), CameraAction.SetSlowMotionRate(960))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(r.state))
        assertNull(r.state.slowMotionFps)
    }

    @Test
    fun slowMotionRateWhileRecordingIsRejected() {
        val r = reduce(bound(mode = CaptureMode.SLOW_MOTION, recording = true), CameraAction.SetSlowMotionRate(120))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun sameSlowMotionRateIsIgnored() {
        val state = bound(mode = CaptureMode.SLOW_MOTION).copy(slowMotionFps = 240)
        val r = reduce(state, CameraAction.SetSlowMotionRate(240))
        assertFalse(r.accepted)
        assertEquals(state, r.state)
    }

    // Feature 10: brightness and warmth at the focus ring

    private val exposure = ExposureRange(-12, 12, 1f / 6)

    /** Bound with exposure and warmth on offer, set to [index] and [warmth]. */
    private fun adjusted(mode: CaptureMode = CaptureMode.PHOTO, index: Int = 3, warmth: Float = 0.5f) =
        bound(mode = mode).copy(exposureRange = exposure, exposureEv = index / 6f, warmthAvailable = true, warmth = warmth)

    private fun assertNeutral(state: CameraUiState) {
        assertEquals(0f, state.exposureEv, 0f)
        assertEquals(0f, state.warmth, 0f)
    }

    @Test
    fun exposureIsClampedToTheRangeOfTheBoundSession() {
        val start = adjusted(index = 0)
        assertEquals(5, reduce(start, CameraAction.SetExposure(5)).state.effectiveExposure)
        assertEquals(12, reduce(start, CameraAction.SetExposure(40)).state.effectiveExposure)
        assertEquals(-12, reduce(start, CameraAction.SetExposure(-40)).state.effectiveExposure)
        // The wish is stored in EV, never beyond the slider's two stops.
        assertEquals(2f, reduce(start, CameraAction.SetExposure(12)).state.exposureEv, 1e-6f)
        val wide = start.copy(exposureRange = ExposureRange(-24, 24, 1f / 6))
        assertEquals(2f, reduce(wide, CameraAction.SetExposure(24)).state.exposureEv, 1e-6f)
        assertFalse(reduce(adjusted(index = 12), CameraAction.SetExposure(13)).accepted)
        // At the two stops already, a further step on a wider range changes nothing.
        assertFalse(reduce(wide.copy(exposureEv = 2f), CameraAction.SetExposure(13)).accepted)
    }

    @Test
    fun warmthIsClampedAndNaNRejected() {
        val start = adjusted(warmth = 0f)
        assertEquals(1f, reduce(start, CameraAction.SetWarmth(3f)).state.warmth, 0f)
        assertEquals(-1f, reduce(start, CameraAction.SetWarmth(-3f)).state.warmth, 0f)
        val nan = reduce(start, CameraAction.SetWarmth(Float.NaN))
        assertFalse(nan.accepted)
        assertEquals(CameraErrorCode.INVALID_ARGUMENT, errorCode(nan.state))
    }

    @Test
    fun adjustmentsTheSessionDoesNotOfferAreRejected() {
        val none = bound()
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(none, CameraAction.SetExposure(1)).state))
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(reduce(none, CameraAction.SetWarmth(0.5f)).state))
    }

    @Test
    fun lateSliderMovesOnADeadOrRebindingViewfinderAreSilent() {
        for (binding in listOf(BindingStatus.BINDING, BindingStatus.UNAVAILABLE, BindingStatus.UNBOUND)) {
            val state = adjusted().copy(binding = binding)
            for (action in listOf(CameraAction.SetExposure(1), CameraAction.SetWarmth(0.2f))) {
                val r = reduce(state, action)
                assertFalse(r.accepted)
                assertEquals(state, r.state)
            }
        }
    }

    // #112: the values last, only the reset action (and the sliders) change them

    private fun assertKept(state: CameraUiState) {
        assertEquals(0.5f, state.exposureEv, 1e-6f)
        assertEquals(0.5f, state.warmth, 0f)
    }

    @Test
    fun nextTapKeepsTheAdjustments() {
        val r = reduce(adjusted(), CameraAction.FocusAt(meteringPoint()))
        assertTrue(r.accepted)
        assertKept(r.state)
        // The offer stays, the sliders appear again at the new ring.
        assertEquals(exposure, r.state.exposureRange)
        assertTrue(r.state.warmthAvailable)
    }

    @Test
    fun modeAndLensChangeKeepTheAdjustments() {
        assertKept(reduce(adjusted(), CameraAction.SelectMode(CaptureMode.VIDEO)).state)
        assertKept(reduce(adjusted(), CameraAction.SelectLens(LensFacing.FRONT)).state)
        // Also during a video recording, which goes on with the other lens.
        val recording = adjusted(mode = CaptureMode.VIDEO).copy(isRecording = true)
        assertKept(reduce(recording, CameraAction.SelectLens(LensFacing.FRONT)).state)
    }

    @Test
    fun resetGoesBackToNeutralAndIsSilentWhenAlreadyNeutral() {
        val r = reduce(adjusted(), CameraAction.ResetAdjustments)
        assertTrue(r.accepted)
        assertNeutral(r.state)
        assertEquals(exposure, r.state.exposureRange)
        // Also where the session offers nothing: the wish is reset, not only what is shown.
        assertNeutral(reduce(bound().copy(exposureEv = 0.7f, warmth = -0.5f), CameraAction.ResetAdjustments).state)
        val neutral = adjusted(index = 0, warmth = 0f)
        assertFalse(reduce(neutral, CameraAction.ResetAdjustments).accepted)
    }

    @Test
    fun zoomAndCapturesKeepTheAdjustments() {
        assertKept(reduce(adjusted(), CameraAction.SetZoom(2f)).state)
        val shot = reduce(adjusted(), CameraAction.CapturePhoto).state
        assertKept(CameraStateReducer.reduce(shot, CameraEvent.Finished(CameraResult.Saved("content://p/1", CaptureMode.PHOTO))))
    }

    @Test
    fun aRebindOffersNothingUntilTheNewSessionReportsButKeepsTheWish() {
        val rebinding = reduce(adjusted(), CameraAction.SelectMode(CaptureMode.SLOW_MOTION)).state
        assertNull(rebinding.exposureRange)
        assertFalse(rebinding.warmthAvailable)
        assertKept(rebinding)
        // Nothing goes to the camera while it is not bound: the effective values are neutral.
        assertEquals(0, rebinding.effectiveExposure)
        assertEquals(0f, rebinding.effectiveWarmth, 0f)

        // High speed: brightness only, as the session reports. The wish for warmth stays, but is not applied.
        val bound = CameraStateReducer.reduce(rebinding, CameraEvent.Bound(back, exposure, warmthAvailable = false))
        assertEquals(exposure, bound.exposureRange)
        assertFalse(bound.warmthAvailable)
        assertKept(bound)
        assertEquals(3, bound.effectiveExposure)
        assertEquals(0f, bound.effectiveWarmth, 0f)

        // Back to a session with warmth: the wish applies again.
        val photo = CameraStateReducer.reduce(bound, CameraEvent.Bound(back, exposure, warmthAvailable = true))
        assertEquals(0.5f, photo.effectiveWarmth, 0f)
    }

    @Test
    fun aSessionWithASmallerRangeTakesLessButDoesNotForgetTheWish() {
        val small = ExposureRange(-2, 2, 1f / 2)
        val wish = adjusted(index = 9)
        val bound = CameraStateReducer.reduce(wish, CameraEvent.Bound(back, small, warmthAvailable = true))
        assertEquals(2, bound.effectiveExposure)
        assertEquals(wish.exposureEv, bound.exposureEv, 0f)
        // A session with other steps converts the same EV: 1.5 EV is 3 steps of 1/2.
        val halves = CameraStateReducer.reduce(wish, CameraEvent.Bound(back, ExposureRange(-8, 8, 1f / 2), warmthAvailable = true))
        assertEquals(3, halves.effectiveExposure)
        // Back on the wide camera the wish applies in full again.
        assertEquals(9, CameraStateReducer.reduce(bound, CameraEvent.Bound(back, exposure, warmthAvailable = true)).effectiveExposure)
        // No exposure on offer at all: the wish stays for the next camera, nothing is applied.
        val none = CameraStateReducer.reduce(wish, CameraEvent.Bound(back, exposureRange = null, warmthAvailable = true))
        assertEquals(wish.exposureEv, none.exposureEv, 0f)
        assertEquals(0, none.effectiveExposure)
    }

    @Test
    fun leavingAndRecoveringTheCameraKeepTheWish() {
        val unbound = reduce(adjusted(), CameraAction.UnbindPreview).state
        assertKept(unbound)
        assertNull(unbound.exposureRange)

        val stopped = CameraStateReducer.reduce(adjusted(), CameraEvent.Stopped)
        assertKept(stopped)
        assertEquals(exposure, stopped.exposureRange)

        val dead = CameraStateReducer.reduce(adjusted(), CameraEvent.CameraUnavailable(CameraError(CameraErrorCode.CAMERA_IN_USE)))
        val back = CameraStateReducer.reduce(dead, CameraEvent.CameraRecovered)
        assertKept(back)
        assertEquals(exposure, back.exposureRange)
    }

    @Test
    fun warmthNeedsAPhotoOrVideoSessionWithManualWhiteBalance() {
        val camera = caps.forFacing(LensFacing.BACK)
        assertTrue(CameraStateReducer.warmthSupported(CaptureMode.PHOTO, nightSession = false, camera = camera))
        assertTrue(CameraStateReducer.warmthSupported(CaptureMode.VIDEO, nightSession = false, camera = camera))
        assertTrue(CameraStateReducer.warmthSupported(CaptureMode.TIME_LAPSE, nightSession = false, camera = camera))
        assertFalse(CameraStateReducer.warmthSupported(CaptureMode.SLOW_MOTION, nightSession = false, camera = camera))
        assertFalse(CameraStateReducer.warmthSupported(CaptureMode.PHOTO, nightSession = true, camera = camera))
        assertFalse(
            CameraStateReducer.warmthSupported(CaptureMode.PHOTO, nightSession = false, camera = caps.forFacing(LensFacing.FRONT)),
        )
    }

    // Time lapse

    @Test
    fun timeLapseNeedsVideoOnTheLens() {
        assertTrue(reduce(bound(), CameraAction.SelectMode(CaptureMode.TIME_LAPSE)).accepted)
        val noVideo = caps.copy(cameras = caps.cameras.map { it.copy(supportsTimeLapse = false) })
        val rejected = CameraStateReducer.reduce(bound(), CameraAction.SelectMode(CaptureMode.TIME_LAPSE), noVideo)
        assertFalse(rejected.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(rejected.state))
    }

    @Test
    fun timeLapseIsRejectedBeforeCapabilitiesAreScanned() {
        val r = CameraStateReducer.reduce(bound(), CameraAction.SelectMode(CaptureMode.TIME_LAPSE), CameraCapabilities.NOT_SCANNED)
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun timeLapseFallsBackToVideoOnALensWithout() {
        val backOnly = caps.copy(
            cameras = caps.cameras.map { if (it.facing == LensFacing.FRONT) it.copy(supportsTimeLapse = false) else it },
        )
        val r = CameraStateReducer.reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SelectLens(LensFacing.FRONT), backOnly)
        assertEquals(CaptureMode.VIDEO, r.state.mode)
        assertEquals(CaptureMode.TIME_LAPSE, reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SelectLens(LensFacing.FRONT)).state.mode)
    }

    @Test
    fun lensSwitchWhileAVideoStopsIsBlocked() {
        val stopping = bound(mode = CaptureMode.VIDEO, recording = true).copy(isStopping = true)
        assertFalse(reduce(stopping, CameraAction.SelectLens(LensFacing.FRONT)).accepted)
    }

    @Test
    fun lensSwitchDuringTimeLapseRecordingIsBlocked() {
        val r = reduce(bound(mode = CaptureMode.TIME_LAPSE, recording = true), CameraAction.SelectLens(LensFacing.FRONT))
        assertFalse(r.accepted)
        assertEquals(LensFacing.BACK, r.state.lens)
    }

    @Test
    fun timeLapseDefaultsToFiveTimesAndAuto() {
        assertEquals(5, CameraUiState().timeLapseFactor)
        assertTrue(CameraUiState().timeLapseAuto)
    }

    @Test
    fun timeLapseFactorIsStoredWithoutRebind() {
        val r = reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SetTimeLapseFactor(120))
        assertTrue(r.accepted)
        assertEquals(120, r.state.timeLapseFactor)
        assertFalse(r.state.timeLapseAuto)
        assertEquals(BindingStatus.BOUND, r.state.binding)
        // The fine wheel reaches every integer factor up to 1800x.
        val fine = reduce(r.state, CameraAction.SetTimeLapseFactor(47))
        assertTrue(fine.accepted)
        assertEquals(47, fine.state.timeLapseFactor)
    }

    @Test
    fun timeLapseAutoResolvesToTheDefaultFactor() {
        val manual = reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SetTimeLapseFactor(120)).state
        val auto = reduce(manual, CameraAction.SetTimeLapseAuto)
        assertTrue(auto.accepted)
        assertTrue(auto.state.timeLapseAuto)
        assertEquals(TimeLapse.DEFAULT_FACTOR, auto.state.timeLapseFactor)
        // Picking the resolved value by hand clears Auto; it is no longer ignored.
        val five = reduce(auto.state, CameraAction.SetTimeLapseFactor(5))
        assertTrue(five.accepted)
        assertFalse(five.state.timeLapseAuto)
    }

    @Test
    fun timeLapseFactorOutsideTheRangeIsRejected() {
        for (bad in listOf(0, -1, 1801)) {
            val r = reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SetTimeLapseFactor(bad))
            assertFalse("$bad", r.accepted)
            assertEquals(CameraErrorCode.INVALID_ARGUMENT, errorCode(r.state))
            assertEquals(5, r.state.timeLapseFactor)
        }
        assertTrue(reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SetTimeLapseFactor(1800)).accepted)
    }

    @Test
    fun timeLapseFactorAndAutoAreFixedWhileRecording() {
        val r = reduce(bound(mode = CaptureMode.TIME_LAPSE, recording = true), CameraAction.SetTimeLapseFactor(30))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
        assertEquals(5, r.state.timeLapseFactor)
        val auto = reduce(bound(mode = CaptureMode.TIME_LAPSE, recording = true), CameraAction.SetTimeLapseAuto)
        assertFalse(auto.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(auto.state))
    }

    @Test
    fun timeLapseLengthChoicesAreStoredClampedAndFixedWhileRecording() {
        val film = reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.SetTimeLapseLength(TimeLapseLengthMode.FILM, 15_000))
        assertTrue(film.accepted)
        assertEquals(15_000L, film.state.timeLapseFilmMs)
        val clamped = reduce(film.state, CameraAction.SetTimeLapseLength(TimeLapseLengthMode.RECORDING, 999_000_000L))
        assertTrue(clamped.accepted)
        assertEquals(TimeLapseLength.MAX_RECORDING_MS, clamped.state.timeLapseRecordingMs)
        val mode = reduce(clamped.state, CameraAction.SetTimeLapseLengthMode(TimeLapseLengthMode.FILM))
        assertTrue(mode.accepted)
        assertEquals(TimeLapseLengthMode.FILM, mode.state.timeLapseLengthMode)
        // Unlimited carries no duration.
        assertFalse(reduce(mode.state, CameraAction.SetTimeLapseLength(TimeLapseLengthMode.UNLIMITED, 1_000)).accepted)
        // Fixed at the start of a recording, like the speed.
        val recording = bound(mode = CaptureMode.TIME_LAPSE, recording = true)
        assertFalse(reduce(recording, CameraAction.SetTimeLapseLengthMode(TimeLapseLengthMode.FILM)).accepted)
        assertFalse(reduce(recording, CameraAction.SetTimeLapseLength(TimeLapseLengthMode.FILM, 15_000)).accepted)
    }

    @Test
    fun timeLapseRecordsAndEndsLikeVideo() {
        val started = reduce(bound(mode = CaptureMode.TIME_LAPSE), CameraAction.StartRecording)
        assertTrue(started.accepted)
        assertTrue(started.state.isRecording)
        val saved = CameraResult.Saved("content://clip", CaptureMode.TIME_LAPSE)
        val done = CameraStateReducer.reduce(started.state, CameraEvent.Finished(saved))
        assertFalse(done.isRecording)
        assertEquals(ShutterTrigger.RECORDING_STOP, done.lastTrigger)
        assertEquals(saved, done.lastResult)
    }

    @Test
    fun theCaptureFolderChangesWithoutRebindAlsoWhileRecording() {
        val set = reduce(bound(CaptureMode.VIDEO, recording = true), CameraAction.SetCaptureFolder("Filmchen/2026-12-07"))
        assertTrue(set.accepted)
        assertEquals("Filmchen/2026-12-07", set.state.captureFolder)
        assertEquals(BindingStatus.BOUND, set.state.binding)
        assertNull(reduce(set.state, CameraAction.SetCaptureFolder(null)).state.captureFolder)
        assertEquals(0L, set.state.rejectionSeq)
    }

    @Test
    fun theNightEstimateFollowsTheBoundNightSession() {
        val night = bound().copy(boundNight = true)
        assertEquals(2_400L, CameraStateReducer.reduce(night, CameraEvent.NightEstimate(2_400)).nightEstimateMs)
        // No estimate (or a zero one) shows no seconds; a normal session drops it.
        assertNull(CameraStateReducer.reduce(night, CameraEvent.NightEstimate(0)).nightEstimateMs)
        assertNull(CameraStateReducer.reduce(bound(), CameraEvent.NightEstimate(2_400)).nightEstimateMs)
        // A new binding starts without, the engine asks again.
        val estimated = night.copy(nightEstimateMs = 2_400)
        assertNull(CameraStateReducer.reduce(estimated, CameraEvent.Bound(ZoomRange.FIXED, night = true)).nightEstimateMs)
    }

    @Test
    fun aLensSwitchWaitsForTheRunningPhoto() {
        val night = bound().copy(photosInProgress = 1, nightCaptureRunning = true)
        val r = reduce(night, CameraAction.SelectLens(LensFacing.FRONT))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
        assertEquals(LensFacing.BACK, r.state.lens)
        assertTrue(reduce(bound().copy(photosInProgress = 1), CameraAction.SelectLens(LensFacing.FRONT)).state.lastRejection != null)
    }

    private val frontOnly = caps.copy(cameras = caps.cameras.filter { it.facing == LensFacing.FRONT })

    @Test
    fun aDeviceWithoutBackCameraStartsOnTheFrontOne() {
        val wish = CameraUiState(mode = CaptureMode.SLOW_MOTION, nightMode = true, zoomRatio = 3f)
        val fixed = CameraStateReducer.withExistingLens(wish, frontOnly)
        assertEquals(LensFacing.FRONT, fixed.lens)
        assertEquals(CaptureMode.VIDEO, fixed.mode)
        assertFalse(fixed.nightMode)
        assertEquals(1f, fixed.zoomRatio, 0f)
    }

    @Test
    fun theWishedLensStaysWhereItExistsOrNothingIsKnown() {
        val state = CameraUiState()
        assertEquals(state, CameraStateReducer.withExistingLens(state, caps))
        assertEquals(state, CameraStateReducer.withExistingLens(state, CameraCapabilities.NOT_SCANNED))
        assertEquals(state, CameraStateReducer.withExistingLens(state, caps.copy(cameras = emptyList())))
    }

    @Test
    fun settingsFromABackupAreKeptOnALensThatLacksThem() {
        val onFront = bound(lens = LensFacing.FRONT)
        val r = reduce(onFront, CameraAction.RestoreSettings(LightMode.FLASH, VideoQuality.UHD))
        assertTrue(r.accepted)
        assertEquals(LightMode.FLASH, r.state.settings.light)
        assertEquals(VideoQuality.UHD, r.state.settings.videoQuality)
        assertEquals(BindingStatus.BOUND, r.state.binding)
        // The wish does not force what the lens cannot do: the front still records its best.
        assertEquals(VideoQuality.FHD, CameraStateReducer.videoQuality(r.state, caps.forFacing(LensFacing.FRONT)))
    }

    @Test
    fun settingsFromABackupApplyBeforeTheScanAndTakeANullQuality() {
        val early = CameraUiState().copy(settings = CaptureSettings(videoQuality = VideoQuality.FHD))
        val r = CameraStateReducer.reduce(early, CameraAction.RestoreSettings(LightMode.FLASH, null), CameraCapabilities.NOT_SCANNED)
        assertTrue(r.accepted)
        assertEquals(LightMode.FLASH, r.state.settings.light)
        assertNull(r.state.settings.videoQuality)
    }

    @Test
    fun settingsFromABackupRebindWhenTheQualityOfTheRunningVideoChanges() {
        val video = bound(CaptureMode.VIDEO)
        val r = reduce(video, CameraAction.RestoreSettings(LightMode.AUTO_NIGHT, VideoQuality.HD))
        assertEquals(BindingStatus.BINDING, r.state.binding)
        assertFalse(reduce(video, CameraAction.RestoreSettings(LightMode.AUTO_NIGHT, null)).accepted)
    }

    @Test
    fun settingsFromABackupWaitWhileRecording() {
        val r = reduce(bound(CaptureMode.VIDEO, recording = true), CameraAction.RestoreSettings(LightMode.FLASH, VideoQuality.HD))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun modeSwitchAndStartRecordingWaitWhileAnyPhotoIsInProgress() {
        val savingPhoto = bound(CaptureMode.PHOTO).copy(photosInProgress = 1)
        val switchToVideo = reduce(savingPhoto, CameraAction.SelectMode(CaptureMode.VIDEO))
        assertFalse(switchToVideo.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(switchToVideo.state))

        val startRec = reduce(bound(CaptureMode.VIDEO).copy(photosInProgress = 1), CameraAction.StartRecording)
        assertFalse(startRec.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(startRec.state))
    }

    @Test
    fun aLatePhotoFinishNeverWipesAnActiveRecording() {
        val recordingWithLatePhoto = bound(CaptureMode.VIDEO, recording = true).copy(photosInProgress = 1)
        val after = CameraStateReducer.reduce(
            recordingWithLatePhoto,
            CameraEvent.Finished(CameraResult.Saved("content://photo/1", CaptureMode.PHOTO)),
        )
        assertTrue(after.isRecording)
        assertEquals(0, after.photosInProgress)
    }

    @Test
    fun nonFiniteZoomIsRejected() {
        val r = reduce(bound(), CameraAction.SetZoom(Float.NaN))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.INVALID_ARGUMENT, errorCode(r.state))
        assertEquals(1f, r.state.zoomRatio, 0f)
    }

    @Test
    fun zoomIsIgnoredWhileNightCaptureRuns() {
        val running = bound().copy(boundNight = true, nightCaptureRunning = true, photosInProgress = 1, zoomRatio = 2f)
        val r = reduce(running, CameraAction.SetZoom(5f))
        assertFalse(r.accepted)
        assertEquals(2f, r.state.zoomRatio, 0f)
    }
}
