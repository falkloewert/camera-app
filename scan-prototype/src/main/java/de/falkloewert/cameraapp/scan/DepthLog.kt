package de.falkloewert.cameraapp.scan

import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executor
import java.util.zip.GZIPOutputStream

private const val INTERVAL_NS = 200_000_000L

/**
 * Debug builds keep some depth images beside the photos, so a real scan can be replayed when the mesh is wrong.
 * They never leave the phone on their own and vanish with the scan. The raw image shows whether it would do better.
 */
internal class DepthLog(private val file: File, private val writer: Executor) {
    class Raw(val mm: DepthGrid, val confidence: ByteArray)

    private var out: DataOutputStream? = null
    private var last = 0L
    private var broken = false

    fun wants(timestampNs: Long) = !broken && timestampNs - last >= INTERVAL_NS

    /** Big-endian: size, lens, pose, smoothed depth, then a flag with raw depth and confidence. */
    fun add(timestampNs: Long, frame: DepthFrame, raw: Raw?) {
        last = timestampNs
        val smooth = frame.mm.clone()
        val rough = raw?.let { ShortArray(it.mm.width * it.mm.height).also(it.mm::copyTo) }
        val sure = raw?.confidence
        val k = frame.k
        val p = frame.pose
        writer.execute {
            if (broken) return@execute
            try {
                val o = out ?: DataOutputStream(GZIPOutputStream(file.outputStream().buffered(), 1 shl 15)).also { out = it }
                o.writeInt(k.width)
                o.writeInt(k.height)
                for (v in floatArrayOf(k.fx, k.fy, k.cx, k.cy)) o.writeFloat(v)
                for (v in listOf(p.eye, p.right, p.up, p.back)) {
                    o.writeFloat(v.x)
                    o.writeFloat(v.y)
                    o.writeFloat(v.z)
                }
                o.write(bytes(smooth))
                val complete = rough != null && sure != null && rough.size == smooth.size && sure.size == smooth.size
                o.writeBoolean(complete)
                if (complete) {
                    o.write(bytes(checkNotNull(rough)))
                    o.write(checkNotNull(sure))
                }
            } catch (_: Exception) {
                broken = true
                close()
            }
        }
    }

    private fun bytes(values: ShortArray): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(values.size * 2)
        buffer.asShortBuffer().put(values)
        return buffer.array()
    }

    /** After the last write, on the same thread or once the writer has ended. */
    fun close() {
        runCatching { out?.close() }
        out = null
    }
}
