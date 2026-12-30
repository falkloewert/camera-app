package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The colored point cloud of a scan. Version two files from an earlier experiment carry more after the points, which is skipped. */
internal object PointCloudFile {
    private const val PREFIX = "ply\nformat binary_little_endian 1.0\ncomment 3D scan v"
    private const val LEGACY_PREFIX = "ply\nformat binary_little_endian 1.0\ncomment Room scan v"
    private const val VERTEX = " metres Y-up\nelement vertex "
    private val HEADER_LINES = PREFIX.replace("\ncomment ", "\n").lines().dropLast(1) +
        listOf(
            "property float x",
            "property float y",
            "property float z",
            "property uchar red",
            "property uchar green",
            "property uchar blue",
        )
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
        output.write("${PREFIX}1$VERTEX${points.size}\n${HEADER_LINES.drop(2).joinToString("\n")}\n$END".toByteArray())
        output.write(data.array())
    }

    fun read(input: InputStream): List<Point> {
        val stream = DataInputStream(input.buffered())
        fun line() = buildString {
            while (length < 100) {
                val c = stream.read()
                if (c == 10) return@buildString
                require(c > 0)
                append(c.toChar())
            }
            error("Header line too long")
        }
        require(line() == "ply")
        require(line() == "format binary_little_endian 1.0")
        val comment = line()
        val rest = when {
            comment.startsWith("comment 3D scan v") -> comment.removePrefix("comment 3D scan v")
            comment.startsWith("comment Room scan v") -> comment.removePrefix("comment Room scan v")
            else -> error("Not a scan point cloud")
        }
        require(rest.firstOrNull() in listOf('1', '2'))
        require(rest.endsWith(" metres Y-up"))
        val element = line()
        require(element.startsWith("element vertex "))
        val count = requireNotNull(element.removePrefix("element vertex ").toIntOrNull())
        require(count in 1..POINT_BUDGET)
        val fields = ArrayList<String>()
        while (true) {
            val next = line()
            if (next == "end_header") break
            fields += next
        }
        require(fields == HEADER_LINES.drop(2))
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
