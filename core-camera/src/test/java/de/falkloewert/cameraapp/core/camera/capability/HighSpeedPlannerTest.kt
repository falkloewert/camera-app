package de.falkloewert.cameraapp.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighSpeedPlannerTest {

    @Test
    fun bestFpsPrefersHighestUpperBound() {
        val best = HighSpeedPlanner.bestFps(listOf(FpsRange(30, 120), FpsRange(30, 240), FpsRange(60, 60)))
        assertEquals(FpsRange(30, 240), best)
    }

    @Test
    fun bestFpsPrefersFixedRangeOnTie() {
        val best = HighSpeedPlanner.bestFps(listOf(FpsRange(120, 240), FpsRange(240, 240), FpsRange(30, 240)))
        assertEquals(FpsRange(240, 240), best)
    }

    @Test
    fun bestFpsOfNothingIsNull() {
        assertNull(HighSpeedPlanner.bestFps(emptyList()))
    }

    @Test
    fun planOrdersFhdThenHdThenRest() {
        val profiles = listOf(
            HighSpeedProfile(VideoQuality.SD, listOf(FpsRange(120, 120))),
            HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(120, 120))),
            HighSpeedProfile(VideoQuality.UHD, listOf(FpsRange(60, 60))),
            HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(120, 240), FpsRange(240, 240))),
        )
        val plan = HighSpeedPlanner.plan(profiles)
        assertEquals(listOf(VideoQuality.FHD, VideoQuality.HD, VideoQuality.SD, VideoQuality.UHD), plan.map { it.quality })
        assertEquals(FpsRange(240, 240), plan.first().fps)
    }

    @Test
    fun planKeepsQualityWithoutRangesWithNullFps() {
        val plan = HighSpeedPlanner.plan(listOf(HighSpeedProfile(VideoQuality.FHD, emptyList())))
        assertEquals(listOf(HighSpeedPlan(VideoQuality.FHD, null)), plan)
    }

    @Test
    fun planOfNothingIsEmpty() {
        assertTrue(HighSpeedPlanner.plan(emptyList()).isEmpty())
    }

    private val pixelLike = listOf(
        HighSpeedProfile(VideoQuality.FHD, listOf(FpsRange(30, 120), FpsRange(120, 120), FpsRange(30, 240), FpsRange(240, 240))),
    )

    @Test
    fun prefer120WithPreviewFallbackAndRespectExplicitChoices() {
        assertEquals(listOf(120, 240), HighSpeedPlanner.attempts(pixelLike, null).map { it.fps?.lower })
        assertEquals(240, HighSpeedPlanner.attempts(pixelLike, 240).first().fps?.upper)
        assertEquals(240, HighSpeedPlanner.preferredRate(listOf(240), 120))
        assertNull(HighSpeedPlanner.preferredRate(emptyList(), null))
        val hd = HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(240, 240)))
        assertEquals(listOf(120, 240, 240), HighSpeedPlanner.attempts(pixelLike + hd, null).map { it.fps?.upper })
    }

    @Test
    fun planTakesRangeOfTargetFpsPreferringFixed() {
        assertEquals(FpsRange(120, 120), HighSpeedPlanner.plan(pixelLike, targetFps = 120).single().fps)
    }

    @Test
    fun planFallsBackToBestWhenTargetIsNotOffered() {
        assertEquals(FpsRange(240, 240), HighSpeedPlanner.plan(pixelLike, targetFps = 960).single().fps)
    }

    @Test
    fun ratesAreDistinctUpperBoundsOfFirstPlannedQuality() {
        val profiles = pixelLike + HighSpeedProfile(VideoQuality.HD, listOf(FpsRange(480, 480)))
        assertEquals(listOf(120, 240), HighSpeedPlanner.rates(profiles))
    }

    @Test
    fun ratesOfNothingAreEmpty() {
        assertTrue(HighSpeedPlanner.rates(emptyList()).isEmpty())
    }
}
