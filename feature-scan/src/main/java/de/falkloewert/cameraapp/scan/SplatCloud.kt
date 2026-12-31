package de.falkloewert.cameraapp.scan

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.exp

/** A row of the data textures. Each splat is one texel at the same place in every layer. */
internal const val SPLAT_COLUMNS = 512
/** Position and opacity, then the six values of the symmetric covariance matrix. */
internal const val SHAPE_LAYERS = 3
internal const val MAX_SPLATS = 1_000_000

/**
 * Trained splats in Brush's PLY layout (the usual one for Gaussian splats), rearranged for the GPU. Metres, Y up.
 * [shape] and [harmonics] are texture arrays: layer by layer, four values per splat. The fourth one of a color stays
 * empty. Colors are half floats, a room of [MAX_SPLATS] would not fit in memory otherwise.
 */
internal class SplatCloud(
    val count: Int,
    val harmonicLayers: Int,
    val centers: FloatArray,
    val shape: FloatBuffer,
    val harmonics: ShortBuffer,
    val start: ScanPose?,
) {
    val rows get() = (count + SPLAT_COLUMNS - 1) / SPLAT_COLUMNS

    /** Where one can walk: the box around the room without the few splats far outside, a little inside its walls. */
    val bounds: ScanBounds by lazy {
        val step = maxOf(1, count / 20_000)
        fun range(axis: Int): ClosedFloatingPointRange<Float> {
            val values = FloatArray((count + step - 1) / step) { centers[it * step * 3 + axis] }.apply { sort() }
            return values[values.size / 100]..values[values.size - 1 - values.size / 100]
        }
        ScanBounds(range(0), range(1), range(2))
    }

    /** Where a visit begins. */
    val entrance: ScanPose by lazy {
        fun ClosedFloatingPointRange<Float>.middle() = (start + endInclusive) / 2
        start ?: ScanPose(Point(bounds.x.middle(), bounds.y.middle(), bounds.z.middle()), 0f, 0f)
    }

    companion object {
        fun read(input: InputStream): SplatCloud {
            val stream = DataInputStream(input.buffered(1 shl 18))
            fun line() = buildString {
                while (true) {
                    val c = stream.read()
                    if (c == '\n'.code) break
                    require(c >= 0 && length < 200) { "Not a splat file" }
                    append(c.toChar())
                }
            }
            require(line() == "ply") { "Not a splat file" }
            var count = 0
            var start: ScanPose? = null
            val names = ArrayList<String>()
            while (true) {
                val words = line().split(' ')
                when (words[0]) {
                    "format" -> require(words[1] == "binary_little_endian")
                    "element" -> {
                        require(words[1] == "vertex" && count == 0)
                        count = words[2].toInt()
                    }
                    "property" -> {
                        require(words[1] == "float")
                        names += words[2]
                    }
                    // Legacy compatibility read path (#468/#472): older files wrote "Room scan start".
                    "comment" -> if (words.drop(1).take(3) in listOf(
                        listOf("3D", "scan", "start"),
                        listOf("Room", "scan", "start"),
                    )) {
                        val v = words.drop(4).map { it.toFloat() }
                        start = ScanPose.looking(Point(v[0], v[1], v[2]), Point(v[3], v[4], v[5]))
                    }
                    "end_header" -> break
                }
            }
            require(count in 1..MAX_SPLATS)
            fun column(name: String) = names.indexOf(name).also { require(it >= 0) { "Missing $name" } }
            val position = IntArray(3) { column("xyz"[it].toString()) }
            val scale = IntArray(3) { column("scale_$it") }
            val rotation = IntArray(4) { column("rot_$it") }
            val opacity = column("opacity")
            // Per color channel, the constant part is separate from the view-dependent rest.
            val rest = names.count { it.startsWith("f_rest_") } / 3
            require(rest in intArrayOf(0, 3, 8, 15))
            val color = IntArray(3) { column("f_dc_$it") } + IntArray(rest * 3) { column("f_rest_${it / 3 + it % 3 * rest}") }

            val layer = (count + SPLAT_COLUMNS - 1) / SPLAT_COLUMNS * SPLAT_COLUMNS
            val centers = FloatArray(count * 3)
            val shape = floats(layer * 4 * SHAPE_LAYERS)
            val harmonics = ByteBuffer.allocateDirect(layer * 4 * (rest + 1) * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            val row = ByteBuffer.allocate(names.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            val values = FloatArray(names.size)
            val m = FloatArray(9)
            for (i in 0 until count) {
                stream.readFully(row.array())
                row.rewind()
                row.asFloatBuffer().get(values)
                for (axis in 0..2) {
                    centers[3 * i + axis] = values[position[axis]]
                    shape.put(4 * i + axis, values[position[axis]])
                }
                shape.put(4 * i + 3, 1 / (1 + exp(-values[opacity])))
                covariance(values, rotation, scale, m)
                val second = 4 * (layer + i)
                shape.put(second, m[0]).put(second + 1, m[1]).put(second + 2, m[2]).put(second + 3, m[4])
                val third = 4 * (2 * layer + i)
                shape.put(third, m[5]).put(third + 1, m[8])
                for (c in color.indices) harmonics.put(4 * (c / 3 * layer + i) + c % 3, half(values[color[c]]))
            }
            return SplatCloud(count, rest + 1, centers, shape, harmonics, start)
        }

        /** R S S Rᵀ from a w-first quaternion and logarithmic axis lengths. */
        private fun covariance(v: FloatArray, rotation: IntArray, scale: IntArray, out: FloatArray) {
            val w = v[rotation[0]]
            val x = v[rotation[1]]
            val y = v[rotation[2]]
            val z = v[rotation[3]]
            val n = 2 / (w * w + x * x + y * y + z * z)
            val r = floatArrayOf(
                1 - n * (y * y + z * z), n * (x * y - w * z), n * (x * z + w * y),
                n * (x * y + w * z), 1 - n * (x * x + z * z), n * (y * z - w * x),
                n * (x * z - w * y), n * (y * z + w * x), 1 - n * (x * x + y * y),
            )
            for (a in 0..2) for (b in a..2) {
                var sum = 0f
                for (k in 0..2) sum += r[3 * a + k] * r[3 * b + k] * exp(2 * v[scale[k]])
                out[3 * a + b] = sum
            }
        }
    }
}

/** Bits of the nearest half float. What is too small becomes zero, what is too large the largest value. */
internal fun half(value: Float): Short {
    val bits = value.toRawBits()
    val magnitude = (bits and Int.MAX_VALUE) + 0x1000
    val half = when {
        magnitude < 0x38800000 -> 0
        magnitude >= 0x47800000 -> 0x7bff
        else -> (magnitude - 0x38000000) ushr 13
    }
    return (bits ushr 16 and 0x8000 or half).toShort()
}

/** Draw order for a view: farthest first. Splats behind the eye are included, the shader drops them. */
internal class DepthOrder(private val centers: FloatArray) {
    private val count = centers.size / 3
    private val keys = IntArray(count)
    private val slots = IntArray(BUCKETS + 1)

    fun sort(direction: Point, out: IntArray) {
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        fun depth(i: Int) = centers[3 * i] * direction.x + centers[3 * i + 1] * direction.y + centers[3 * i + 2] * direction.z
        for (i in 0 until count) {
            val d = depth(i)
            if (d < low) low = d
            if (d > high) high = d
        }
        val scale = (BUCKETS - 1) / (high - low).coerceAtLeast(1e-6f)
        slots.fill(0)
        for (i in 0 until count) {
            val key = ((high - depth(i)) * scale).toInt().coerceIn(0, BUCKETS - 1)
            keys[i] = key
            slots[key + 1]++
        }
        for (b in 0 until BUCKETS) slots[b + 1] += slots[b]
        for (i in 0 until count) out[slots[keys[i]]++] = i
    }

    private companion object { const val BUCKETS = 1 shl 16 }
}
