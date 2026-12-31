package de.falkloewert.cameraapp.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepFullTest {
    @Test fun `matches stored photos to the path by timestamp`() {
        val way = "timestamp,x,y,turn,zoom\n1000,0.0,0.0,0.0,0.0\n2000,1.0,-0.5,0.2,0.0\n"
        val frames = "file,timestamp,exposure\n,900,1\n0001.jpg,1500,1\n0002.jpg,2000,1\n0003.jpg,2500,1\n"

        val poses = sweepFramePoses(way, frames)

        assertEquals(listOf("0001.jpg", "0002.jpg", "0003.jpg"), poses.map { it.file })
        assertEquals(0.5f, poses[0].x, 0.001f)
        assertEquals(-0.25f, poses[0].y, 0.001f)
        assertEquals(0.1f, poses[0].turn, 0.001f)
        assertEquals(1f, poses[1].x, 0.001f)
        assertEquals(1f, poses[2].x, 0.001f)
        assertEquals(-0.5f, poses[2].y, 0.001f)
    }

    @Test fun `empty files give no poses`() {
        assertTrue(sweepFramePoses("", "").isEmpty())
    }
}
