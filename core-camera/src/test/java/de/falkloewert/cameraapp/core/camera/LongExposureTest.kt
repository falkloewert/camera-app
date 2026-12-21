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
        val plan = longExposurePlan(TrailKind.STARS, 100_000_000L, 4000, 500L..50_000_000L, 80..800)
        assertEquals(50_000_000L, plan.frameExposureNs)
        assertEquals(800, plan.iso)
        assertFalse(plan.expired(Long.MAX_VALUE))
        val bright = longExposurePlan(TrailKind.LIGHT, 1_000L, 50, 900L..5_000_000L, 100..800)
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
    fun bothVariantsAdaptToLightAndLockOnlyAValidFocus() {
        val range = 1L..16_000_000_000L
        val stars = longExposurePlan(TrailKind.STARS, 100_000_000L, 4000, range, 50..8000)
        assertEquals(2_000_000_000L, stars.frameExposureNs)
        assertEquals(200, stars.iso)
        assertEquals(2_000L, stars.frameIntervalMs)
        val light = longExposurePlan(TrailKind.LIGHT, 100_000_000L, 4000, range, 50..8000)
        assertEquals(125_000_000L, light.frameExposureNs)
        assertEquals(3200, light.iso)
        // No pause between frames: the interval is the exposure itself.
        assertEquals(125L, light.frameIntervalMs)
        val bright = longExposurePlan(TrailKind.LIGHT, 10_000_000L, 100, range, 50..8000)
        assertEquals(20_000_000L, bright.frameExposureNs)
        assertEquals(50, bright.iso)
        assertEquals(33L, bright.frameIntervalMs)
        assertEquals(0f, trailFocusDistance(false, 2f))
        assertEquals(0f, trailFocusDistance(true, null))
        assertEquals(0f, trailFocusDistance(true, Float.NaN))
        assertEquals(2f, trailFocusDistance(true, 2f))
    }

    @Test
    fun aLostFrameShowsAsALongerGap() {
        val gaps = TrailGaps()
        assertEquals(0.0, gaps.maxMs(100_000_000L), 0.0)
        for (ms in listOf(1_000L, 1_101L, 1_202L, 1_404L)) gaps.add(ms * 1_000_000)
        assertEquals(102.0, gaps.maxMs(100_000_000L), 0.001)
        assertEquals(34.667, gaps.meanMs(100_000_000L), 0.001)
    }

    @Test
    fun aReusedFrameBufferDoesNotChangeTheStack() {
        val frame = block(180, 4, 20)
        val stack = LongExposureStack(2, 2)
        stack.add(frame)
        frame.y.fill(0)
        frame.u.fill(0)
        assertArrayEquals(block(180, 4).y, stack.result().y)
        assertEquals(20.toByte(), stack.result().u[0])
    }

    @Test
    fun starTrailsAreNeverPulledBackOntoTheFirstFrame() {
        val w = 96
        val h = 80
        val sky = Random(135).nextBytes(w * h)
        val moved = ByteArray(w * h) { if (it >= 4) sky[it - 4] else 0 }
        fun frame(y: ByteArray) = AstroYuv(w, h, y, ByteArray(w * h / 4), ByteArray(w * h / 4))
        val stack = LongExposureStack(w, h, align = false)
        stack.add(frame(sky))
        stack.add(frame(moved))
        val expected = ByteArray(w * h) { maxOf(sky[it].toInt() and 255, moved[it].toInt() and 255).toByte() }
        assertArrayEquals(expected, stack.result().y)
    }

    @Test
    fun previewIsUprightAndKeepsBrightnessAndColor() {
        // 4x2 sensor pixels make two preview pixels: grey 40 on the left, red on the right.
        val y = byteArrayOf(40, 40, 76, 76, 40, 40, 76, 76)
        val stack = LongExposureStack(4, 2)
        stack.add(AstroYuv(4, 2, y, byteArrayOf(128.toByte(), 85), byteArrayOf(128.toByte(), 255.toByte())))
        val grey = 0xFF282828.toInt()
        val plain = stack.previewPixels(0)
        assertEquals(grey, plain[0])
        val red = plain[1]
        assertTrue((red shr 16 and 255) > 250 && (red and 255) < 4 && (red shr 8 and 255) < 4)
        assertArrayEquals(intArrayOf(grey, red), stack.previewPixels(90))
        assertArrayEquals(intArrayOf(red, grey), stack.previewPixels(180))
        assertArrayEquals(intArrayOf(red, grey), stack.previewPixels(270))
        // Two rows tell a turn from a mirror: the top left corner goes top right, bottom right, bottom left.
        val corner = LongExposureStack(4, 4)
        corner.add(AstroYuv(4, 4, ByteArray(16) { if (it in listOf(0, 1, 4, 5)) 40 else 0 }, ByteArray(4) { 128.toByte() }, ByteArray(4) { 128.toByte() }))
        assertEquals(listOf(0, 1, 3, 2), listOf(0, 90, 180, 270).map { corner.previewPixels(it).indexOf(grey) })
    }

    @Test
    fun theVariantNeedsNoRebindAndIsFixedWhileRunning() {
        val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
        val trails = CameraUiState(binding = BindingStatus.BOUND, longExposure = true)
        assertEquals(TrailKind.LIGHT, trails.trailKind)
        val stars = CameraStateReducer.reduce(trails, CameraAction.SetTrailKind(TrailKind.STARS), caps)
        assertTrue(stars.accepted)
        assertEquals(trails.copy(trailKind = TrailKind.STARS), stars.state)
        val running = stars.state.copy(astroCapture = AstroCapture())
        val late = CameraStateReducer.reduce(running, CameraAction.SetTrailKind(TrailKind.LIGHT), caps)
        assertFalse(late.accepted)
        assertEquals(TrailKind.STARS, late.state.trailKind)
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
