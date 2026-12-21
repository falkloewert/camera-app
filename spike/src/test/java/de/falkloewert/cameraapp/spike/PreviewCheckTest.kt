package de.falkloewert.cameraapp.spike

import de.falkloewert.cameraapp.spike.scan.PreviewCheck
import de.falkloewert.cameraapp.spike.scan.packPlane
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class PreviewCheckTest {
    @Test fun blackOutputWithBrightInputSwitchesOnlyAfterTwoConsecutiveFailures() {
        val check = PreviewCheck()
        check.record(100, 0)
        check.record(110, 108)
        check.record(100, 0)
        assertFalse(check.direct)
        check.record(90, 2)
        assertTrue(check.direct)
        check.record(100, 95)
        assertTrue(check.direct)
        assertNull(check.warning)
        assertEquals(3, check.dark)
    }

    @Test fun darknessAndMissingFramesDoNotTriggerFallback() {
        val check = PreviewCheck()
        check.record(50, 0)
        check.record(null, 0)
        check.record(50, 0)
        repeat(3) { check.record(16, 1) }
        assertFalse(check.direct)
        assertNotNull(check.warning)
        assertEquals(1, check.missing)
        check.record(80, 60)
        assertNull(check.warning)
    }

    @Test fun warnsIfBothPathsFail() {
        val check = PreviewCheck()
        repeat(3) { check.record(80, 0) }
        assertTrue(check.direct)
        assertNotNull(check.warning)
    }

    @Test fun packsPaddedAndInterleavedPlanesWithoutReadingPastLastPixel() {
        val dst = ByteBuffer.allocateDirect(8)
        for (stride in 1..2) {
            val src = ByteBuffer.wrap(byteArrayOf(0, 1, 2, 3, 0, 4, 5, 6))
            src.position(1)
            packPlane(src, 4, stride, 2, 2, dst)
            assertEquals(1, src.position())
            assertEquals(4, dst.remaining())
            assertArrayEquals(
                byteArrayOf(1, (1 + stride).toByte(), 4, (4 + stride).toByte()),
                ByteArray(4).also { dst.get(it) },
            )
        }
    }
}
