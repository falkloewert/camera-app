package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.LensKind
import de.falkloewert.cameraapp.core.camera.capability.PhysicalLens
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomOverviewTest {

    private val tele = PhysicalLens("4", 17.9f, 5f, LensKind.TELE)

    /** The default device with [lenses] on its back and front camera. */
    private fun caps(vararg lenses: PhysicalLens) = FakeCameraEngine.DEFAULT_CAPABILITIES.let { default ->
        default.copy(cameras = default.cameras.map { it.copy(physicalLenses = lenses.toList()) })
    }

    private fun planned(state: CameraUiState, caps: CameraCapabilities = caps(tele), failed: Set<LensFacing> = emptySet()) =
        bindPlan(state, caps, 1, extensionsAvailable = true, overviewFailed = failed).overviewLens

    @Test
    fun theOverviewComesAt15AndGoesBelow14() {
        assertFalse(zoomOverviewShown(14.9f, shown = false))
        assertTrue(zoomOverviewShown(15f, shown = false))
        assertTrue(zoomOverviewShown(14f, shown = true))
        assertFalse(zoomOverviewShown(13.9f, shown = true))
    }

    @Test
    fun itTakesTheWidestTele() {
        val main = PhysicalLens("2", 6.9f, 1f, LensKind.MAIN)
        val crop = PhysicalLens("6", 17.9f, 10f, LensKind.TELE)
        assertEquals(tele, caps(main, crop, tele).forFacing(LensFacing.BACK)!!.overviewLens())
        assertEquals(null, caps(main).forFacing(LensFacing.BACK)!!.overviewLens())
    }

    @Test
    fun onlyTheNormalBackPhotoSessionBindsIt() {
        val state = CameraUiState(binding = BindingStatus.BOUND)
        assertEquals(tele, planned(state))
        assertEquals(null, planned(state.copy(lens = LensFacing.FRONT)))
        assertEquals(null, planned(state.copy(mode = CaptureMode.VIDEO)))
        assertEquals(null, planned(state.copy(dual = true)))
        assertEquals(null, planned(state.copy(astroMode = true)))
        assertEquals(null, planned(state.copy(nightMode = true)))
        assertEquals(null, planned(state, failed = setOf(LensFacing.BACK)))
    }

    @Test
    fun yuvBecomesColoursTurnedClockwise() {
        // 2x2 grey ramp with neutral chroma: a b / c d.
        val y = ByteBuffer.wrap(byteArrayOf(10, 20, 30, 40))
        val neutral = ByteBuffer.wrap(byteArrayOf(128.toByte()))
        fun grey(value: Int) = (0xFF shl 24) or (value shl 16) or (value shl 8) or value
        fun turned(rotation: Int) = IntArray(4).also { yuvToArgb(2, 2, y, 2, neutral, neutral, 1, 1, rotation, it) }
        assertArrayEquals(intArrayOf(grey(10), grey(20), grey(30), grey(40)), turned(0))
        assertArrayEquals(intArrayOf(grey(30), grey(10), grey(40), grey(20)), turned(90))
        assertArrayEquals(intArrayOf(grey(40), grey(30), grey(20), grey(10)), turned(180))
        assertArrayEquals(intArrayOf(grey(20), grey(40), grey(10), grey(30)), turned(270))
    }

    @Test
    fun yuvRedStaysRed() {
        val out = IntArray(1)
        fun buffer(value: Int) = ByteBuffer.wrap(byteArrayOf(value.toByte()))
        yuvToArgb(1, 1, buffer(76), 1, buffer(85), buffer(255), 1, 1, 0, out)
        val red = out[0] shr 16 and 0xFF
        val green = out[0] shr 8 and 0xFF
        val blue = out[0] and 0xFF
        assertTrue("r=$red g=$green b=$blue", red > 250 && green < 5 && blue < 5)
    }
}
