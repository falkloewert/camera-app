package de.falkloewert.cameraapp.v2.sweep

import org.junit.Assert.assertEquals
import org.junit.Test

class ShortExposureTest {
    private fun of(ms: Double, iso: Int) = shortExposure((ms * 1_000_000).toLong(), iso, 4_000_000, 3200)

    @Test fun `bright scenes stay as metered`() = assertEquals(1_000_000L to 50, of(1.0, 50))

    @Test fun `the same light in less time`() = assertEquals(4_000_000L to 500, of(20.0, 100))

    @Test fun `dim scenes get longer again once the gain is used up`() = assertEquals(8_000_000L to 3200, of(32.0, 800))

    @Test fun `dark scenes stay short enough for a turn and get darker`() = assertEquals(16_666_667L to 3200, of(33.0, 6400))
}
