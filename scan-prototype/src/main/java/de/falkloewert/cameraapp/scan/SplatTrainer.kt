package de.falkloewert.cameraapp.scan

import kotlin.math.*

internal const val MAX_SPLATS = 40_000
internal data class Gaussian(val point: Point, val sigma: Float, val opacity: Float)
internal data class Model(val eye: Point, val back: Point, val splats: List<Gaussian>)

internal class Kernel(val center: Point, val base: Float) {
    var r = (center.rgb shr 16) / 255f
    var g = (center.rgb shr 8 and 255) / 255f
    var b = (center.rgb and 255) / 255f
    var opacity = .72f
    var sigma = base
    var u = 0f
    var v = 0f
    var radius = 0f

    fun freeze(): Gaussian {
        fun channel(value: Float) = (value * 255f).roundToInt().coerceIn(0, 255)
        return Gaussian(center.copy(rgb = (channel(r) shl 16) or (channel(g) shl 8) or channel(b)), sigma, opacity)
    }
}

/** Fixed depth-derived centers, isotropic 3D scales and view-independent color.
 * The two passes replay front-to-back compositing without keeping a per-pixel list of hits.
 */
internal class SplatFit(private val kernels: List<Kernel>, pixels: Int) {
    var coverage = 0f
        private set
    private val order = LongArray(kernels.size)
    private val canvas = FloatArray(pixels * 3)
    private val remaining = FloatArray(pixels * 3)
    private val transmission = FloatArray(pixels)
    private val weights = FloatArray(1025) { exp(-4.5f * it / 1024) }

    fun step(view: Keyframe, rate: Float): Float {
        val pose = view.pose
        var count = 0
        for (i in kernels.indices) {
            val k = kernels[i]
            val z = -pose.along(k.center, pose.back)
            if (z < .2f) continue
            k.u = view.cx + view.fx * pose.along(k.center, pose.right) / z - .5f
            k.v = view.cy - view.fy * pose.along(k.center, pose.up) / z - .5f
            if (k.u < 0 || k.v < 0 || k.u >= view.w || k.v >= view.h) continue
            k.radius = (.5f * (view.fx + view.fy) * k.sigma / z).coerceIn(.55f, 6f)
            order[count++] = (z.toBits().toLong() shl 32) or i.toLong()
        }
        order.sort(0, count)
        canvas.fill(0f)
        pass(view, count, 0f)
        canvas.copyInto(remaining)
        var loss = 0f
        var valid = 0
        var covered = 0
        for (i in view.rgb.indices) {
            val color = view.rgb[i]
            for (j in 0..2) {
                val idx = 3 * i + j
                val error = if (view.depth[i] > 0) canvas[idx] - (color shr (16 - 8 * j) and 255) / 255f else 0f
                canvas[idx] = error
                loss += error * error
            }
            if (view.depth[i] > 0) {
                valid++
                if (transmission[i] < .6f) covered++
            }
        }
        coverage = covered.toFloat() / max(1, valid)
        if (rate > 0) pass(view, count, rate)
        return loss / max(1, valid * 3)
    }

