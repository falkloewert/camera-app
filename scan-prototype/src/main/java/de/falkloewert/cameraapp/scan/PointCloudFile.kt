package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The colored point cloud of a scan. Version two files from an earlier experiment carry more after the points, which is skipped. */
internal object PointCloudFile {
    private const val PREFIX = "ply\nformat binary_little_endian 1.0\ncomment Room scan v"
    private const val VERTEX = " metres Y-up\nelement vertex "
    private const val FIELDS = "property float x\nproperty float y\nproperty float z\n" +
        "property uchar red\nproperty uchar green\nproperty uchar blue\n"
    private const val END = "end_header\n"
    private const val BYTES = 15

    fun write(output: OutputStream, points: List<Point>) {
        require(points.size in 1..POINT_BUDGET)
        val data = ByteBuffer.allocate(points.size * BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (p in points) {
            require(p.x.isFinite() && p.y.isFinite() && p.z.isFinite())
            data.putFloat(p.x).putFloat(p.y).putFloat(p.z)
            data.put((p.rgb shr 16).toByte()).put((p.rgb shr 8).toByte()).put(p.rgb.toByte())
        }
        output.write("${PREFIX}1$VERTEX${points.size}\n$FIELDS$END".toByteArray())
        output.write(data.array())
    }

    fun read(input: InputStream): List<Point> {
        val stream = DataInputStream(input.buffered())
        fun expect(text: String) = text.forEach { require(stream.read() == it.code) }
        fun line() = buildString {
            while (length < 100) {
                val c = stream.read()
                if (c == 10) return@buildString
                require(c > 0)
                append(c.toChar())
            }
            error("Header line too long")
        }
        expect(PREFIX)
        require(stream.read().toChar() in "12")
        expect(VERTEX)
        val count = requireNotNull(line().toIntOrNull())
        require(count in 1..POINT_BUDGET)
        expect(FIELDS)
        while (line() != END.trimEnd()) Unit
        val data = ByteBuffer.allocate(count * BYTES).order(ByteOrder.LITTLE_ENDIAN)
        stream.readFully(data.array())
        fun color() = data.get().toInt() and 255
        return List(count) {
            Point(data.float, data.float, data.float, (color() shl 16) or (color() shl 8) or color()).also {
                require(it.x.isFinite() && it.y.isFinite() && it.z.isFinite())
            }
        }
    }
}
