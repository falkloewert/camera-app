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
        val plan = longExposurePlan(100_000_000L, 4000, 500L..50_000_000L, 80..800)
        assertEquals(50_000_000L, plan.frameExposureNs)
        assertEquals(800, plan.iso)
        assertFalse(plan.expired(Long.MAX_VALUE))
        val bright = longExposurePlan(1_000L, 50, 900L..5_000_000L, 100..800)
        assertEquals(900L, bright.frameExposureNs)
        assertEquals(100, bright.iso)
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
        assertEquals(Shift(4, -3), FrameRegistration(ref).align(moved))
        val stack = LongExposureStack(w, h)
        stack.add(ref)
        stack.add(moved)
        val output = stack.result()
        for (row in 6 until h) for (col in 0 until w - 4) {
            assertEquals(ref.y[row * w + col], output.y[row * w + col])
        }
        assertEquals(Shift(), FrameRegistration(frame(ByteArray(w * h))).align(moved))
    }

    @Test
    fun sparseStarsKeepMovingForTrails() {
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
        assertEquals(Shift(), FrameRegistration(stars).align(moved))
        val stack = LongExposureStack(w, h)
        stack.add(stars)
        stack.add(moved)
        assertEquals(8, stack.result().y.count { it != 0.toByte() })
    }

    @Test
    fun trailsRetainBothPeaksAndTheWinningColorOverManyFrames() {
        val stack = LongExposureStack(2, 2)
        stack.add(block(180, 4, 20))
        stack.add(block(3, 240, 230))
        val dark = block(0)
        repeat(60_000) { stack.add(dark) }
        assertArrayEquals(block(180, 240).y, stack.result().y)
        assertEquals(230.toByte(), stack.result().u[0])
        assertEquals(60_002, stack.count)
    }

    @Test
    fun oneModeAdaptsToLightAndLocksOnlyAValidFocus() {
        val range = 1L..16_000_000_000L
        val dark = longExposurePlan(100_000_000L, 4000, range, 50..8000)
        assertEquals(1_000_000_000L, dark.frameExposureNs)
        assertEquals(400, dark.iso)
        val bright = longExposurePlan(10_000_000L, 100, range, 50..8000)
        assertEquals(20_000_000L, bright.frameExposureNs)
        assertEquals(50, bright.iso)
        assertEquals(0f, trailFocusDistance(false, 2f))
        assertEquals(0f, trailFocusDistance(true, null))
        assertEquals(0f, trailFocusDistance(true, Float.NaN))
        assertEquals(2f, trailFocusDistance(true, 2f))
    }

    @Test
    fun onlyBoundedYuvSizesAreAccepted() {
        assertFalse(isStackSize(Int.MAX_VALUE, 2))
        assertFalse(isStackSize(1920, 1920))
        assertFalse(isStackSize(21, 12))
        assertTrue(isStackSize(1920, 1440))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDimensionsFailBeforeAllocation() {
        LongExposureStack(Int.MAX_VALUE, Int.MAX_VALUE)
    }

    @Test
    fun trailsDoNotRequireNightAndAreExclusiveWithOtherModes() {
        val base = FakeCameraEngine.DEFAULT_CAPABILITIES
        val caps = base.copy(supportsDual = true, cameras = base.cameras.map { it.copy(supportsNight = false) })
        fun apply(state: CameraUiState, action: CameraAction) = CameraStateReducer.reduce(state, action, caps)
        val photo = CameraUiState(binding = BindingStatus.BOUND, sceneDark = true)
        val choose = CameraAction.SetLongExposure
        assertFalse(apply(photo.copy(lens = LensFacing.FRONT), choose).accepted)
        for (from in listOf(photo, photo.copy(dual = true), photo.copy(astroMode = true), photo.copy(nightMode = true))) {
            val selected = apply(from, choose).state
            assertTrue(selected.longExposure)
            assertFalse(selected.nightMode || selected.astroMode || selected.dual)
        }
        val trails = apply(photo, choose).state.copy(binding = BindingStatus.BOUND)
        assertFalse(CameraStateReducer.nightActive(trails, base))
        val plan = bindPlan(trails, base, 0, true)
        assertFalse(plan.astro || plan.ultraHdr || plan.night)
        assertFalse(apply(trails, CameraAction.CapturePhoto).accepted)
        val running = apply(trails, CameraAction.StartAstro).state
        assertNotNull(running.astroCapture)
        assertFalse(apply(running, CameraAction.SetDual(true)).accepted)
        assertFalse(apply(running, CameraAction.SelectMode(CaptureMode.PHOTO)).accepted)
        assertNull(apply(running, CameraAction.StopAstro).state.astroCapture)
        assertEquals(0, apply(running, CameraAction.CancelAstro).state.photosInProgress)
        for (action in listOf(CameraAction.SetAstroMode(true), CameraAction.SelectMode(CaptureMode.PHOTO),
            CameraAction.SelectMode(CaptureMode.VIDEO), CameraAction.SelectLens(LensFacing.FRONT))) {
            assertFalse(apply(trails, action).state.longExposure)
        }
        val both = caps.copy(cameras = caps.cameras.map { it.copy(supportsLongExposure = true) })
        assertTrue(CameraStateReducer.reduce(trails, CameraAction.SelectLens(LensFacing.FRONT), both).state.longExposure)
    }
}
