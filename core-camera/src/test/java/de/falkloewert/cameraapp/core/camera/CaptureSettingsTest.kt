package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings sheet actions of [CameraStateReducer]: photo frame, light, video quality, torch. */
class CaptureSettingsTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES

    private fun bound(
        mode: CaptureMode = CaptureMode.PHOTO,
        lens: LensFacing = LensFacing.BACK,
        recording: Boolean = false,
        settings: CaptureSettings = CaptureSettings(),
        torch: Boolean = false,
    ) = CameraUiState(
        binding = BindingStatus.BOUND,
        lens = lens,
        mode = mode,
        zoomRange = ZoomRange(0.5f, 30f),
        isRecording = recording,
        settings = settings,
        torch = torch,
    )

    private fun reduce(state: CameraUiState, action: CameraAction, c: CameraCapabilities = caps) =
        CameraStateReducer.reduce(state, action, c)

    private fun errorCode(state: CameraUiState) = state.lastRejection!!.code

    // Photo frame

    @Test
    fun photoAspectRebindsInPhotoMode() {
        val r = reduce(bound(), CameraAction.SetPhotoAspect(PhotoAspect.RATIO_16_9))
        assertTrue(r.accepted)
        assertEquals(PhotoAspect.RATIO_16_9, r.state.settings.photoAspect)
        assertEquals(BindingStatus.BINDING, r.state.binding)
    }

    @Test
    fun aNewFrameWishDropsTheFrameOfTheOldSession() {
        val fellBack = bound(settings = CaptureSettings(photoAspect = PhotoAspect.RATIO_16_9)).copy(boundPhotoAspect = PhotoAspect.RATIO_4_3)
        assertNull(reduce(fellBack, CameraAction.SetPhotoAspect(PhotoAspect.RATIO_4_3)).state.boundPhotoAspect)
        // Any other rebind keeps it, so the viewfinder does not jump.
        assertEquals(PhotoAspect.RATIO_4_3, reduce(fellBack, CameraAction.SetSceneDark(true)).state.boundPhotoAspect)
    }

    @Test
    fun boundReportsWhetherNightRuns() {
        val binding = bound().copy(binding = BindingStatus.BINDING, sceneDark = true)
        assertTrue(CameraStateReducer.reduce(binding, CameraEvent.Bound(ZoomRange(1f, 4f), night = true)).boundNight)
        assertFalse(CameraStateReducer.reduce(binding, CameraEvent.Bound(ZoomRange(1f, 4f), night = false)).boundNight)
    }

    @Test
    fun photoAspectInVideoIsOnlyStored() {
        val r = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.SetPhotoAspect(PhotoAspect.RATIO_16_9))
        assertTrue(r.accepted)
        assertEquals(BindingStatus.BOUND, r.state.binding)
    }

    @Test
    fun photoAspectWaitsForAPendingPhoto() {
        // A rebind would fail the night shot that is still being processed.
        val pending = bound().copy(photosInProgress = 1, nightCaptureRunning = true)
        val r = reduce(pending, CameraAction.SetPhotoAspect(PhotoAspect.RATIO_16_9))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
        assertEquals(PhotoAspect.RATIO_4_3, r.state.settings.photoAspect)
    }

    @Test
    fun boundReportsTheFrameTheSessionDelivers() {
        val wanted = bound(settings = CaptureSettings(photoAspect = PhotoAspect.RATIO_16_9)).copy(binding = BindingStatus.BINDING)
        val after = CameraStateReducer.reduce(wanted, CameraEvent.Bound(ZoomRange(1f, 4f), photoAspect = PhotoAspect.RATIO_4_3))
        assertEquals(PhotoAspect.RATIO_4_3, after.boundPhotoAspect)
        assertEquals(PhotoAspect.RATIO_16_9, after.settings.photoAspect)
    }

    // Flash

    @Test
    fun flashIsChosenWithoutRebind() {
        val r = reduce(bound(), CameraAction.SetLight(LightMode.FLASH))
        assertTrue(r.accepted)
        assertEquals(BindingStatus.BOUND, r.state.binding)
        assertTrue(CameraStateReducer.flashActive(r.state, caps, nightSession = false))
        assertFalse(CameraStateReducer.flashActive(bound(), caps, nightSession = false))
    }

    @Test
    fun aNightSessionNeverFlashes() {
        // While a rebind from night to flash runs, the bound night session must not fire it.
        val state = bound(settings = CaptureSettings(light = LightMode.FLASH))
        assertFalse(CameraStateReducer.flashActive(state, caps, nightSession = true))
        assertTrue(CameraStateReducer.flashActive(state, caps, nightSession = false))
    }

    @Test
    fun flashOnlyFlashesPhotosOnALensWithFlash() {
        val wish = CaptureSettings(light = LightMode.FLASH)
        assertFalse(CameraStateReducer.flashActive(bound(mode = CaptureMode.VIDEO, settings = wish), caps, false))
        // The wish stays for the way back to the back camera.
        val front = reduce(bound(settings = wish), CameraAction.SelectLens(LensFacing.FRONT)).state
        assertEquals(LightMode.FLASH, front.settings.light)
        assertFalse(CameraStateReducer.flashActive(front, caps, false))
    }

    // Video quality

    @Test
    fun videoQualityDefaultsToTheHighestOfTheLens() {
        assertNull(CaptureSettings().videoQuality)
        assertEquals(VideoQuality.UHD, CameraStateReducer.videoQuality(bound(), caps.forFacing(LensFacing.BACK)))
        assertEquals(VideoQuality.FHD, CameraStateReducer.videoQuality(bound(), caps.forFacing(LensFacing.FRONT)))
    }

    @Test
    fun videoQualityRebindsInVideoAndTimeLapse() {
        for (mode in listOf(CaptureMode.VIDEO, CaptureMode.TIME_LAPSE)) {
            val r = reduce(bound(mode = mode), CameraAction.SetVideoQuality(VideoQuality.FHD))
            assertTrue(r.accepted)
            assertEquals(VideoQuality.FHD, r.state.settings.videoQuality)
            assertEquals("$mode", BindingStatus.BINDING, r.state.binding)
        }
        // Slow motion records its own high-speed quality, photo none.
        for (mode in listOf(CaptureMode.SLOW_MOTION, CaptureMode.PHOTO)) {
            assertEquals("$mode", BindingStatus.BOUND, reduce(bound(mode = mode), CameraAction.SetVideoQuality(VideoQuality.FHD)).state.binding)
        }
    }

    @Test
    fun choosingTheQualityAlreadyRecordedNeedsNoRebind() {
        val r = reduce(bound(mode = CaptureMode.VIDEO), CameraAction.SetVideoQuality(VideoQuality.UHD))
        assertTrue(r.accepted)
        assertEquals(BindingStatus.BOUND, r.state.binding)
    }

    @Test
    fun videoQualityIsFixedWhileRecording() {
        val r = reduce(bound(mode = CaptureMode.VIDEO, recording = true), CameraAction.SetVideoQuality(VideoQuality.FHD))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.NOT_READY, errorCode(r.state))
    }

    @Test
    fun videoQualityMustBeOfferedByTheLens() {
        val r = reduce(bound(mode = CaptureMode.VIDEO, lens = LensFacing.FRONT), CameraAction.SetVideoQuality(VideoQuality.UHD))
        assertFalse(r.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, errorCode(r.state))
        assertEquals(CameraErrorCode.NOT_READY, errorCode(reduce(bound(), CameraAction.SetVideoQuality(VideoQuality.FHD), CameraCapabilities.NOT_SCANNED).state))
    }

    @Test
    fun aWishTheOtherLensLacksFallsBackThereAndStays() {
        val uhd = bound(mode = CaptureMode.VIDEO, settings = CaptureSettings(videoQuality = VideoQuality.UHD))
        val front = reduce(uhd, CameraAction.SelectLens(LensFacing.FRONT)).state
        assertEquals(VideoQuality.FHD, CameraStateReducer.videoQuality(front, caps.forFacing(LensFacing.FRONT)))
        assertEquals(VideoQuality.UHD, front.settings.videoQuality)
    }

    // Torch

    @Test
    fun torchShinesInTheVideoModesOnly() {
        for (mode in CaptureMode.entries) {
            val r = reduce(bound(mode = mode), CameraAction.SetTorch(true))
            assertTrue(r.accepted)
            assertEquals("$mode", mode != CaptureMode.PHOTO, CameraStateReducer.torchActive(r.state, caps))
        }
    }

    @Test
    fun torchCanBeSwitchedWhileRecording() {
        val r = reduce(bound(mode = CaptureMode.VIDEO, recording = true), CameraAction.SetTorch(true))
        assertTrue(r.accepted)
        assertTrue(CameraStateReducer.torchActive(r.state, caps))
    }

    @Test
    fun theFrontLensLightsWithTheScreenNotTheTorch() {
        // Photo too: a steady ring light instead of a flash that blinds (Falk 2026-12-11).
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            val r = reduce(bound(mode = mode, lens = LensFacing.FRONT), CameraAction.SetTorch(true))
            assertTrue("$mode", r.accepted)
            assertFalse("$mode", CameraStateReducer.torchActive(r.state, caps))
            assertTrue("$mode", CameraStateReducer.ringLightActive(r.state))
        }
        assertFalse(CameraStateReducer.ringLightActive(bound(mode = CaptureMode.VIDEO, torch = true)))
    }

    @Test
    fun dualLightsTheBubbleWithARingAndTheBackFrameWithTheTorch() {
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            val dual = reduce(bound(mode = mode).copy(dual = true), CameraAction.SetTorch(true)).state
            assertTrue("$mode", CameraStateReducer.ringLightActive(dual))
            assertTrue("$mode", CameraStateReducer.torchActive(dual, caps))
            // The front camera in the frame: only the ring, CameraX gives no control of the bubble's back camera.
            val frontFrame = dual.copy(lens = LensFacing.FRONT)
            assertTrue("$mode", CameraStateReducer.ringLightActive(frontFrame))
            assertFalse("$mode", CameraStateReducer.torchActive(frontFrame, caps))
        }
        // Without dual a photo has the flash, not the torch.
        assertFalse(CameraStateReducer.torchActive(bound(torch = true), caps))
    }

    @Test
    fun torchGoesDarkOnTheFrontLensAndComesBackOnTheBack() {
        // Lens switch during a video recording: the clip goes on, the light follows the lens.
        val on = bound(mode = CaptureMode.VIDEO, recording = true, torch = true)
        val front = reduce(on, CameraAction.SelectLens(LensFacing.FRONT)).state.let {
            CameraStateReducer.reduce(it, CameraEvent.Bound(ZoomRange(1f, 4f)))
        }
        assertFalse(CameraStateReducer.torchActive(front, caps))
        val back = reduce(front, CameraAction.SelectLens(LensFacing.BACK)).state.let {
            CameraStateReducer.reduce(it, CameraEvent.Bound(ZoomRange(0.5f, 30f)))
        }
        assertTrue(CameraStateReducer.torchActive(back, caps))
    }

    @Test
    fun torchIsDarkWhileNothingIsBound() {
        val binding = bound(mode = CaptureMode.VIDEO, torch = true).copy(binding = BindingStatus.BINDING)
        assertFalse(CameraStateReducer.torchActive(binding, caps))
    }

    @Test
    fun leavingTheAppSwitchesTheTorchOff() {
        val after = CameraStateReducer.reduce(bound(mode = CaptureMode.VIDEO, torch = true), CameraEvent.Stopped)
        assertFalse(after.torch)
    }

    @Test
    fun torchSurvivesACameraErrorAndShinesAfterRecovery() {
        val unavailable = CameraStateReducer.reduce(
            bound(mode = CaptureMode.VIDEO, torch = true),
            CameraEvent.CameraUnavailable(CameraError(CameraErrorCode.CAMERA_IN_USE)),
        )
        assertFalse(CameraStateReducer.torchActive(unavailable, caps))
        assertTrue(CameraStateReducer.torchActive(CameraStateReducer.reduce(unavailable, CameraEvent.CameraRecovered), caps))
    }
}
