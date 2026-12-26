package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.FpsRange
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedProfile
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.PhotoSize
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BindPlanTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private val state = CameraUiState(binding = BindingStatus.BOUND)

    private fun plan(
        s: CameraUiState = state,
        c: CameraCapabilities = caps,
        attachment: Int = 1,
        extensions: Boolean = true,
        nightFailed: Set<LensFacing> = emptySet(),
        ultraHdrFailed: Set<LensFacing> = emptySet(),
        videoPhotoFailed: Set<LensFacing> = emptySet(),
    ) = bindPlan(s, c, attachment, extensions, nightFailed, ultraHdrFailed, videoPhotoFailed)

    @Test
    fun photoPlanDescribesTheSession() {
        val p = plan()
        assertEquals(1, p.attachment)
        assertEquals(LensFacing.BACK, p.lens)
        assertEquals(CaptureMode.PHOTO, p.mode)
        assertFalse(p.dual)
        assertFalse(p.recording)
        assertFalse(p.night)
        assertFalse(p.ultraHdr)
        assertEquals(PhotoAspect.RATIO_4_3, p.photoAspect)
        assertEquals(null, p.videoQuality)
        assertEquals(null, p.slowMotionFps)
        assertEquals(emptyList<HighSpeedProfile>(), p.slowMotionProfiles)
        assertFalse(p.videoPhoto)
        assertTrue(p.watchWhiteBalance)
        assertEquals(null, p.scanError)
    }

    @Test
    fun theSmallPhotoSizeOnlyShapesTheNormalPhotoSession() {
        val small = state.copy(settings = state.settings.copy(photoResolution = PhotoResolution.SAVING))
        assertEquals(PhotoSize(3264, 2448), plan(small).photoSize)
        assertEquals(null, plan().photoSize)
        // Night (chosen or auto in the dark), astro, dual and video take their own sizes.
        assertEquals(null, plan(small.copy(nightMode = true)).photoSize)
        assertEquals(null, plan(small.copy(sceneDark = true)).photoSize)
        assertEquals(null, plan(small.copy(astroMode = true)).photoSize)
        assertEquals(null, plan(small.copy(dual = true)).photoSize)
        assertEquals(null, plan(small.copy(mode = CaptureMode.VIDEO)).photoSize)
        // A lens whose night bind failed takes the normal session, and that one gets the wish again.
        assertEquals(PhotoSize(3264, 2448), plan(small.copy(sceneDark = true), nightFailed = setOf(LensFacing.BACK)).photoSize)
    }

    @Test
    fun choosingTheSizeRebindsOnlyWhereItActs() {
        fun choose(s: CameraUiState) = CameraStateReducer.reduce(s, CameraAction.SetPhotoResolution(PhotoResolution.SAVING), caps).state
        assertEquals(BindingStatus.BINDING, choose(state).binding)
        // Auto night in the dark: the wish is kept, the running night session is not rebuilt.
        val dark = choose(state.copy(sceneDark = true))
        assertEquals(BindingStatus.BOUND, dark.binding)
        assertEquals(PhotoResolution.SAVING, dark.settings.photoResolution)
        val busy = choose(state.copy(photosInProgress = 1))
        assertEquals(PhotoResolution.FULL, busy.settings.photoResolution)
    }

    @Test
    fun stateThatDoesNotChangeTheSessionKeepsThePlan() {
        val adjusted = state.copy(
            zoomRatio = 5f,
            exposureEv = 1.5f,
            warmth = 0.5f,
            torch = true,
            captureFolder = "Filmchen/2026-12-17",
            targetRotation = 1,
            sceneDark = true,
            settings = state.settings.copy(
                light = LightMode.OFF,
                bubbleSize = BubbleSize.LARGE,
                bubbleStyle = BubbleStyle.ROUNDED,
                bubbleLooks = setOf(BubbleStyle.ROUNDED),
                bubbleBorderColor = BubbleBorderColor.BLUE,
            ),
            bubbleCorner = BubbleCorner.BOTTOM_RIGHT,
        )
        assertEquals(plan(), plan(adjusted))
    }

    @Test
    fun nightChangesThePlanOnlyWhenTheSessionActuallyUsesNight() {
        val darkAuto = state.copy(sceneDark = true)
        assertTrue(plan(darkAuto).night)
        // Light off in a dark scene: the night session does not change, so a light reading must not rebind.
        val darkOff = darkAuto.copy(settings = darkAuto.settings.copy(light = LightMode.OFF))
        assertFalse(plan(darkOff).night)
        assertFalse(plan(darkOff.copy(sceneDark = false)).night)
        // Night mode on: always night.
        assertTrue(plan(state.copy(nightMode = true)).night)
        // Refused night or missing extension manager: normal photo session.
        assertFalse(plan(darkAuto, nightFailed = setOf(LensFacing.BACK)).night)
        assertFalse(plan(darkAuto, extensions = false).night)
    }

    @Test
    fun lensModeAndDualChangeThePlan() {
        assertNotEquals(plan(), plan(state.copy(lens = LensFacing.FRONT)))
        assertNotEquals(plan(), plan(state.copy(mode = CaptureMode.VIDEO)))
        assertNotEquals(plan(), plan(state.copy(dual = true)))
        assertNotEquals(plan(), plan(attachment = 2))
    }

    @Test
    fun photoAspectBelongsToPhotoModeOnly() {
        val wide = state.settings.copy(photoAspect = PhotoAspect.RATIO_16_9)
        assertNotEquals(plan(), plan(state.copy(settings = wide)))
        val video = state.copy(mode = CaptureMode.VIDEO)
        assertEquals(plan(video), plan(video.copy(settings = wide)))
    }

    @Test
    fun ultraHdrIsPartOfThePhotoSessionUntilItFailed() {
        val hdrCaps = caps.copy(
            cameras = caps.cameras.map {
                if (it.facing == LensFacing.BACK) it.copy(supportsUltraHdr = true) else it
            },
        )
        assertTrue(plan(c = hdrCaps).ultraHdr)
        assertFalse(plan(c = hdrCaps, ultraHdrFailed = setOf(LensFacing.BACK)).ultraHdr)
        assertFalse(plan(c = hdrCaps, s = state.copy(dual = true)).ultraHdr)
        assertFalse(plan(c = hdrCaps, s = state.copy(mode = CaptureMode.VIDEO)).ultraHdr)
    }

    @Test
    fun videoQualityIsTheBoundQuality() {
        val video = state.copy(mode = CaptureMode.VIDEO)
        val fhd = video.copy(settings = video.settings.copy(videoQuality = VideoQuality.FHD))
        val uhd = video.copy(settings = video.settings.copy(videoQuality = VideoQuality.UHD))
        assertEquals(VideoQuality.UHD, plan(uhd).videoQuality)
        assertEquals(VideoQuality.FHD, plan(fhd).videoQuality)
        // No wish: the highest the lens offers; same as an explicit wish for that quality.
        assertEquals(plan(video).videoQuality, plan(uhd).videoQuality)
        // The front lens lacks UHD, so its wish falls back to the best it has (FHD).
        val front = uhd.copy(lens = LensFacing.FRONT)
        assertEquals(VideoQuality.FHD, plan(front).videoQuality)
        // Time lapse binds video quality too; photo does not.
        assertEquals(VideoQuality.UHD, plan(uhd.copy(mode = CaptureMode.TIME_LAPSE)).videoQuality)
        assertEquals(null, plan(uhd.copy(mode = CaptureMode.PHOTO)).videoQuality)
    }

    @Test
    fun slowMotionFpsBelongsToSlowMotionOnly() {
        val slow = state.copy(mode = CaptureMode.SLOW_MOTION, slowMotionFps = 120)
        val fast = slow.copy(slowMotionFps = 240)
        assertNotEquals(plan(slow), plan(fast))
        val photo = state.copy(slowMotionFps = 120)
        assertEquals(plan(state), plan(photo.copy(slowMotionFps = 240)))
    }

    @Test
    fun videoPhotoBelongsToVideoUntilItFailed() {
        val video = state.copy(mode = CaptureMode.VIDEO)
        assertTrue(plan(video).videoPhoto)
        assertFalse(plan(video, videoPhotoFailed = setOf(LensFacing.BACK)).videoPhoto)
        assertFalse(plan(video.copy(dual = true)).videoPhoto)
        assertFalse(plan(video.copy(mode = CaptureMode.PHOTO)).videoPhoto)
    }

    @Test
    fun recordingCarriesOverOnlyForNormalVideo() {
        val video = state.copy(mode = CaptureMode.VIDEO, isRecording = true)
        assertTrue(plan(video).recording)
        assertFalse(plan(video.copy(dual = true)).recording)
        assertFalse(plan(video.copy(mode = CaptureMode.TIME_LAPSE)).recording)
        assertFalse(plan(video.copy(mode = CaptureMode.PHOTO)).recording)
    }

    @Test
    fun capabilitiesArePartOfThePlan() {
        assertNotEquals(plan(), plan(c = caps.copy(scanError = "changed")))
        val hdr = caps.copy(cameras = caps.cameras.map { it.copy(supportsUltraHdr = true) })
        assertNotEquals(plan(), plan(c = hdr))
    }

    @Test
    fun backgroundCapabilitiesDoNotRebindUnchangedSession() {
        val fastCaps = caps.copy(
            isEnriched = false,
            supportsDual = false,
            cameras = caps.cameras.map { it.copy(supportsNight = false, highSpeed = emptyList()) },
        )
        val slowCaps = fastCaps.copy(
            isEnriched = true,
            supportsDual = true,
            cameras = fastCaps.cameras.map {
                it.copy(
                    supportsNight = true,
                    highSpeed = listOf(HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(120, 120), FpsRange(240, 240)))),
                )
            },
        )
        // Bright room photo session: background capabilities arriving must keep the plan identical (no spurious rebind).
        val fastBright = plan(s = state.copy(sceneDark = false), c = fastCaps, extensions = false)
        val slowBright = plan(s = state.copy(sceneDark = false), c = slowCaps, extensions = true)
        assertEquals(fastBright, slowBright)
        assertEquals(state, CameraStateReducer.reconcileSession(state, fastBright, slowBright))
        assertTrue(canSkipRebind(fastBright, slowBright, cameraBound = true, status = BindingStatus.BOUND))

        // Dark room with auto night: once supportsNight and ExtensionsManager arrive, night becomes active and rebinds.
        val fastDark = plan(s = state.copy(sceneDark = true), c = fastCaps, extensions = false)
        val slowDark = plan(s = state.copy(sceneDark = true), c = slowCaps, extensions = true)
        assertFalse(fastDark.night)
        assertTrue(slowDark.night)
        assertNotEquals(fastDark, slowDark)
        assertFalse(canSkipRebind(fastDark, slowDark, cameraBound = true, status = BindingStatus.BOUND))

        // In slow motion, high-speed profiles arriving DO change the plan.
        val slowMo = state.copy(mode = CaptureMode.SLOW_MOTION, slowMotionFps = 120)
        assertNotEquals(plan(s = slowMo, c = fastCaps), plan(s = slowMo, c = slowCaps))
    }

    @Test
    fun rejectedNightSessionRebindsFromUnavailable() {
        val dark = state.copy(sceneDark = true)
        val original = plan(dark, caps)
        val fallback = plan(dark, caps, nightFailed = setOf(LensFacing.BACK))
        assertTrue(original.night)
        assertFalse(fallback.night)
        val rejected = dark.copy(binding = BindingStatus.UNAVAILABLE)
        assertEquals(BindingStatus.BINDING, CameraStateReducer.reconcileSession(rejected, original, fallback).binding)
        assertEquals(dark, CameraStateReducer.reconcileSession(dark, fallback, fallback))
    }

    @Test
    fun aRebindIsSkippedOnlyForTheSamePlanWhileActuallyBound() {
        val next = plan()
        assertTrue(canSkipRebind(next, next, cameraBound = true, status = BindingStatus.BOUND))
        assertFalse(canSkipRebind(null, next, cameraBound = true, status = BindingStatus.BOUND))
        assertFalse(canSkipRebind(next, next, cameraBound = false, status = BindingStatus.BOUND))
        assertFalse(canSkipRebind(next, next, cameraBound = true, status = BindingStatus.BINDING))
        assertFalse(canSkipRebind(next, next, cameraBound = true, status = BindingStatus.FAILED))
        assertFalse(canSkipRebind(next, plan(state.copy(mode = CaptureMode.VIDEO)), cameraBound = true, status = BindingStatus.BOUND))
    }

    @Test
    fun firstFrameWaitIsSkippedForARunningSessionAndKeptForAFreshOne() {
        // Old session already streaming: no poll delay on every switch.
        assertFalse(needsFirstFrameWait(streaming = true, error = false, sinceLastBindMs = 10_000))
        // Just bound: PreviewView still reports the previous session's frames, so one poll is kept.
        assertTrue(needsFirstFrameWait(streaming = true, error = false, sinceLastBindMs = 5))
        // Old session still opening: wait until it streams.
        assertTrue(needsFirstFrameWait(streaming = false, error = false, sinceLastBindMs = 10_000))
        // Without a streaming callback an old session does not hold the rebind; a fresh one still gets its poll.
        assertFalse(needsFirstFrameWait(streaming = null, error = false, sinceLastBindMs = 10_000))
        assertTrue(needsFirstFrameWait(streaming = null, error = false, sinceLastBindMs = 5))
        // A reported camera error skips the wait entirely.
        assertFalse(needsFirstFrameWait(streaming = false, error = true, sinceLastBindMs = 5))
        // Fast taps: a stale STREAMING 100 ms after a bind (busy main thread) must not skip the poll (#185).
        assertTrue(needsFirstFrameWait(streaming = true, error = false, sinceLastBindMs = 100))
        assertTrue(freshBind(FRESH_BIND_MS - 1))
        assertFalse(freshBind(FRESH_BIND_MS))
    }

    /** The pair and its streams are the same whichever camera fills the frame, so a swap is a duplicate request. */
    @Test
    fun aDualSwapIsTheSamePlan() {
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.VIDEO)) {
            val back = CameraUiState(mode = mode, dual = true)
            assertEquals(plan(back), plan(back.copy(lens = LensFacing.FRONT)))
        }
    }

    @Test
    fun aCarriedClipMayStopOnlyOnceTheNewCameraWritesIntoIt() {
        fun runs(wrote: Long = 1, paused: Boolean = false, streaming: Boolean = true, since: Long = 1_000) =
            carriedClipRuns(wrote, paused, streaming, since)
        assertTrue(runs())
        assertFalse(runs(wrote = 0))
        // Late frames of the old encoder do not count while the new preview is dark or may still report the old one.
        assertFalse(runs(streaming = false))
        assertFalse(runs(since = FRESH_BIND_MS - 1))
        // Paused, nothing is written: the time since the bind decides.
        assertTrue(runs(wrote = 0, paused = true))
        assertFalse(runs(wrote = 0, paused = true, since = 499))
        assertFalse(runs(wrote = 0, paused = true, streaming = false))
    }

    @Test
    fun pauseDuringALensSwitchWaitsUntilTheNewEncoderWrites() {
        val clip = Any()
        val gate = CarriedRecordingGate()
        gate.onStarted()
        gate.recordedNanos = 2_000_000_000L

        // Without a switch a pause runs immediately.
        assertTrue(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 0))
        assertEquals(RecorderPauseAction.PAUSE, gate.pendingPause(wantPaused = true, stopping = false))

        // Lens switch starts while filming (not yet paused in CameraX).
        gate.onCarryOver(clip)
        assertFalse(gate.recorderPaused)
        // Pause requested during BINDING or right after BOUND must wait until the new encoder delivers a frame.
        assertFalse(gate.readyFor(clip, BindingStatus.BINDING, streaming = true, sinceBindMs = 1_000))
        assertFalse(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 1_000))
        assertFalse(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = FRESH_BIND_MS - 1))
        // First frame from the new camera arrives, preview streams and bind is settled: safe to pause now.
        gate.recordedNanos = 2_033_000_000L
        assertTrue(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = FRESH_BIND_MS))
        gate.onApplied(RecorderPauseAction.PAUSE)
        assertTrue(gate.recorderPaused)
        assertEquals(null, gate.pendingPause(wantPaused = true, stopping = false))
    }

    @Test
    fun aPausedClipStaysPausedAcrossALensSwitchWithoutCallingPauseAgain() {
        val clip = Any()
        val gate = CarriedRecordingGate()
        gate.onStarted()
        gate.recordedNanos = 3_000_000_000L
        gate.onApplied(RecorderPauseAction.PAUSE)

        // Switching lenses keeps recorderPaused=true: no redundant pause() call while the encoder is null.
        gate.onCarryOver(clip)
        assertTrue(gate.recorderPaused)
        assertEquals(null, gate.pendingPause(wantPaused = true, stopping = false))

        // A resume or stop on the paused carried clip waits for the settle window, then applies cleanly.
        assertEquals(RecorderPauseAction.RESUME, gate.pendingPause(wantPaused = false, stopping = false))
        assertFalse(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 499))
        assertTrue(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 500))
        gate.onApplied(RecorderPauseAction.RESUME)
        assertFalse(gate.recorderPaused)
        assertEquals(null, gate.pendingPause(wantPaused = false, stopping = false))
    }

    @Test
    fun resumeOrStopDuringASwitchCancelsAPendingPause() {
        val clip = Any()
        val gate = CarriedRecordingGate()
        gate.onStarted()
        gate.recordedNanos = 1_000_000_000L
        gate.onCarryOver(clip)

        // Pause tapped then resumed before the new encoder was ready: nothing left to send.
        assertEquals(RecorderPauseAction.PAUSE, gate.pendingPause(wantPaused = true, stopping = false))
        assertEquals(null, gate.pendingPause(wantPaused = false, stopping = false))

        // Pause tapped then stopped before the new encoder was ready: no pause call, and stop still waits for frames
        // because CameraX's recorder is still running (recorderPaused == false).
        assertEquals(null, gate.pendingPause(wantPaused = true, stopping = true))
        assertFalse(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 1_000))
        gate.recordedNanos = 1_033_000_000L
        assertTrue(gate.readyFor(clip, BindingStatus.BOUND, streaming = true, sinceBindMs = 1_000))
    }
}
