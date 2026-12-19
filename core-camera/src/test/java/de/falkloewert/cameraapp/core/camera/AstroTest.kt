package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import org.junit.Assert.assertArrayEquals
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroTest {

    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private fun bound(astro: Boolean = true) = CameraUiState(
        binding = BindingStatus.BOUND,
        mode = CaptureMode.PHOTO,
        astroMode = astro,
        zoomRange = caps.forFacing(LensFacing.BACK)!!.zoomRange,
    )
    private fun reduce(state: CameraUiState, action: CameraAction, c: CameraCapabilities = caps) =
        CameraStateReducer.reduce(state, action, c)

    private fun frame(value: Int, width: Int = 4, height: Int = 4): AstroYuv {
        val v = value.coerceIn(0, 255).toByte()
        return AstroYuv(width, height, ByteArray(width * height) { v }, ByteArray(width * height / 4) { v }, ByteArray(width * height / 4) { v })
    }

    @Test
    fun astroDurationDarkensLongerAndCapsAtFourMinutes() {
        // Pixel calibration points: lit room (45-78) -> 10 s; covered lens/dark desk (4.4) -> 4 min.
        assertEquals(ASTRO_MIN_DURATION_MS, astroDurationMs(200f))
        assertEquals(ASTRO_MIN_DURATION_MS, astroDurationMs(78f))
        assertEquals(ASTRO_MIN_DURATION_MS, astroDurationMs(45f))
        assertEquals(160_000L, astroDurationMs(8f))
        assertEquals(ASTRO_MAX_DURATION_MS, astroDurationMs(4.38f))
        assertEquals(ASTRO_MAX_DURATION_MS, astroDurationMs(0f))
        assertEquals(ASTRO_MAX_DURATION_MS, astroDurationMs(Float.NaN))
        assertTrue(astroDurationMs(4f) > astroDurationMs(16f))
    }

    @Test
    fun thePlanCarriesTheAutoExposureIntoAOneSecondManualFrame() {
        val plan = planAstro(
            meanLuma = 8f,
            aeExposureNs = 100_000_000L,
            aeIso = 6_400,
            maxExposureNs = 16_000_000_000L,
            sensitivityRange = 50..3200,
        )
        assertEquals(160_000L, plan.totalMs)
        assertEquals(1_000_000_000L, plan.frameExposureNs)
        assertEquals(640, plan.iso)
        assertEquals(1_200L, plan.frameIntervalMs)
        assertEquals(134, plan.frameCount)
        assertTrue(plan.frameCount >= 1)
    }

    @Test
    fun thePlanShortensBrightFramesInsteadOfOverexposingOrGoingBelowMinIso() {
        val plan = planAstro(
            meanLuma = 180f,
            aeExposureNs = 1_000_000L,
            aeIso = 100,
            maxExposureNs = 16_000_000_000L,
            sensitivityRange = 100..3200,
        )
        assertEquals(100, plan.iso)
        assertEquals(1_000_000L, plan.frameExposureNs)
        assertEquals(ASTRO_MIN_DURATION_MS, plan.totalMs)
    }

    @Test
    fun thePlanRespectsTheCamerasMaximumExposureTime() {
        val plan = planAstro(
            meanLuma = 8f,
            aeExposureNs = 100_000_000L,
            aeIso = 6_400,
            maxExposureNs = 500_000_000L,
            sensitivityRange = 50..3200,
        )
        assertEquals(500_000_000L, plan.frameExposureNs)
        assertEquals(1_280, plan.iso)
        assertEquals(1_000L, plan.frameIntervalMs)
        assertEquals(160, plan.frameCount)
    }

    @Test
    fun meanLumaAveragesTheUnsignedYValues() {
        val y = byteArrayOf(0, 100, 200.toByte(), 255.toByte())
        assertEquals(138.75f, meanLuma(y, 2, 2), 0.01f)
        assertEquals(0f, meanLuma(y, 0, 2), 0f)
    }

    @Test
    fun stackerAveragesFramesAndDiscardsThePickupBuffer() {
        val stack = AstroStacker(4, 4)
        assertEquals(1, stack.add(frame(10), endedAtMs = 1_000))
        assertEquals(2, stack.add(frame(30), endedAtMs = 2_000))
        assertEquals(20, stack.average().y[0].toInt() and 0xFF)
        // Stop right after the second frame: its 1 s lies inside the 1.5 s pickup buffer, but one frame stays.
        assertEquals(1, stack.discardRecent(nowMs = 2_200, bufferMs = 1_500))
        assertEquals(1, stack.count)
        assertEquals(10, stack.average().y[0].toInt() and 0xFF)
        // Never empties, even if the only frame is inside the buffer.
        assertEquals(0, stack.discardRecent(nowMs = 2_200, bufferMs = 1_500))
        assertEquals(1, stack.count)
    }

    @Test
    fun discardKeepsOlderFramesOutsideTheWindow() {
        val stack = AstroStacker(4, 4)
        stack.add(frame(10), 1_000)
        stack.add(frame(20), 2_000)
        stack.add(frame(30), 5_000)
        // 5 s stop: frame at 5 s is inside the buffer, the ones at 1 s and 2 s are not.
        assertEquals(1, stack.discardRecent(5_100, 1_500))
        assertEquals(2, stack.count)
        assertEquals(15, stack.average().y[0].toInt() and 0xFF)
        assertArrayEquals(ByteArray(4) { 15 }, stack.average().u)
    }

    @Test
    fun anEarlyStopWithOneFrameStillHasAResult() {
        val stack = AstroStacker(4, 4)
        stack.add(frame(42), 500)
        assertEquals(0, stack.discardRecent(600, 1_500))
        assertEquals(1, stack.count)
        assertEquals(42, stack.average().y[0].toInt() and 0xFF)
    }

    @Test
    fun shakeHintIgnoresThePickupBufferOnManualStop() {
        assertFalse(astroShakeWarning(null, 10_000, manualStop = true))
        // Shake 2 s before the manual stop: a real shake, outside the 1.5 s buffer.
        assertTrue(astroShakeWarning(8_000, 10_000, manualStop = true))
        // Shake 1 s before the manual stop: the phone is being picked up.
        assertFalse(astroShakeWarning(9_000, 10_000, manualStop = true))
        // Automatic end has no pickup buffer: any shake counts.
        assertTrue(astroShakeWarning(9_000, 10_000, manualStop = false))
    }

    @Test
    fun nv21PacksYThenInterleavedVu() {
        val yu = AstroYuv(
            2, 2,
            byteArrayOf(1, 2, 3, 4),
            byteArrayOf(5),
            byteArrayOf(6),
        )
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 6, 5), yu.toNv21())
    }

    @Test
    fun rotationFollowsSensorOrientationLensAndTargetRotation() {
        assertEquals(90, astroRotationDegrees(90, LensFacing.BACK, 0))
        assertEquals(0, astroRotationDegrees(90, LensFacing.BACK, 1))
        assertEquals(270, astroRotationDegrees(270, LensFacing.FRONT, 0))
        assertEquals(0, astroRotationDegrees(270, LensFacing.FRONT, 1))
    }

    @Test
    fun astroModeNeedsACapableLensAndTurnsNightOff() {
        val on = reduce(CameraUiState(binding = BindingStatus.BOUND, nightMode = true), CameraAction.SetAstroMode(true))
        assertTrue(on.accepted)
        assertTrue(on.state.astroMode)
        assertFalse(on.state.nightMode)
        assertEquals(CaptureMode.PHOTO, on.state.mode)
        val front = reduce(CameraUiState(binding = BindingStatus.BOUND, lens = LensFacing.FRONT), CameraAction.SetAstroMode(true))
        assertFalse(front.accepted)
        assertEquals(CameraErrorCode.UNSUPPORTED, front.state.lastRejection?.code)
        // A lens switch away from a capable lens ends astro like night.
        assertEquals(false, reduce(bound(), CameraAction.SelectLens(LensFacing.FRONT)).state.astroMode)
        // Night mode on clears astro too.
        val night = reduce(bound(), CameraAction.SetNightMode(true))
        assertTrue(night.accepted)
        assertFalse(night.state.astroMode)
        assertTrue(night.state.nightMode)
    }

    @Test
    fun astroStartAndStopFollowTheFirstFrame() {
        val fresh = bound()
        val started = reduce(fresh, CameraAction.StartAstro)
        assertTrue(started.accepted)
        assertEquals(1, started.state.photosInProgress)
        assertNotNull(started.state.astroCapture)
        // Cancel before the first frame drops the pending photo without a result.
        val cancelled = reduce(started.state, CameraAction.CancelAstro)
        assertTrue(cancelled.accepted)
        assertNull(cancelled.state.astroCapture)
        assertEquals(0, cancelled.state.photosInProgress)

        // Stop before the first frame aborts the same way.
        val aborted = reduce(started.state, CameraAction.StopAstro)
        assertNull(aborted.state.astroCapture)
        assertEquals(0, aborted.state.photosInProgress)

        // With a frame in the stack, stop switches to saving until the result arrives.
        val withFrame = CameraStateReducer.reduce(started.state, CameraEvent.AstroProgress(1_000, 60_000, 1, null, false))
        assertEquals(1, withFrame.astroCapture?.framesDone)
        val savingResult = reduce(withFrame, CameraAction.StopAstro)
        assertTrue(savingResult.accepted)
        assertEquals(true, savingResult.state.astroCapture?.saving)
        assertFalse(reduce(savingResult.state, CameraAction.CancelAstro).accepted)
        // Shake state only changes while exposing; progress never runs backwards.
        val shaken = reduce(withFrame, CameraAction.AstroShake(true))
        assertTrue(shaken.accepted)
        assertEquals(true, shaken.state.astroCapture?.shaking)
        assertFalse(reduce(shaken.state, CameraAction.AstroShake(true)).accepted)
        val older = CameraStateReducer.reduce(withFrame, CameraEvent.AstroProgress(500, 60_000, 0, null, false))
        assertEquals(1_000L, older.astroCapture?.elapsedMs)
        assertEquals(1, older.astroCapture?.framesDone)
    }

    @Test
    fun astroNeedsBoundAstroModeForStart() {
        assertFalse(reduce(bound(astro = false), CameraAction.StartAstro).accepted)
        assertFalse(reduce(bound().copy(binding = BindingStatus.BINDING), CameraAction.StartAstro).accepted)
        assertFalse(reduce(bound(), CameraAction.CapturePhoto).accepted)
    }

    @Test
    fun finishingTheAstroShotClearsPendingAndKeepsTheShakeFlag() {
        val started = reduce(bound(), CameraAction.StartAstro).state
        val done = CameraStateReducer.reduce(
            started,
            CameraEvent.Finished(CameraResult.Saved("content://x", CaptureMode.PHOTO, shakeWarning = true)),
        )
        assertNull(done.astroCapture)
        assertEquals(0, done.photosInProgress)
        assertEquals(ShutterTrigger.PHOTO, done.lastTrigger)
        assertEquals(true, (done.lastResult as CameraResult.Saved).shakeWarning)
    }

    @Test
    fun liftBringsADarkStackToReadableBrightnessButNeverDarkens() {
        val dark = AstroYuv(2, 2, ByteArray(4) { 10 }, ByteArray(1) { 118.toByte() }, ByteArray(1) { 138.toByte() })
        val lifted = liftAstroExposure(dark, targetLuma = 72f, maxGain = 12f)
        assertEquals(72, meanLuma(lifted.y, 2, 2).roundToInt())
        assertEquals(56, lifted.u[0].toInt() and 0xFF) // 128 + (-10) * 7.2 -> clamped/rounded
        assertEquals(200, lifted.v[0].toInt() and 0xFF)
        val bright = AstroYuv(2, 2, ByteArray(4) { 120.toByte() }, ByteArray(1) { 128.toByte() }, ByteArray(1) { 128.toByte() })
        val same = liftAstroExposure(bright, targetLuma = 72f, maxGain = 12f)
        assertTrue(same === bright)
        // Very dark frames hit the gain cap instead of lifting without limit.
        val nearBlack = AstroYuv(2, 2, ByteArray(4) { 1 }, ByteArray(1) { 128.toByte() }, ByteArray(1) { 128.toByte() })
        assertEquals(12, liftAstroExposure(nearBlack, targetLuma = 72f, maxGain = 12f).y[0].toInt())
        assertEquals(0f, meanLuma(AstroYuv(2, 2, ByteArray(4), ByteArray(1), ByteArray(1)).y, 2, 2), 0f)
    }
}
