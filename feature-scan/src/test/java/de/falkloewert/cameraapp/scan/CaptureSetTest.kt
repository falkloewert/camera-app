package de.falkloewert.cameraapp.scan

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CaptureSetTest {
    private val intrinsics = CameraIntrinsicsData(1920, 1080, 1450f, 1450f, 960f, 540f)
    private val sharp = LumaMetrics(110f, 18f)

    private fun poseAt(x: Float, z: Float, yawRad: Float): LensPose {
        val c = cos(yawRad)
        val s = sin(yawRad)
        return LensPose(
            eye = Point(x, 1.5f, z),
            right = Point(c, 0f, -s),
            up = Point(0f, 1f, 0f),
            back = Point(s, 0f, c),
        )
    }

    @Test fun rejectsFastMotionAndAcceptsSteadySweep() {
        val selector = CaptureSelector(maxFrames = 10)
        val p0 = poseAt(0f, 0f, 0f)
        selector.trackMotion(0L, p0)
        assertTrue(selector.wants(0L, p0))
        assertTrue(selector.evaluate(0L, p0, intrinsics, sharp) is CaptureDecision.Keep)

        // Whip 40 degrees in 0.1 s (~400 deg/s) -> must reject as too fast.
        val fast = poseAt(0f, 0f, 0.7f)
        selector.trackMotion(100_000_000L, fast)
        assertTrue(selector.isMovingTooFast())
        assertFalse(selector.wants(300_000_000L, fast))
        assertEquals(1, selector.rejectedFast)

        // Slow 15 degree pan over 1.0 s (~15 deg/s) -> accepted.
        val slowStart = poseAt(0f, 0f, 0.2f)
        selector.trackMotion(1_000_000_000L, slowStart)
        val slowEnd = poseAt(0f, 0f, 0.45f)
        selector.trackMotion(2_000_000_000L, slowEnd)
        assertFalse(selector.isMovingTooFast())
        assertTrue(selector.wants(2_000_000_000L, slowEnd))
        assertTrue(selector.evaluate(2_000_000_000L, slowEnd, intrinsics, sharp) is CaptureDecision.Keep)
    }

    @Test fun rejectsBlurryAndReplacesNearbyWithSharperFrame() {
        val selector = CaptureSelector(maxFrames = 10)
        val p0 = poseAt(0f, 0f, 0f)
        assertTrue(selector.evaluate(0L, p0, intrinsics, LumaMetrics(5f, 20f)) is CaptureDecision.Reject)
        assertTrue(selector.evaluate(0L, p0, intrinsics, LumaMetrics(120f, 0.5f)) is CaptureDecision.Reject)
        assertEquals(2, selector.rejectedBlurry)

        val first = selector.evaluate(0L, p0, intrinsics, LumaMetrics(120f, 8f)) as CaptureDecision.Keep
        assertNull(first.evicted)

        // Same spot with similar sharpness -> rejected as duplicate.
        val nearby = poseAt(0.03f, 0f, 0.02f)
        assertTrue(selector.evaluate(500_000_000L, nearby, intrinsics, LumaMetrics(120f, 9f)) is CaptureDecision.Reject)

        // Same spot with >1.25x sharper frame -> replaces older blurry frame.
        val replaced = selector.evaluate(1_000_000_000L, nearby, intrinsics, LumaMetrics(120f, 14f)) as CaptureDecision.Keep
        assertEquals(first.frame.fileName, replaced.evicted?.fileName)
        assertEquals(1, selector.frames.size)
        assertEquals(1, selector.replacedSharper)
    }

    @Test fun fullBufferEvictsMostRedundantToCoverNewRoomAreas() {
        val selector = CaptureSelector(maxFrames = 6)
        // Fill all 6 slots in one tight cluster (0.15 m apart along X).
        var t = 0L
        for (i in 0 until 6) {
            val p = poseAt(i * 0.15f, 0f, 0f)
            assertTrue(selector.evaluate(t, p, intrinsics, LumaMetrics(110f, 10f + i)) is CaptureDecision.Keep)
            t += 500_000_000L
        }
        assertEquals(6, selector.frames.size)

        // Far corner of the room (3 m away, opposite yaw) MUST evict a redundant frame and be kept.
        val farCorner = poseAt(3.0f, -2.5f, 3.1f)
        assertTrue(selector.wants(t, farCorner))
        val kept = selector.evaluate(t, farCorner, intrinsics, sharp) as CaptureDecision.Keep
        assertNotNull(kept.evicted)
        assertEquals(6, selector.frames.size)
        assertEquals(1, selector.evictedRedundant)
        assertTrue(selector.frames.any { it.pose.eye.x == 3.0f })
    }

    @Test fun oneMinuteWalkGivesManyOverlappingPhotos() {
        val selector = CaptureSelector()
        // Twice around a room looking outward, first a small circle, then a wider one. 60 s, 30 frames per second.
        for (i in 0..1800) {
            val turn = i / 1800f * 4 * Math.PI.toFloat()
            val radius = if (i < 900) .4f else .9f
            val pose = poseAt(radius * cos(turn), radius * sin(turn), -turn)
            val time = i * 33_333_333L
            selector.trackMotion(time, pose)
            if (selector.wants(time, pose)) selector.evaluate(time, pose, intrinsics, sharp)
        }
        assertTrue("${selector.frames.size} photos", selector.frames.size in 80..130)
        assertEquals(0, selector.evictedRedundant)
    }

    @Test fun lumaMetricsDistinguishesSharpPatternFromFlatSurface() {
        val w = 64
        val h = 48
        val rowStride = 72
        val flat = ByteBuffer.allocate(h * rowStride)
        val sharpBuf = ByteBuffer.allocate(h * rowStride)
        for (y in 0 until h) {
            for (x in 0 until w) {
                flat.put(y * rowStride + x, 100.toByte())
                val v = if ((x + y) % 2 == 0) 40 else 200
                sharpBuf.put(y * rowStride + x, v.toByte())
            }
        }
        val flatM = computeLumaMetrics(w, h, flat, rowStride, 1)
        val sharpM = computeLumaMetrics(w, h, sharpBuf, rowStride, 1)
        assertFalse(flatM.usable())
        assertTrue(sharpM.usable())
        assertTrue(sharpM.sharpness > 50f)
    }

    @Test fun lumaMetricsAcceptsSmoothHighResIndoorWallWithEdges() {
        val w = 1920
        val h = 1080
        val buf = ByteBuffer.allocate(w * h)
        // Smoothly shaded indoor wall with a soft 10px edge band (typical denoised 1080p frame).
        for (y in 0 until h) {
            for (x in 0 until w) {
                val panel = if ((x / 180 + y / 180) % 2 == 0) 90 else 135
                buf.put(y * w + x, panel.toByte())
            }
        }
        val m = computeLumaMetrics(w, h, buf, w, 1)
        assertTrue("Expected usable 1080p metrics, got $m", m.usable())
    }

    @Test fun yuv420ToNv21HandlesPaddedStridesAndInterleavedVuOrder() {
        val w = 4
        val h = 2
        val yRow = 6
        val yBuf = ByteBuffer.wrap(
            byteArrayOf(
                10, 11, 12, 13, 99, 99,
                20, 21, 22, 23, 99, 99,
            ),
        )
        // Semi-planar interleaved UV with pixelStride = 2 and padding.
        val uvInterleaved = byteArrayOf(
            // U0, V0, U1, V1, pad, pad
            101, 51, 102, 52, 0, 0,
        )
        val uBuf = ByteBuffer.wrap(uvInterleaved)
        val vBuf = ByteBuffer.wrap(uvInterleaved).apply { position(1) }
        val nv21 = ByteArray(w * h * 3 / 2)
        yuv420ToNv21(w, h, yBuf, yRow, 1, uBuf, 6, 2, vBuf, 6, 2, nv21)
        assertArrayEquals(
            byteArrayOf(
                10, 11, 12, 13,
                20, 21, 22, 23,
                // NV21 order: V0, U0, V1, U1
                51, 101, 52, 102,
            ),
            nv21,
        )
    }

    @Test fun nerfstudioWriterOutputsValidOpenGlTransformsAndBinaryPly() {
        val frame = CapturedFrame(
            id = 0,
            fileName = "frame_0000.jpg",
            pose = LensPose(
                eye = Point(1.25f, 1.5f, -0.75f),
                right = Point(1f, 0f, 0f),
                up = Point(0f, 1f, 0f),
                back = Point(0f, 0f, 1f),
            ),
            intrinsics = intrinsics,
            sharpness = 22.5f,
            timestampNs = 123L,
        )
        val jsonOut = ByteArrayOutputStream()
        NerfstudioWriter.writeTransformsJson(jsonOut, listOf(frame), hasPointsPly = true)
        val json = jsonOut.toString("UTF-8")
        assertTrue(json.contains("\"camera_model\": \"PERSPECTIVE\""))
        assertTrue(json.contains("\"ply_file_path\": \"points3d.ply\""))
        assertTrue(json.contains("\"file_path\": \"images/frame_0000.jpg\""))
        assertTrue(json.contains("[1.000000, 0.000000, 0.000000, 1.250000]"))
        assertTrue(json.contains("[0.000000, 1.000000, 0.000000, 1.500000]"))
        assertTrue(json.contains("[0.000000, 0.000000, 1.000000, -0.750000]"))

        val plyOut = ByteArrayOutputStream()
        val pt = Point(-1.5f, 0.25f, 2.0f, 0x123456)
        NerfstudioWriter.writePointsPly(plyOut, listOf(pt))
        val bytes = plyOut.toByteArray()
        val headerEnd = bytes.toString(Charsets.US_ASCII).indexOf("end_header\n") + "end_header\n".length
        assertEquals(15, bytes.size - headerEnd)
        val payload = ByteBuffer.wrap(bytes, headerEnd, 15).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1.5f, payload.float, 1e-6f)
        assertEquals(0.25f, payload.float, 1e-6f)
        assertEquals(2.0f, payload.float, 1e-6f)
        assertEquals(0x12, payload.get().toInt() and 255)
        assertEquals(0x34, payload.get().toInt() and 255)
        assertEquals(0x56, payload.get().toInt() and 255)

        val metaOut = ByteArrayOutputStream()
        NerfstudioWriter.writeMetaJson(metaOut, listOf(frame), listOf(pt), 12_345L)
        val meta = metaOut.toString("UTF-8")
        assertTrue(meta.contains("\"frameCount\": 1"))
        assertTrue(meta.contains("\"width\": 1920"))
    }
}
