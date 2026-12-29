package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A standard binary PLY, in metres relative to the room anchor. Only our own layout is read. */
internal object PointCloudFile {
    private const val PREFIX = "ply\nformat binary_little_endian 1.0\ncomment Room scan v1 metres Y-up\nelement vertex "
    private const val FIELDS = "property float x\nproperty float y\nproperty float z\n" +
        "property uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n"
    private const val BYTES = 15

    fun write(output: OutputStream, points: List<Point>) {
        require(points.size in 1..POINT_BUDGET)
        val data = ByteBuffer.allocate(points.size * BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (p in points) {
            require(p.x.isFinite() && p.y.isFinite() && p.z.isFinite())
            data.putFloat(p.x).putFloat(p.y).putFloat(p.z)
            data.put((p.rgb shr 16).toByte()).put((p.rgb shr 8).toByte()).put(p.rgb.toByte())
        }
        output.write("$PREFIX${points.size}\n$FIELDS".toByteArray())
        output.write(data.array())
    }

    fun read(input: InputStream): List<Point> {
        val stream = input.buffered()
        fun expect(text: String) = text.forEach { require(stream.read() == it.code) }
        expect(PREFIX)
        var count = 0
        repeat(6) {
            val value = stream.read()
            if (value == 10) {
                require(count in 1..POINT_BUDGET)
                expect(FIELDS)
                val data = ByteBuffer.allocate(count * BYTES).order(ByteOrder.LITTLE_ENDIAN)
                DataInputStream(stream).readFully(data.array())
                return List(count) {
                    val x = data.float
                    val y = data.float
                    val z = data.float
                    require(x.isFinite() && y.isFinite() && z.isFinite())
                    val rgb = ((data.get().toInt() and 255) shl 16) or
                        ((data.get().toInt() and 255) shl 8) or (data.get().toInt() and 255)
                    Point(x, y, z, rgb)
                }
            }
            require(value in 48..57)
            count = count * 10 + value - 48
        }
        error("Invalid point count")
    }
}