    private fun pass(view: Keyframe, count: Int, rate: Float) {
        transmission.fill(1f)
        for (slot in 0 until count) {
            val k = kernels[order[slot].toInt()]
            val span = 3 * k.radius
            val inv = 1f / (span * span)
            val left = max(0, (k.u - span).toInt())
            val right = min(view.w - 1, (k.u + span).toInt())
            val bottom = min(view.h - 1, (k.v + span).toInt())
            var red = 0f
            var green = 0f
            var blue = 0f
            var opacity = 0f
            var scale = 0f
            var mass = .1f
            for (y in max(0, (k.v - span).toInt())..bottom) {
                val dy = (y - k.v) * (y - k.v)
                for (x in left..right) {
                    val pixel = y * view.w + x
                    val t = transmission[pixel]
                    if (t < .003f) continue
                    val d = ((x - k.u) * (x - k.u) + dy) * inv
                    if (d >= 1f) continue
                    val weight = weights[(d * 1024).toInt()]
                    val alpha = k.opacity * weight
                    val contribution = t * alpha
                    transmission[pixel] = t - contribution
                    val i = 3 * pixel
                    if (rate == 0f) {
                        canvas[i] += contribution * k.r
                        canvas[i + 1] += contribution * k.g
                        canvas[i + 2] += contribution * k.b
                        continue
                    }
                    // Remaining composite includes transmittance through this Gaussian.
                    remaining[i] -= contribution * k.r
                    remaining[i + 1] -= contribution * k.g
                    remaining[i + 2] -= contribution * k.b
                    if (view.depth[pixel] <= 0) continue
                    val er = canvas[i]
                    val eg = canvas[i + 1]
                    val eb = canvas[i + 2]
                    red += contribution * er
                    green += contribution * eg
                    blue += contribution * eb
                    val behind = er * remaining[i] + eg * remaining[i + 1] + eb * remaining[i + 2]
                    val da = t * (er * k.r + eg * k.g + eb * k.b) - behind / (1 - alpha)
                    opacity += da * weight
                    scale += da * alpha * 9 * d
                    mass += contribution
                }
            }
            if (rate == 0f) continue
            val lr = rate / mass
            k.r = (k.r - lr * red).coerceIn(0f, 1f)
            k.g = (k.g - lr * green).coerceIn(0f, 1f)
            k.b = (k.b - lr * blue).coerceIn(0f, 1f)
            k.opacity = (k.opacity - .25f * lr * opacity).coerceIn(.05f, .97f)
            k.sigma = (k.sigma * (1f - .12f * lr * scale)).coerceIn(k.base * .55f, k.base * 1.65f)
        }
    }
}

internal class SplatTrainer {
    var before = 0f
    var after = 0f
    var outcome = "insufficient"
    var coverage = 0f

    fun train(views: List<Keyframe>, advance: (Int) -> Boolean): Model? {
        if (views.size < MIN_VIEWS) return null
        // Reserve one view for an independent reconstruction check, including during seeding.
        val check = views[views.size / 2]
        val training = views.filter { it !== check }
        val kernels = ArrayList<Kernel>()
        val used = HashSet<Long>()
        // Interleave all views so the first wall cannot consume the entire budget.
        val stride = max(1, ceil(sqrt(training.sumOf { it.rgb.size }.toFloat() / (MAX_SPLATS * 4))).toInt())
        val random = kotlin.random.Random(42)
        val neighbors = training.map { frame ->
            training.filter { it.pose.eye.distance2(frame.pose.eye) >= .055f * .055f }
        }
        for (row in 0 until training.maxOf { it.h } step stride) {
            if (!advance(0)) { outcome = "cancelled"; return null }
            for ((index, frame) in training.withIndex()) {
                val y = row + index % stride
                if (y >= frame.h) continue
                for (x in (index * 5 % stride) until frame.w step stride) {
                    val i = y * frame.w + x
                    val z = frame.depth[i]
                    if (z <= 0f) continue
                    val p = frame.unproject(x, y, z)
                    fun cell(v: Float) = (v * 60).roundToLong() and 0x1fffffL
                    val key = (cell(p.x) shl 42) or (cell(p.y) shl 21) or cell(p.z)
                    if (key in used || neighbors[index].none { it.supports(p) }) continue
                    used.add(key)
                    val sigma = (z * 1.55f / frame.fx).coerceIn(.012f, .05f)
                    // Uniform reservoir, even for long sweeps with many distinct surfaces.
                    val slot = if (kernels.size < MAX_SPLATS) kernels.size else random.nextInt(used.size)
                    if (slot < MAX_SPLATS) {
                        val k = Kernel(p.copy(rgb = frame.rgb[i]), sigma)
                        if (slot == kernels.size) kernels.add(k) else kernels[slot] = k
                    }
                }
            }
        }
        if (kernels.size < 256) return null
        val fit = SplatFit(kernels, views.maxOf { it.rgb.size })
        before = fit.step(check, 0f)
        val steps = training.size * 3
        repeat(steps) { i ->
            if (!advance(5 + i * 90 / steps)) { outcome = "cancelled"; return null }
            val index = if (i / training.size == 1) training.lastIndex - i % training.size else i % training.size
            fit.step(training[index], .46f - .28f * i / steps)
        }
        after = fit.step(check, 0f)
        coverage = fit.coverage
        if (coverage < .25f || !after.isFinite() || after > before * 1.05f) { outcome = "validation"; return null }
        val start = training[training.size / 2].pose
        outcome = "trained"
        return Model(start.eye, start.back, kernels.map { it.freeze() })
    }
}
