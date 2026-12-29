package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Test

class SplatTrainerTest {
    private fun wall(offset: Float, color: Int = 0xc07758): Keyframe {
        val pose = LensPose(Point(offset, 0f, 0f), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
        val rgb = IntArray(80 * 48) { if ((it % 80 + (offset * 40).toInt()) % 12 < 6) color else 0x4290de }
        return Keyframe(pose, 80, 48, 80f, 80f, 40f, 24f, rgb, FloatArray(rgb.size) { 2f })
    }

    @Test fun weakFramesAndDuplicateViewsAreRejected() {
        val keyframes = Keyframes()
        val frame = wall(0f)
        assertTrue(frame.usable())
        assertTrue(keyframes.wants(0L, frame.pose))
        keyframes.add(frame)
        assertFalse(keyframes.wants(500_000_000L, frame.pose))
        assertTrue(keyframes.wants(500_000_000L, wall(.11f).pose))
        frame.rgb.fill(0x707070)
        assertFalse(frame.usable())
    }

    @Test fun projectionUsesCameraAxesAndRejectsOcclusion() {
        val frame = wall(.2f)
        assertTrue(frame.supports(frame.unproject(13, 24, 2f)))
        assertFalse(frame.supports(frame.unproject(13, 24, 3f)))
        assertFalse(frame.supports(Point(0f, 0f, 1f)))
    }

    @Test fun gradientsMoveColorScaleAndOpacityAndReduceImageError() {
        val frame = wall(0f)
        frame.rgb.fill(0xff0000)
        val kernel = Kernel(Point(0f, 0f, -2f, 0x880000), .05f)
        val fit = SplatFit(listOf(kernel), frame.rgb.size)
        val initial = fit.step(frame, 0f)
        fit.step(frame, .3f)
        assertTrue(kernel.r > .54f && kernel.opacity > .72f && kernel.sigma > .05f)
        assertTrue(fit.step(frame, 0f) < initial)
    }

    @Test fun independentViewImprovesAndPureRotationCannotBuildAModel() {
        val fit = SplatTrainer()
        assertNull(fit.train(List(6) { wall(0f) }) { true })
        val frames = List(7) { wall((it - 3) * .1f) }
        assertNull(fit.train(frames) { it < 5 })
        assertEquals("cancelled", fit.outcome)
        val result = fit.train(frames) { true }
        assertNotNull(result)
        assertTrue("before=${fit.before} after=${fit.after}", fit.after < fit.before)
        assertTrue(result!!.splats.size in 256..MAX_SPLATS)
    }
}
