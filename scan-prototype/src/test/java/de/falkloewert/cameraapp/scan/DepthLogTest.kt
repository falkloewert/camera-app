package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DepthLogTest {
    @get:Rule val temp = TemporaryFolder()

    private val frame = DepthFrame().apply {
        resize(4, 2)
        k = CameraIntrinsicsData(4, 2, 3f, 3f, 2f, 1f)
        pose = LensPose(Point(1f, 2f, 3f), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
        mm.fill(1500)
    }

    @Test fun keepsFiveImagesASecondInTheFormatTheComputerReads() {
        val file = temp.root.resolve(DEPTH_FILE)
        val log = DepthLog(file, Runnable::run)
        assertTrue(log.wants(1_000_000_000))
        log.add(1_000_000_000, frame, DepthLog.Raw(ShortArray(8) { 1400 }, ByteArray(8) { 9 }))
        assertFalse(log.wants(1_100_000_000))
        assertTrue(log.wants(1_200_000_000))
        log.close()
        DataInputStream(GZIPInputStream(file.inputStream())).use {
            assertEquals(listOf(4, 2), List(2) { _ -> it.readInt() })
            assertEquals(listOf(3f, 3f, 2f, 1f, 1f, 2f, 3f), List(7) { _ -> it.readFloat() })
            it.skipBytes(9 * 4)
            assertEquals(List(8) { 1500 }, List(8) { _ -> it.readShort().toInt() })
            assertTrue(it.readBoolean())
            assertEquals(List(8) { 1400 }, List(8) { _ -> it.readShort().toInt() })
            assertEquals(List(8) { 9 }, List(8) { _ -> it.readByte().toInt() })
            assertEquals(-1, it.read())
        }
    }

    @Test fun abandonedLogLeavesNoFileAndTakesNothingMore() {
        val file = temp.root.resolve(DEPTH_FILE)
        val log = DepthLog(file, Runnable::run)
        log.add(1, frame, null)
        log.abandon()
        assertFalse(file.exists())
        assertFalse(log.wants(Long.MAX_VALUE))
        log.add(2, frame, null)
        assertFalse(file.exists())
    }
}
