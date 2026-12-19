package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class LongExposureTest {
    private fun block(a: Int, b: Int = a, color: Int = 128) = AstroYuv(
        2, 2, byteArrayOf(a.toByte(), b.toByte(), 0, 0), byteArrayOf(color.toByte()), byteArrayOf(128.toByte()),
    )

    @Test
    fun manualRangeAndIsoAreRespectedWithoutAnEndTime() {
        for (subject in LongExposure.entries) {
            val plan = longExposurePlan(subject, 100_000_000L, 4000, 500L..50_000_000L, 80..800)
            assertEquals(50_000_000L, plan.frameExposureNs)
            assertEquals(800, plan.iso)
            assertFalse(plan.expired(Long.MAX_VALUE))
            val bright = longExposurePlan(subject, 1_000L, 50, 900L..5_000_000L, 100..800)
            assertEquals(900L, bright.frameExposureNs)
            assertEquals(100, bright.iso)
        }
        assertTrue(planAstro(1f, 1000, 100, 1_000_000, 30..200).expired(ASTRO_MAX_DURATION_MS))
    }

    @Test
    fun separatedPatchesRecoverTranslationAndKeepTheLandscapeSharp() {
        val w = 96
        val h = 80
        fun frame(y: ByteArray) = AstroYuv(w, h, y, ByteArray(w * h / 4), ByteArray(w * h / 4))
        val ref = frame(Random(135).nextBytes(w * h))
        val moved = frame(ByteArray(w * h))
        for (row in 3 until h) for (col in 0 until w - 4) {
            moved.y[(row - 3) * w + col + 4] = ref.y[row * w + col]
        }
        moved.y.fill(255.toByte(), 0, 2 * w)
        assertEquals(Shift(4, -3), FrameRegistration(ref, trails = true).align(moved))
        val stack = LongExposureStack(w, h, LongExposure.STARS)
        stack.add(ref)
        stack.add(moved)
        val output = stack.result()
        for (row in 6 until h) for (col in 0 until w - 4) {
            assertEquals(ref.y[row * w + col], output.y[row * w + col])
        }
        assertEquals(Shift(), FrameRegistration(frame(ByteArray(w * h)), trails = false).align(moved))
    }

    @Test
    fun sparseStarsAlignInTheMeanButKeepMovingForTrails() {
        val w = 256
        val h = 192
        fun sky(dx: Int, dy: Int): AstroYuv {
            val y = ByteArray(w * h)
            for ((x, row) in listOf(28 to 29, 89 to 148, 176 to 96, 227 to 62)) {
                y[(row + dy) * w + x + dx] = 220.toByte()
            }
            return AstroYuv(w, h, y, ByteArray(y.size / 4), ByteArray(y.size / 4))
        }
        val stars = sky(0, 0)
        val moved = sky(-7, 5)
        assertEquals(Shift(-7, 5), FrameRegistration(stars, trails = false).align(moved))
        assertEquals(Shift(), FrameRegistration(stars, trails = true).align(moved))
        val stack = LongExposureStack(w, h, LongExposure.STAR_TRAILS)
        stack.add(stars)
        stack.add(moved)
        assertEquals(8, stack.result().y.count { it != 0.toByte() })
    }

    @Test
    fun trailsRetainBothPeaksAndTheWinningColorOverManyFrames() {
        for (subject in listOf(LongExposure.LIGHT_TRAILS, LongExposure.STAR_TRAILS)) {
            val stack = LongExposureStack(2, 2, subject)
            stack.add(block(180, 4, 20))
            stack.add(block(3, 240, 230))
            val dark = block(0)
            repeat(60_000) { stack.add(dark) }
            assertArrayEquals(block(180, 240).y, stack.result().y)
            assertEquals(230.toByte(), stack.result().u[0])
            assertEquals(60_002, stack.count)
        }
    }

    @Test
    fun meanRenormalizesBeforeOverflowAndStillAcceptsNewFrames() {
        val stack = LongExposureStack(2, 2, LongExposure.STARS, weightLimit = 4)
        repeat(1000) { stack.add(block(255, 0)) }
        stack.add(block(0, 255))
        assertArrayEquals(block(170, 85).y, stack.result().y)
        assertEquals(1001, stack.count)
        assertFalse(isStackSize(Int.MAX_VALUE, 2))
        assertFalse(isStackSize(1920, 1920))
        assertFalse(isStackSize(21, 12))
        assertTrue(isStackSize(1920, 1440))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDimensionsFailBeforeAllocation() {
        LongExposureStack(Int.MAX_VALUE, Int.MAX_VALUE, LongExposure.STARS)
    }

    @Test
    fun manualCaptureCannotEscapeNightOrEnterADualShot() {
        val caps = FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true)
        val night = CameraUiState(binding = BindingStatus.BOUND, nightMode = true, sceneDark = true)
        val choose = CameraAction.SetLongExposure(LongExposure.STARS)
        fun apply(state: CameraUiState, action: CameraAction) = CameraStateReducer.reduce(state, action, caps)
        assertFalse(apply(night.copy(nightMode = false), choose).accepted)
        assertFalse(apply(night.copy(dual = true), choose).accepted)
        assertFalse(apply(night.copy(lens = LensFacing.FRONT), choose).accepted)
        val stars = apply(night, choose).state.copy(binding = BindingStatus.BOUND)
        assertFalse(CameraStateReducer.nightActive(stars, caps))
        assertTrue(bindPlan(stars, caps, 0, true).astro)
        assertFalse(apply(stars, CameraAction.CapturePhoto).accepted)
        val running = apply(stars, CameraAction.StartAstro).state
        assertFalse(apply(running, CameraAction.SetDual(true)).accepted)
        assertFalse(apply(running, CameraAction.SetLongExposure(null)).accepted)
        assertNull(apply(running, CameraAction.StopAstro).state.astroCapture)
        assertEquals(0, apply(running, CameraAction.CancelAstro).state.photosInProgress)
        for (action in listOf(CameraAction.SetDual(true), CameraAction.SetAstroMode(true), CameraAction.SelectMode(CaptureMode.PHOTO),
            CameraAction.SelectMode(CaptureMode.VIDEO), CameraAction.SelectLens(LensFacing.FRONT))) {
            assertNull(apply(stars, action).state.longExposure)
        }
    }
}
