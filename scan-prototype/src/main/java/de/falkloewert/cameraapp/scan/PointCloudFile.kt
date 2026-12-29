package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class Scene(val points: List<Point>, val model: Model?)

/** The first element is always the original preview. Version two adds a camera and isotropic splats. */
internal object PointCloudFile {
    private const val PREFIX = "ply\nformat binary_little_endian 1.0\ncomment Room scan v"
    private const val VERTEX = " metres Y-up\nelement vertex "
    private const val FIELDS = "property float x\nproperty float y\nproperty float z\n" +
        "property uchar red\nproperty uchar green\nproperty uchar blue\n"
    private const val CAMERA = "element camera 1\nproperty float x\nproperty float y\nproperty float z\n" +
        "property float back_x\nproperty float back_y\nproperty float back_z\nelement gaussian "
    private const val SHAPE = "property float sigma\nproperty float opacity\n"
    private const val BYTES = 15

    private fun ByteBuffer.vector(p: Point) {
        require(p.x.isFinite() && p.y.isFinite() && p.z.isFinite())
        putFloat(p.x).putFloat(p.y).putFloat(p.z)
    }

    private fun ByteBuffer.point(p: Point) {
        vector(p)
        put((p.rgb shr 16).toByte()).put((p.rgb shr 8).toByte()).put(p.rgb.toByte())
    }

    fun write(output: OutputStream, points: List<Point>, model: Model? = null) {
        require(points.size in 1..POINT_BUDGET)
        val count = model?.splats?.size ?: 0
        if (model != null) require(count in 1..MAX_SPLATS)
        val data = ByteBuffer.allocate(points.size * BYTES + if (model == null) 0 else 24 + count * 23)
            .order(ByteOrder.LITTLE_ENDIAN)
        for (p in points) data.point(p)
        val header = if (model == null) "1$VERTEX${points.size}\n$FIELDS" else {
            data.vector(model.eye)
            data.vector(model.back)
            for (s in model.splats) {
                data.point(s.point)
                data.putFloat(s.sigma).putFloat(s.opacity)
            }
            "2$VERTEX${points.size}\n$FIELDS$CAMERA$count\n$FIELDS$SHAPE"
        }
        output.write("$PREFIX${header}end_header\n".toByteArray())
        output.write(data.array())
    }

    fun read(input: InputStream) = scene(input, preview = true).points

    fun scene(input: InputStream, preview: Boolean = false): Scene {
        val stream = DataInputStream(input.buffered())
        fun expect(text: String) = text.forEach { require(stream.read() == it.code) }
        fun count(limit: Int): Int {
            var n = 0
            repeat(6) {
                val digit = stream.read()
                if (digit == 10) {
                    require(n in 1..limit)
                    return n
                }
                require(digit in 48..57)
                n = n * 10 + digit - 48
            }
            error("Invalid count")
        }
        expect(PREFIX)
        val version = stream.read()
        require(version == 49 || version == 50)
        expect(VERTEX)
        val vertices = count(POINT_BUDGET)
        expect(FIELDS)
        val splats = if (version == 50) {
            expect(CAMERA)
            count(MAX_SPLATS).also { expect(FIELDS + SHAPE) }
        } else 0
        expect("end_header\n")
        val size = vertices * BYTES + if (preview || splats == 0) 0 else 24 + splats * 23
        val data = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        stream.readFully(data.array())
        fun vector() = Point(data.float, data.float, data.float).also {
            require(it.x.isFinite() && it.y.isFinite() && it.z.isFinite())
        }
        fun color() = data.get().toInt() and 255
        fun point() = vector().copy(rgb = (color() shl 16) or (color() shl 8) or color())
        val points = List(vertices) { point() }
        val model = if (preview || splats == 0) null else {
            val eye = vector()
            val back = vector()
            require(back.distance2(Point(0f, 0f, 0f)) in .98f..1.02f)
            Model(eye, back, List(splats) {
                Gaussian(point(), data.float, data.float).also { require(it.sigma in .001f..1f && it.opacity in 0f..1f) }
            })
        }
        return Scene(points, model)
    }
}
