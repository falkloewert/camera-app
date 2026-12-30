package de.falkloewert.cameraapp.v2

import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.AstroCapture
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.CameraError
import de.falkloewert.cameraapp.core.camera.CameraErrorCode
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.TimeLapse
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.ZoomRange
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.components.ModeBarDefaults
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenStateTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private val granted = LocalState(access = CameraAccess.GRANTED, micAccess = CameraAccess.GRANTED)
    private fun bound(mode: CaptureMode = CaptureMode.PHOTO, recording: Boolean = false) = CameraUiState(
        binding = BindingStatus.BOUND,
        mode = mode,
        zoomRange = ZoomRange(0.5f, 30f),
        isRecording = recording,
    )

    // Lens cue (#297)

    @Test
    fun bindingShowsAlsoWhileRecordingWhereTheShutterStaysOn() {
        assertFalse(buildScreenState(bound(), caps, granted).isBinding)
        assertTrue(buildScreenState(bound().copy(binding = BindingStatus.BINDING), caps, granted).isBinding)
        val clip = buildScreenState(bound(CaptureMode.VIDEO, recording = true).copy(binding = BindingStatus.BINDING), caps, granted)
        assertTrue(clip.isBinding)
        assertTrue(clip.shutterEnabled)
        assertFalse(buildScreenState(bound().copy(binding = BindingStatus.FAILED), caps, granted).isBinding)
    }

    // Permissions

    @Test
    fun grantedWinsOverEverything() {
        assertEquals(CameraAccess.GRANTED, resolveAccess(PermissionCheck(true, true), requestedBefore = true))
    }

    @Test
    fun neverRequestedMeansAsk() {
        assertEquals(CameraAccess.ASK, resolveAccess(PermissionCheck(false, false), requestedBefore = false))
    }

    @Test
    fun deniedWithRationaleMeansRetry() {
        assertEquals(CameraAccess.RETRY, resolveAccess(PermissionCheck(false, true), requestedBefore = true))
    }

    @Test
    fun deniedWithoutRationaleAfterARequestMeansSettings() {
        assertEquals(CameraAccess.SETTINGS, resolveAccess(PermissionCheck(false, false), requestedBefore = true))
    }

    @Test
    fun settingsOpenOnlyWhenTheRetryFromSettingsIsStillDeniedWithoutRationale() {
        assertTrue(opensSettingsAfterRequest(true, PermissionCheck(false, false)))
        // Dialog showed and the user said no once: the system still asks, stay on the explanation screen.
        assertFalse(opensSettingsAfterRequest(true, PermissionCheck(false, true)))
        assertFalse(opensSettingsAfterRequest(true, PermissionCheck(true, false)))
        assertFalse(opensSettingsAfterRequest(false, PermissionCheck(false, false)))
    }

    @Test fun scanNeedsArCoreAndAnIdleRearPhotoModeOutsideProjects() {
        fun offers(engine: CameraUiState, installed: Boolean = true) =
            ScreenMode.SCAN in buildScreenState(engine, caps, granted.copy(scanAvailable = installed)).worldModes
        assertTrue(offers(bound()))
        assertFalse(offers(bound(), installed = false))
        assertFalse(offers(bound().copy(dual = true)))
        assertFalse(offers(bound().copy(lens = LensFacing.FRONT)))
        assertFalse(offers(bound().copy(captureFolder = "Filmchen/1")))
        assertFalse(offers(bound(CaptureMode.VIDEO)))
    }

    @Test fun guidedRequiresRotationAndOpticsAndNeverBypassesFilmchenOrDual() {
        val calibrated = caps.copy(cameras = caps.cameras.map { it.copy(shortTangent = .5) })
        val rotation = granted.copy(hasRotationVector = true)
        fun guided(engine: CameraUiState, sensors: LocalState = rotation, cameras: CameraCapabilities = calibrated) =
            buildScreenState(engine, cameras, sensors).worldModes.filter { it.guided }
        assertEquals(listOf(ScreenMode.PANORAMA, ScreenMode.SPHERE), guided(bound()))
        assertTrue(guided(bound(), granted).isEmpty())
        assertTrue(guided(bound(), cameras = caps).isEmpty())
        assertTrue(guided(bound().copy(dual = true)).isEmpty())
        assertTrue(guided(bound().copy(captureFolder = "Filmchen/1")).isEmpty())
        assertTrue(guided(bound(CaptureMode.VIDEO)).isEmpty())
        assertEquals(ScreenMode.PHOTO, ScreenMode.of(CaptureMode.PHOTO, dual = false))
    }

    // Derived screen state

    @Test
    fun slowMotionIsOfferedOnlyWhenTheLensReportsHighSpeed() {
        val back = buildScreenState(bound(), caps, granted)
        val front = buildScreenState(bound().copy(lens = LensFacing.FRONT), caps, granted)

        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.NIGHT, ScreenMode.ASTRO, ScreenMode.VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE), back.modes)
        assertEquals(listOf(ScreenMode.PHOTO, ScreenMode.VIDEO, ScreenMode.TIME_LAPSE), front.modes)
    }

    @Test
    fun selfieSlowMotionHintIsDisplayOnlyAndRequiresRearSupport() {
        val video = bound(CaptureMode.VIDEO).copy(lens = LensFacing.FRONT)
        val state = buildScreenState(video, caps, granted)
        assertTrue(state.rearOnlySlowMotion)
        assertNull(state.modeOfBarItem(ModeBarDefaults.MODE_SLOW_MOTION))
        val strip = modeBarItems(state.worldModes, "rear only") { it.name }
        assertEquals(listOf("video", "slow_motion", "time_lapse"), strip.map { it.id })
        assertEquals(listOf(null, "rear only", null), strip.map { it.lockReason })
        val both = caps.copy(cameras = caps.cameras.map { it.copy(highSpeed = caps.forFacing(LensFacing.BACK)!!.highSpeed) })
        assertFalse(buildScreenState(video, both, granted).rearOnlySlowMotion)
        val neither = caps.copy(cameras = caps.cameras.map { it.copy(highSpeed = emptyList()) })
        assertFalse(buildScreenState(video, neither, granted).rearOnlySlowMotion)
        assertFalse(buildScreenState(video.copy(mode = CaptureMode.PHOTO), caps, granted).rearOnlySlowMotion)
    }

    @Test
    fun timeLapseIsOfferedOnlyWhenTheLensRecordsVideo() {
        val noVideo = caps.copy(cameras = caps.cameras.map { it.copy(supportsTimeLapse = false) })
        assertFalse(ScreenMode.TIME_LAPSE in buildScreenState(bound(), noVideo, granted).modes)
    }

    @Test
    fun timeLapseChipsOnlyBeforeRecording() {
        val idle = buildScreenState(bound(CaptureMode.TIME_LAPSE).copy(timeLapseFactor = 30.0), caps, granted)
        assertEquals(
            TimeLapse.FACTORS,
            idle.timeLapseFactors,
        )
        assertEquals(30.0, idle.timeLapseFactor)
        val recording = buildScreenState(bound(CaptureMode.TIME_LAPSE, recording = true), caps, granted)
        assertTrue(recording.timeLapseFactors.isEmpty())
        assertEquals(5.0, recording.timeLapseFactor)
        val video = buildScreenState(bound(CaptureMode.VIDEO), caps, granted)
        assertTrue(video.timeLapseFactors.isEmpty())
        assertNull(video.timeLapseFactor)
        assertFalse(buildScreenState(bound(CaptureMode.TIME_LAPSE), caps, granted).showMicHint)
    }

    @Test
    fun timeLapseTimerShowsTheClipLength() {
        assertEquals("02:30 \u2192 00:30", formatTimeLapse(150_000, 5.0))
        assertEquals("1:00:00 \u2192 00:30", formatTimeLapse(3_600_000, 120.0))
        assertEquals("01:12 / 05:00 \u2192 00:02", formatTimeLapse(72_000, 30.0, TimeLapseLimit.Clip(10_000)))
    }

    @Test
    fun shutterStateFollowsModeAndRecording() {
        assertEquals(ShutterButtonState.PhotoIdle, shutterState(CaptureMode.PHOTO, false))
        assertEquals(ShutterButtonState.VideoIdle, shutterState(CaptureMode.VIDEO, false))
        assertEquals(ShutterButtonState.VideoIdle, shutterState(CaptureMode.SLOW_MOTION, false))
        assertEquals(ShutterButtonState.VideoRecording, shutterState(CaptureMode.VIDEO, true))
        assertEquals(ShutterButtonState.VideoRecording, shutterState(CaptureMode.SLOW_MOTION, true))
    }

    @Test
    fun shutterIsEnabledOnlyWhenBoundAndPermitted() {
        assertTrue(buildScreenState(bound(), caps, granted).shutterEnabled)
        assertFalse(buildScreenState(CameraUiState(binding = BindingStatus.BINDING), caps, granted).shutterEnabled)
        assertFalse(buildScreenState(bound(), caps, LocalState(access = CameraAccess.RETRY)).shutterEnabled)
    }

    @Test
    fun runningRecordingStaysStoppableWhenTheCameraDies() {
        val dying = bound(CaptureMode.VIDEO, recording = true).copy(binding = BindingStatus.UNAVAILABLE)

        assertTrue(buildScreenState(dying, caps, granted).shutterEnabled)
        assertFalse(buildScreenState(dying.copy(isRecording = false), caps, granted).shutterEnabled)
        assertFalse(buildScreenState(dying, caps, LocalState(access = CameraAccess.SETTINGS)).shutterEnabled)
    }

    @Test
    fun theLevelLeavesWhileBusy() {
        assertTrue(buildScreenState(bound(), caps, granted).showLevel)
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, granted).showLevel)
        assertFalse(buildScreenState(bound(), caps, granted.copy(countdown = 2)).showLevel)
        assertFalse(buildScreenState(bound().copy(nightCaptureRunning = true), caps, granted).showLevel)
    }

    @Test
    fun holdStillWithRingOnlyWhileANightPhotoIsPending() {
        val night = bound().copy(boundNight = true, photosInProgress = 1, nightCaptureRunning = true, captureProgress = 40)
        val screen = buildScreenState(night, caps, granted)
        assertTrue(screen.holdStill)
        assertEquals(0.4f, screen.captureProgress!!, 0.001f)
        // The shutter stays a white, tappable button so its X cancels the night shot.
        assertEquals(ShutterButtonState.PhotoIdle, screen.shutter)
        assertTrue(screen.shutterEnabled)
        assertNull(buildScreenState(night.copy(captureProgress = null), caps, granted).captureProgress)
        // A normal photo in flight shows nothing extra.
        val normal = buildScreenState(bound().copy(photosInProgress = 1), caps, granted)
        assertFalse(normal.holdStill)
        assertEquals(ShutterButtonState.PhotoIdle, normal.shutter)
    }

    @Test
    fun filmchenHidesDuringRecordingCountdownAndNightPhoto() {
        assertTrue(buildScreenState(bound(), caps, granted).showFilmchen)
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, granted).showFilmchen)
        assertFalse(buildScreenState(bound(), caps, granted.copy(countdown = 3)).showFilmchen)
        assertFalse(buildScreenState(bound().copy(nightCaptureRunning = true), caps, granted).showFilmchen)
    }

    @Test
    fun timerSitsBehindTheArrowInEveryModeAndLeavesWhileBusy() {
        val withTimer = granted.copy(timerSeconds = 5)
        for (capture in CaptureMode.entries) {
            assertEquals("$capture", 5, buildScreenState(bound(capture), caps, withTimer).rail.timer)
        }
        assertNull(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, withTimer).rail.timer)
        assertNull(buildScreenState(bound(CaptureMode.VIDEO), caps, withTimer.copy(countdown = 3)).rail.timer)
    }

    @Test
    fun aLensWithoutNightStillShowsTheCenteredPhotoLabel() {
        val front = buildScreenState(bound().copy(lens = LensFacing.FRONT), caps, granted)
        assertEquals(listOf(ScreenMode.PHOTO), front.worldModes)
        assertTrue(front.modeBarVisible)
    }

    @Test
    fun modeBarAndWorldSwitchLeaveDuringTheCountdown() {
        val idle = buildScreenState(bound(), caps, granted)
        assertTrue(idle.modeBarVisible)
        assertTrue(idle.worldSwitchVisible)
        // #159: a mode change would cancel the self-timer by accident; the shutter cancels it on purpose.
        val counting = buildScreenState(bound(), caps, granted.copy(countdown = 3))
        assertFalse(counting.modeBarVisible)
        assertFalse(counting.worldSwitchVisible)
        assertEquals(3, counting.countdown)
        assertTrue(counting.shutterEnabled)
    }

    @Test
    fun aShortWaitDimsTheBottomControlsARecordingDoesNot() {
        assertFalse(buildScreenState(bound(), caps, granted).dimmed)
        assertTrue(buildScreenState(bound(), caps, granted.copy(countdown = 3)).dimmed)
        assertTrue(buildScreenState(bound().copy(nightCaptureRunning = true), caps, granted).dimmed)
        // A recording lasts: the controls fade away instead.
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, granted).dimmed)
    }

    @Test
    fun dualRingLightButtonLeavesTheRailDuringAPhotoCountdownButNotWhileFilming() {
        val dualCaps = caps.copy(supportsDual = true)
        assertEquals(LightKind.RING, buildScreenState(bound().copy(dual = true), dualCaps, granted).rail.light)
        assertNull(buildScreenState(bound().copy(dual = true), dualCaps, granted.copy(countdown = 3)).rail.light)
        val filming = bound(CaptureMode.VIDEO, recording = true).copy(dual = true)
        assertEquals(LightKind.RING, buildScreenState(filming, dualCaps, granted).rail.light)
    }

    @Test
    fun glyphRotationFollowsSensorAndDisplayRotation() {
        val local = granted.copy(snappedDegrees = 90f, displayRotation = android.view.Surface.ROTATION_270)

        assertEquals(0f, buildScreenState(bound(), caps, local).glyphRotation)
        assertEquals(270f, buildScreenState(bound(), caps, granted.copy(snappedDegrees = 90f)).glyphRotation)
    }

    @Test
    fun lensSwitchNeedsBothLensesScannedAndNoSlowMotionRecording() {
        assertTrue(buildScreenState(bound(), caps, granted).canSwitchLens)
        assertTrue(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, granted).canSwitchLens)
        assertFalse(buildScreenState(bound(CaptureMode.SLOW_MOTION, recording = true), caps, granted).canSwitchLens)
        assertFalse(buildScreenState(bound(), CameraCapabilities.NOT_SCANNED, granted).canSwitchLens)
        val backOnly = caps.copy(cameras = caps.cameras.filter { it.facing == LensFacing.BACK })
        assertFalse(buildScreenState(bound(), backOnly, granted).canSwitchLens)
    }

    @Test
    fun whileFilmingThePhotoTakesTheLensSwitchPlaceAndTheSwitchMovesUp() {
        // #195: before the recording the switch sits right of the shutter, no photo button, nothing in the rail.
        val before = buildScreenState(bound(CaptureMode.VIDEO).copy(boundVideoPhoto = true), caps, granted)
        assertNull(before.videoPhoto)
        assertNull(before.rail.lensSwitch)
        assertTrue(before.canSwitchLens)
        val filming = bound(CaptureMode.VIDEO, recording = true).copy(boundVideoPhoto = true)
        for (state in listOf(filming, filming.copy(isPaused = true), filming.copy(dual = true, boundVideoPhoto = false))) {
            val screen = buildScreenState(state, caps, granted)
            assertEquals("$state", true, screen.videoPhoto)
            // The rail's switch is the lens switch now, the one below never shows while recording (Controls in CameraScreen).
            assertEquals("$state", true, screen.rail.lensSwitch)
            assertTrue(screen.canSwitchLens)
        }
        // Above the light, the pause timer below: the rail lists them in that order (Rail.kt).
        val paused = buildScreenState(filming.copy(isPaused = true), caps, granted)
        assertTrue(paused.rail.light != null && paused.rail.pauseTimer != null)
        // A running photo greys the switch (the rebind waits), a stop greys the photo and takes the switch.
        assertEquals(false, buildScreenState(filming.copy(photosInProgress = 1), caps, granted).rail.lensSwitch)
        val stopping = buildScreenState(filming.copy(isStopping = true), caps, granted)
        assertEquals(false, stopping.videoPhoto)
        assertNull(stopping.rail.lensSwitch)
        // A lens switch binding: the photo waits.
        assertEquals(false, buildScreenState(filming.copy(binding = BindingStatus.BINDING), caps, granted).videoPhoto)
        // A session without the image capture shows no photo button; one lens alone no switch.
        assertNull(buildScreenState(filming.copy(boundVideoPhoto = false), caps, granted).videoPhoto)
        val backOnly = caps.copy(cameras = caps.cameras.filter { it.facing == LensFacing.BACK })
        assertNull(buildScreenState(filming, backOnly, granted).rail.lensSwitch)
        // Slow motion and time lapse: neither, as before.
        for (mode in listOf(CaptureMode.SLOW_MOTION, CaptureMode.TIME_LAPSE)) {
            val screen = buildScreenState(bound(mode, recording = true).copy(boundVideoPhoto = true), caps, granted)
            assertNull("$mode", screen.videoPhoto)
            assertNull("$mode", screen.rail.lensSwitch)
            assertFalse("$mode", screen.canSwitchLens)
        }
        // Photo mode unchanged.
        val photo = buildScreenState(bound(), caps, granted)
        assertNull(photo.videoPhoto)
        assertNull(photo.rail.lensSwitch)
    }

    @Test
    fun noLensSwitchWhileAPhotoIsProcessed() {
        val night = bound().copy(photosInProgress = 1, nightCaptureRunning = true)
        assertFalse(buildScreenState(night, caps, granted).canSwitchLens)
        assertFalse(buildScreenState(bound().copy(photosInProgress = 1), caps, granted).canSwitchLens)
    }

    @Test
    fun zoomChipsComeFromTheCapabilitiesOfTheCurrentLens() {
        val back = buildScreenState(bound(), caps, granted)
        val front = buildScreenState(bound().copy(lens = LensFacing.FRONT), caps, granted)

        assertEquals(listOf(0.5f, 1f, 2f, 5f), back.zoomChips.map { it.ratio })
        assertEquals(listOf(1f, 2f), front.zoomChips.map { it.ratio })
    }

    @Test
    fun slowMotionChipsStartAtOneXEvenOnAWideCamera() {
        val photo = buildScreenState(bound(CaptureMode.PHOTO), caps, granted)
        val slow = buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, granted)

        assertEquals(listOf(0.5f, 1f, 2f, 5f), photo.zoomChips.map { it.ratio })
        assertEquals(listOf(1f, 2f, 5f), slow.zoomChips.map { it.ratio })
        assertEquals(ZoomRange(1f, 30f), slow.zoomRange)
    }

    @Test
    fun frontCameraGetsItsWidestZoomAsAChip() {
        val wideFront = caps.copy(
            cameras = caps.cameras.map {
                if (it.facing == LensFacing.FRONT) it.copy(zoomRange = ZoomRange(0.896f, 10f)) else it
            },
        )

        val state = buildScreenState(bound().copy(lens = LensFacing.FRONT), wideFront, granted)

        assertEquals(listOf(0.9f, 1f, 2f, 5f), state.zoomChips.map { it.ratio })
    }

    @Test
    fun zoomEndsWhereTheBoundSessionEndsButTheScanCountsWhileRebinding() {
        // A session (night, high speed) may take less than the scan: no stop leads past its end.
        val narrow = bound().copy(zoomRange = ZoomRange(1f, 4f))
        assertEquals(ZoomRange(1f, 4f), buildScreenState(narrow, caps, granted).zoomRange)
        assertEquals(listOf(1f, 2f), buildScreenState(narrow, caps, granted).zoomChips.map { it.ratio })
        // The old session says nothing about the camera to come.
        val rebinding = narrow.copy(binding = BindingStatus.BINDING)
        assertEquals(ZoomRange(0.5f, 30f), buildScreenState(rebinding, caps, granted).zoomRange)
    }

    @Test
    fun nightModeHasItsOwnStopsFromTheTapOn() {
        val night = caps.copy(cameras = caps.cameras.map { it.copy(supportsNight = true, nightZoomRange = ZoomRange(1f, 5f)) })
        val rebinding = bound().copy(nightMode = true, binding = BindingStatus.BINDING)

        assertEquals(listOf(1f, 2f, 5f), buildScreenState(rebinding, night, granted).zoomChips.map { it.ratio })
        assertEquals(listOf(0.5f, 1f, 2f, 5f), buildScreenState(rebinding.copy(nightMode = false), night, granted).zoomChips.map { it.ratio })
    }

    @Test
    fun theCameraTurnsIntoTheSeriesThatComesNext() {
        val photo = buildScreenState(bound(), caps, granted)
        val back = checkNotNull(caps.forFacing(LensFacing.BACK)).copy(shortTangent = 0.5)

        val pano = photo.toward(ScreenMode.PANORAMA, back, supportsDual = false)
        assertEquals(listOf(0.5f, 1f), pano.zoomChips.map { it.ratio })
        assertEquals(1f, pano.zoomChips.single { it.active }.ratio)
        assertEquals(ScreenMode.PANORAMA, pano.series)
        assertEquals(setOf(Control.LIGHT), pano.rail.locked?.controls)
        assertFalse(pano.showHelp || pano.showFilmchen || pano.canOpenSettings)
        // One stop only: no pill, as in the series.
        assertTrue(photo.toward(ScreenMode.PANORAMA, back.copy(zoomRange = ZoomRange(1f, 10f)), supportsDual = false).zoomChips.isEmpty())
    }

    @Test
    fun viewfinderShapeFollowsTheMode() {
        assertEquals(3f / 4f, viewfinderAspect(CaptureMode.PHOTO), 0f)
        assertEquals(9f / 16f, viewfinderAspect(CaptureMode.VIDEO), 0f)
        assertEquals(9f / 16f, viewfinderAspect(CaptureMode.SLOW_MOTION), 0f)
        assertEquals(3f / 4f, buildScreenState(bound(), caps, granted).viewfinderAspect, 0f)
        assertEquals(9f / 16f, buildScreenState(bound(CaptureMode.VIDEO), caps, granted).viewfinderAspect, 0f)
    }

    @Test
    fun tapsFocusOnlyWhileTheCameraIsBound() {
        assertTrue(buildScreenState(bound(), caps, granted).canFocus)
        assertTrue(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, granted).canFocus)
        for (binding in listOf(BindingStatus.UNBOUND, BindingStatus.BINDING, BindingStatus.UNAVAILABLE, BindingStatus.FAILED)) {
            assertFalse(buildScreenState(bound().copy(binding = binding), caps, granted).canFocus)
        }
    }

    @Test
    fun zoomChipsFallBackToTheBoundRangeBeforeTheScan() {
        val state = buildScreenState(bound(), CameraCapabilities.NOT_SCANNED, granted)

        assertEquals(4, state.zoomChips.size)
    }

    @Test
    fun micHintOnlyInVideoWithoutMicrophone() {
        val noMic = granted.copy(micAccess = CameraAccess.RETRY)

        assertTrue(buildScreenState(bound(CaptureMode.VIDEO), caps, noMic).showMicHint)
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO), caps, granted).showMicHint)
        assertFalse(buildScreenState(bound(CaptureMode.PHOTO), caps, noMic).showMicHint)
        assertFalse(buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, noMic).showMicHint)
    }

    // Notices and messages

    @Test
    fun cameraInUseIsAViewfinderNoticeNotASnackbar() {
        val state = CameraUiState(
            binding = BindingStatus.UNAVAILABLE,
            cameraError = CameraError(CameraErrorCode.CAMERA_IN_USE),
        )

        assertEquals(ViewfinderNotice.CAMERA_IN_USE, noticeFor(state))
    }

    @Test
    fun everyCameraStateErrorHasANotice() {
        fun notice(code: CameraErrorCode) =
            noticeFor(CameraUiState(binding = BindingStatus.UNAVAILABLE, cameraError = CameraError(code)))

        assertEquals(ViewfinderNotice.CAMERA_IN_USE, notice(CameraErrorCode.MAX_CAMERAS_IN_USE))
        assertEquals(ViewfinderNotice.CAMERA_DISABLED, notice(CameraErrorCode.CAMERA_DISABLED))
        assertEquals(ViewfinderNotice.DO_NOT_DISTURB, notice(CameraErrorCode.DO_NOT_DISTURB))
        assertEquals(ViewfinderNotice.CAMERA_FATAL, notice(CameraErrorCode.CAMERA_FATAL_ERROR))
        assertEquals(ViewfinderNotice.CAMERA_ERROR, notice(CameraErrorCode.CAMERA_ERROR))
    }

    @Test
    fun failedBindIsANoticeWithRetryAndHealthyStatesHaveNone() {
        assertEquals(ViewfinderNotice.BIND_FAILED, noticeFor(CameraUiState(binding = BindingStatus.FAILED)))
        assertNull(noticeFor(CameraUiState(binding = BindingStatus.BOUND)))
        assertNull(noticeFor(CameraUiState(binding = BindingStatus.BINDING)))
        assertNull(noticeFor(CameraUiState(binding = BindingStatus.UNBOUND)))
    }

    @Test
    fun resultsMapToMessagesAndSuccessesStaySilent() {
        fun failed(code: CameraErrorCode) = CameraResult.Failed(CameraError(code))

        assertNull(messageFor(CameraResult.Saved("content://x", CaptureMode.PHOTO)))
        assertEquals(
            MessageKind.RECORDING_INTERRUPTED,
            messageFor(
                CameraResult.Saved(
                    "content://x",
                    CaptureMode.VIDEO,
                    CameraError(CameraErrorCode.RECORDING_INTERRUPTED),
                ),
            ),
        )
        assertEquals(MessageKind.PHOTO_FAILED, messageFor(failed(CameraErrorCode.CAPTURE_FAILED)))
        assertEquals(MessageKind.RECORDING_FAILED, messageFor(failed(CameraErrorCode.RECORDING_FAILED)))
        assertEquals(MessageKind.GENERIC, messageFor(failed(CameraErrorCode.NOT_READY)))
        // A failed bind already shows the notice card.
        assertNull(messageFor(failed(CameraErrorCode.BIND_FAILED)))
        assertNull(messageFor(failed(CameraErrorCode.PERMISSION_MISSING)))
    }

    @Test
    fun rejectionsMapToMessages() {
        assertEquals(MessageKind.NOT_READY, messageFor(CameraError(CameraErrorCode.NOT_READY)))
        assertEquals(MessageKind.UNSUPPORTED, messageFor(CameraError(CameraErrorCode.UNSUPPORTED)))
        assertEquals(MessageKind.GENERIC, messageFor(CameraError(CameraErrorCode.INVALID_ARGUMENT)))
    }

    // Mode bar glue and timer

    @Test
    fun modeBarIdsMatchTheCoreUiPresets() {
        assertEquals(ModeBarDefaults.MODE_PHOTO, ScreenMode.PHOTO.modeBarId())
        assertEquals(ModeBarDefaults.MODE_VIDEO, ScreenMode.VIDEO.modeBarId())
        assertEquals(ModeBarDefaults.MODE_SLOW_MOTION, ScreenMode.SLOW_MOTION.modeBarId())
        assertEquals(ModeBarDefaults.MODE_TIME_LAPSE, ScreenMode.TIME_LAPSE.modeBarId())
        // The acceptance UI walk reads the mode from the id (mode_<id> upper case is the ControlMap name). Dual is no
        // mode of the bar (#125): with it on, photo or video stays marked.
        for (mode in ScreenMode.entries.filterNot { it.dual }) assertEquals(mode.name, mode.modeBarId().uppercase())
        assertEquals(ModeBarDefaults.MODE_PHOTO, ScreenMode.DUAL_PHOTO.modeBarId())
        assertEquals(ModeBarDefaults.MODE_VIDEO, ScreenMode.DUAL_VIDEO.modeBarId())

        // Panorama and 360° are one entry (#335), also where the lens takes only one of them.
        assertEquals(listOf("photo", "panorama"), modeBarItems(listOf(ScreenMode.PHOTO, ScreenMode.PANORAMA, ScreenMode.SPHERE)) { it.name }.map { it.id })
        assertEquals(listOf("photo", "panorama"), modeBarItems(listOf(ScreenMode.PHOTO, ScreenMode.SPHERE)) { it.name }.map { it.id })
        val both = CameraScreenState(worldModes = listOf(ScreenMode.PHOTO, ScreenMode.PANORAMA, ScreenMode.SPHERE))
        assertEquals(ScreenMode.PANORAMA, both.modeOfBarItem("panorama"))
        assertEquals(ScreenMode.SPHERE, both.copy(guidedKind = ScreenMode.SPHERE).modeOfBarItem("panorama"))
        assertEquals(ScreenMode.PHOTO, both.copy(guidedKind = ScreenMode.SPHERE).modeOfBarItem("photo"))
        assertEquals(ScreenMode.SPHERE, both.copy(worldModes = listOf(ScreenMode.SPHERE)).modeOfBarItem("panorama"))
        assertNull(both.copy(worldModes = listOf(ScreenMode.PHOTO)).modeOfBarItem("panorama"))

        val items = modeBarItems(listOf(ScreenMode.PHOTO, ScreenMode.VIDEO)) { it.name }
        assertEquals(listOf("PHOTO", "VIDEO"), items.map { it.label })
        assertEquals(listOf(ModeBarDefaults.MODE_PHOTO, ModeBarDefaults.MODE_VIDEO), items.map { it.id })
    }

    @Test
    fun elapsedTimeIsFormattedAsMinutesAndSeconds() {
        assertEquals("00:00", formatElapsed(0))
        assertEquals("00:09", formatElapsed(9_999))
        assertEquals("01:05", formatElapsed(65_000))
        assertEquals("59:59", formatElapsed(3_599_000))
        assertEquals("1:00:00", formatElapsed(3_600_000))
        assertEquals("00:00", formatElapsed(-5))
    }

    @Test
    fun capabilitiesWithoutSlowMotionOnBothLensesNeverOfferIt() {
        val noHighSpeed = CameraCapabilities(
            cameras = listOf(
                CameraCapability("0", LensFacing.BACK, ZoomRange(1f, 8f)),
                CameraCapability("1", LensFacing.FRONT, ZoomRange(1f, 2f)),
            ),
            isScanned = true,
        )

        assertEquals(
            listOf(ScreenMode.PHOTO, ScreenMode.VIDEO),
            buildScreenState(bound(), noHighSpeed, granted).modes,
        )
    }

    @Test
    fun slowMotionRatesOnlyInSlowMotionBeforeRecording() {
        val slow = buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, granted)
        assertEquals(
            listOf(SlowMotionRateChip(120, 4, active = true), SlowMotionRateChip(240, 8, active = false)),
            slow.slowMotionRates,
        )
        assertTrue(buildScreenState(bound(CaptureMode.VIDEO), caps, granted).slowMotionRates.isEmpty())
        assertTrue(buildScreenState(bound(CaptureMode.SLOW_MOTION, recording = true), caps, granted).slowMotionRates.isEmpty())
    }

    @Test
    fun chosenSlowMotionRateIsActiveAndASingleRateIsNoChoice() {
        val chosen = bound(CaptureMode.SLOW_MOTION).copy(slowMotionFps = 120)
        assertEquals(listOf(true, false), slowMotionRateChips(chosen, listOf(120, 240)).map { it.active })
        val fallback = chosen.copy(boundSlowMotionFps = 240)
        assertEquals(listOf(false, true), slowMotionRateChips(fallback, listOf(120, 240)).map { it.active })
        assertTrue(slowMotionRateChips(bound(CaptureMode.SLOW_MOTION), listOf(30, 240)).isEmpty())
    }

    @Test
    fun badgeIsOutWhileNeutralAndShowsEvAndWarmthOtherwise() {
        val range = ExposureRange(-12, 12, 1f / 3)
        val neutral = bound().copy(exposureRange = range, warmthAvailable = true)
        assertNull(adjustmentBadge(neutral))
        assertEquals(AdjustmentBadge(1f, null), adjustmentBadge(neutral.copy(exposureEv = 1f)))
        assertEquals(AdjustmentBadge(null, 0.5f), adjustmentBadge(neutral.copy(warmth = 0.5f)))
        assertEquals(AdjustmentBadge(-1f, 0.5f), adjustmentBadge(neutral.copy(exposureEv = -1f, warmth = 0.5f)))
        // A session without warm/cold (slow motion, night) takes no shift, so the badge does not claim one.
        assertNull(adjustmentBadge(neutral.copy(warmthAvailable = false, warmth = 0.5f)))
        // Nothing bound yet: nothing in effect.
        assertNull(adjustmentBadge(CameraUiState(exposureEv = 1f, warmth = 0.5f)))
    }

    @Test
    fun exposureSliderSpansAtMostTwoStopsEitherWay() {
        // Pixel 9 Pro: ±4 EV in 1/6 steps.
        assertEquals(ExposureSlider(3, -12, 12), exposureSlider(3, ExposureRange(-24, 24, 1f / 6)))
        // A smaller range stays as reported.
        assertEquals(ExposureSlider(0, -2, 6), exposureSlider(0, ExposureRange(-2, 6, 1f / 3)))
    }

    @Test
    fun theNightPillShowsInAutoNightOnlyInTheDarkAndAlwaysInNightMode() {
        fun pill(engine: CameraUiState) = buildScreenState(engine, caps, granted).nightPill
        val autoNight = bound().copy(boundNight = true, nightEstimateMs = 2_600)
        assertEquals(NightPillState(seconds = 3, tap = NightPillTap.OPEN_PANEL, auto = true), pill(autoNight))
        // Bright: the photo session runs normal, no pill.
        assertNull(pill(bound()))
        // Night mode shows it also before the night session is bound, then without seconds; its tap opens the sheet at once.
        assertEquals(NightPillState(seconds = 3, tap = NightPillTap.OPEN_PANEL, auto = false), pill(autoNight.copy(nightMode = true)))
        assertEquals(NightPillState(seconds = null, tap = NightPillTap.OPEN_PANEL, auto = false), pill(autoNight.copy(nightMode = true, binding = BindingStatus.BINDING)))
        // Without an estimate only the moon; at least 1 s. With auto night wished off there is no auto-night pill.
        assertEquals(NightPillState(seconds = null, tap = NightPillTap.OPEN_PANEL, auto = true), pill(autoNight.copy(nightEstimateMs = null)))
        assertNull(pill(autoNight.copy(settings = CaptureSettings(light = LightMode.OFF))))
        assertEquals(1, pill(autoNight.copy(nightEstimateMs = 200))?.seconds)
        // During the shot it leaves (its tap would change the mode); video and dual have none.
        assertNull(pill(autoNight.copy(nightCaptureRunning = true, photosInProgress = 1)))
        assertNull(pill(autoNight.copy(mode = CaptureMode.VIDEO)))
        assertNull(pill(autoNight.copy(dual = true)))
    }

    @Test
    fun viewfinderAspectAdaptsToLandscapeWindow() {
        assertEquals(3f / 4f, viewfinderAspectForWindow(3f / 4f, landscapeWindow = false), 1e-4f)
        assertEquals(4f / 3f, viewfinderAspectForWindow(3f / 4f, landscapeWindow = true), 1e-4f)
        assertEquals(16f / 9f, viewfinderAspectForWindow(9f / 16f, landscapeWindow = true), 1e-4f)
    }

    @Test
    fun redShutterCarriesTheModeSymbolOnlyInIdleSlowMotionAndTimeLapse() {
        fun glyph(mode: CaptureMode, recording: Boolean = false, astro: Boolean = false) =
            buildScreenState(bound(mode, recording).copy(astroMode = astro), caps, granted).shutterModeGlyph()
        assertEquals(CoreUiR.drawable.ic_shutter_slow_motion, glyph(CaptureMode.SLOW_MOTION))
        assertEquals(CoreUiR.drawable.ic_shutter_time_lapse, glyph(CaptureMode.TIME_LAPSE))
        assertNull(glyph(CaptureMode.VIDEO))
        assertNull(glyph(CaptureMode.PHOTO))
        assertNull(glyph(CaptureMode.PHOTO, astro = true))
        for (mode in listOf(CaptureMode.SLOW_MOTION, CaptureMode.TIME_LAPSE)) assertNull(glyph(mode, recording = true))
    }

    @Test
    fun zoomChipsHideDuringNightCapture() {
        val idle = buildScreenState(bound().copy(boundNight = true), caps, granted)
        assertTrue(idle.zoomChips.isNotEmpty())
        val capturing = buildScreenState(bound().copy(boundNight = true, nightCaptureRunning = true, photosInProgress = 1), caps, granted)
        assertTrue(capturing.zoomChips.isEmpty())
    }

    @Test
    fun thePauseTimerShowsOnlyInAPauseWithoutCountdownAndItsCountdownDimsNothing() {
        val paused = bound(CaptureMode.VIDEO, recording = true).copy(isPaused = true)
        val timer = granted.copy(pauseTimerSeconds = 5)
        assertEquals(5, buildScreenState(paused, caps, timer).rail.pauseTimer)
        assertNull(buildScreenState(bound(CaptureMode.VIDEO, recording = true), caps, timer).rail.pauseTimer)
        assertNull(buildScreenState(paused.copy(isStopping = true), caps, timer).rail.pauseTimer)
        val counting = buildScreenState(paused, caps, timer.copy(countdown = 5))
        assertNull(counting.rail.pauseTimer)
        assertFalse(counting.dimmed)
        assertTrue(buildScreenState(bound(CaptureMode.VIDEO), caps, granted.copy(countdown = 3)).dimmed)
    }

    @Test
    fun theVideoCountdownTakesTheChipsAndTheMicHint() {
        val counting = granted.copy(countdown = 3)
        val noMic = granted.copy(micAccess = CameraAccess.ASK)
        assertTrue(buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, granted).slowMotionRates.isNotEmpty())
        assertTrue(buildScreenState(bound(CaptureMode.SLOW_MOTION), caps, counting).slowMotionRates.isEmpty())
        assertTrue(buildScreenState(bound(CaptureMode.TIME_LAPSE), caps, granted).timeLapseFactors.isNotEmpty())
        assertTrue(buildScreenState(bound(CaptureMode.TIME_LAPSE), caps, counting).timeLapseFactors.isEmpty())
        assertTrue(buildScreenState(bound(CaptureMode.VIDEO), caps, noMic).showMicHint)
        assertFalse(buildScreenState(bound(CaptureMode.VIDEO), caps, noMic.copy(countdown = 3)).showMicHint)
    }

    @Test
    fun astroModeHidesTheControlsAndShowsTheStopShutterAfterTheFirstFrame() {
        val idle = buildScreenState(bound().copy(astroMode = true), caps, granted)
        assertEquals(ScreenMode.ASTRO, idle.screenMode)
        assertEquals(NightSetting.ASTRO, idle.nightChoice)
        assertEquals(true, idle.nightPill?.astro)
        assertFalse(idle.canFocus)
        assertTrue(idle.nightPill != null)
        assertEquals(NightSetting.ASTRO, idle.nightChoice)

        val waiting = buildScreenState(bound().copy(astroMode = true), caps, granted.copy(astroStage = AstroStage.WAITING))
        assertTrue(waiting.astroWaiting)
        assertFalse(waiting.worldSwitchVisible)
        assertFalse(waiting.modeBarVisible)
        assertTrue(waiting.zoomChips.isEmpty())
        assertTrue(waiting.shutterEnabled)

        val countdown = buildScreenState(
            bound().copy(astroMode = true),
            caps,
            granted.copy(astroStage = AstroStage.COUNTDOWN, astroCountdown = 2),
        )
        assertEquals(2, countdown.astroCountdown)
        assertTrue(countdown.astroRunning)

        val exposing = buildScreenState(
            bound().copy(astroMode = true, astroCapture = AstroCapture(elapsedMs = 1_000, totalMs = 60_000, framesDone = 1)),
            caps,
            granted,
        )
        assertEquals(ShutterButtonState.PhotoStop, exposing.shutter)
        assertTrue(exposing.astroRunning)
        assertEquals(AstroNotice.Tip(0), exposing.astroNotice)
        assertFalse(exposing.worldSwitchVisible)
        assertFalse(exposing.showFilmchen)
        assertNull(exposing.nightPill)
        assertEquals(1f / 60f, exposing.astroCapture!!.progress, 0.001f)

        val firstFramePending = buildScreenState(
            bound().copy(astroMode = true, astroCapture = AstroCapture(elapsedMs = 500, totalMs = 60_000, framesDone = 0)),
            caps,
            granted,
        )
        assertEquals(ShutterButtonState.PhotoIdle, firstFramePending.shutter)
        assertNull(firstFramePending.astroNotice)
        assertNull(buildScreenState(bound().copy(astroMode = true), caps, granted.copy(astroStage = AstroStage.WAITING)).astroNotice)
    }

    @Test
    fun astroTimerCountsDownAsMinutesAndSeconds() {
        assertEquals("4:00", formatAstroRemaining(0, 240_000))
        assertEquals("3:59", formatAstroRemaining(1_001, 240_000))
        assertEquals("0:10", formatAstroRemaining(0, 10_000))
        assertEquals("0:09", formatAstroRemaining(1_000, 10_000))
        assertEquals("0:01", formatAstroRemaining(9_001, 10_000))
        assertEquals("0:00", formatAstroRemaining(10_000, 10_000))
        assertEquals("0:00", formatAstroRemaining(60_000, 10_000))
        assertEquals(239, astroRemainingSeconds(1_001, 240_000))
        assertEquals(0, astroRemainingSeconds(60_000, 10_000))
        assertEquals("00:00", formatElapsed(0))
    }

    @Test
    fun theBigAstroTimerFitsNarrowViewfinders() {
        assertEquals(176.dp, astroTimerSize(427.dp))
        assertEquals(176.dp, astroTimerSize(360.dp))
        assertEquals(160.dp, astroTimerSize(320.dp))
    }

    @Test
    fun astroTipsRotateWithPauses() {
        assertEquals(0, astroTipSlot(0))
        assertEquals(0, astroTipSlot(4_999))
        assertNull(astroTipSlot(5_000))
        assertNull(astroTipSlot(6_999))
        assertEquals(1, astroTipSlot(7_000))
        assertEquals(2, astroTipSlot(14_000))
        assertEquals(5, astroTipSlot(35_000))
        assertEquals(6, astroTipSlot(42_000))
        assertNull(astroTipSlot(12_000))
    }
}
