package de.falkloewert.cameraapp.scan

import android.annotation.SuppressLint
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.util.Half
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/** Opening angle along the longer side of the screen. */
private const val FIELD_OF_VIEW = 1.35f

/** Share of the pixels per side while moving. The eye does not miss them then, and a still picture is sharp again. */
private const val MOVING_SCALE = .55f

/** How far one screen pixel is at one metre distance, seen from [RoomPose]. */
internal fun focalLength(width: Int, height: Int) = max(width, height) / (2 * tan(FIELD_OF_VIEW / 2))

/**
 * Draws the splats like Brush renders them while training, so the room looks as it was fitted: every splat is a flat,
 * turned ellipse, blended from far to near. Colors depend on the eye's position only and are computed once per frame
 * and splat in a pass of their own. The draw order comes from another thread and may lag a few frames behind.
 */
internal class SplatRenderer(private val cloud: SplatCloud, start: RoomPose, private val redraw: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var pose = start
    /** Trades sharpness for speed. */
    @Volatile var moving = false
    private var width = 1
    private var height = 1
    private var colorPass = 0
    private var splatPass = 0
    private var shape = 0
    private var harmonics = 0
    private var colors = 0
    private var colorTarget = 0
    private var instances = 0
    private var coarseTarget = 0
    private var coarse = 0
    private var coloredFrom: Point? = null

    private val free = AtomicReference(Order(cloud.count))
    private val sorted = AtomicReference<Order?>(null)
    private val wanted = LinkedBlockingDeque<Point>()
    private var sortedFor: Point? = null
    private var drawable = false

    /** Written by the sorting thread, read by the GL thread, handed over through [free] and [sorted]. */
    private class Order(count: Int) {
        val indices = IntArray(count)
        val buffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    }

    private val sorter = thread(name = "splat-sort") {
        val order = DepthOrder(cloud.centers)
        try {
            while (true) {
                val direction = wanted.takeLast()
                wanted.clear()
                val target = free.getAndSet(null) ?: Order(cloud.count)
                order.sort(direction, target.indices)
                target.buffer.clear()
                target.buffer.put(target.indices).flip()
                sorted.getAndSet(target)?.let(free::set)
                redraw()
            }
        } catch (_: InterruptedException) {
            // Closed.
        }
    }

    fun close() = sorter.interrupt()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        shape = texture(SHAPE_LAYERS, GL_RGBA32F, GL_FLOAT, cloud.shape.rewind())
        harmonics = texture(cloud.harmonicLayers, GL_RGBA16F, GL_HALF_FLOAT, halves(cloud.harmonics))
        val ids = IntArray(1)
        glGenFramebuffers(1, ids, 0)
        coarseTarget = ids[0]
        coarse = 0
        glGenFramebuffers(1, ids, 0)
        colorTarget = ids[0]
        glBindFramebuffer(GL_FRAMEBUFFER, colorTarget)
        // Colors may exceed white before blending. Half floats keep that, bytes are the fallback.
        colors = targetTexture(GL_RGBA16F, SPLAT_COLUMNS, cloud.rows)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) colors = targetTexture(GL_RGBA8, SPLAT_COLUMNS, cloud.rows)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)

        colorPass = glProgram(FULL_SCREEN, COLOR_FRAGMENT.replace("LAYERS", cloud.harmonicLayers.toString()))
        splatPass = glProgram(SPLAT_VERTEX.replace("COLUMN_BITS", SPLAT_COLUMNS.countTrailingZeroBits().toString()), SPLAT_FRAGMENT)
        glGenBuffers(1, ids, 0)
        instances = ids[0]
        glBindBuffer(GL_ARRAY_BUFFER, instances)
        glBufferData(GL_ARRAY_BUFFER, cloud.count * 4, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribIPointer(0, 1, GL_UNSIGNED_INT, 0, 0)
        glVertexAttribDivisor(0, 1)
        glClearColor(0f, 0f, 0f, 1f)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        coloredFrom = null
        sortedFor = null
        drawable = false
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        if (coarse != 0) glDeleteTextures(1, intArrayOf(coarse), 0)
        glBindFramebuffer(GL_FRAMEBUFFER, coarseTarget)
        coarse = targetTexture(GL_RGBA8, coarse(w), coarse(h))
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    private fun coarse(side: Int) = (side * MOVING_SCALE).roundToInt().coerceAtLeast(1)

    override fun onDrawFrame(gl: GL10?) {
        val now = pose
        val forward = now.forward
        // The order depends on the direction alone. About one degree of difference is not visible.
        if (sortedFor?.let { it.distance2(forward) < 3e-4f } != true) {
            sortedFor = forward
            wanted.add(forward)
        }
        sorted.getAndSet(null)?.let {
            glBufferSubData(GL_ARRAY_BUFFER, 0, cloud.count * 4, it.buffer)
            free.set(it)
            drawable = true
        }
        if (coloredFrom != now.eye) {
            coloredFrom = now.eye
            glBindFramebuffer(GL_FRAMEBUFFER, colorTarget)
            glViewport(0, 0, SPLAT_COLUMNS, cloud.rows)
            glDisable(GL_BLEND)
            glUseProgram(colorPass)
            bind(colorPass, "shape", 0, GL_TEXTURE_2D_ARRAY, shape)
            bind(colorPass, "harmonics", 1, GL_TEXTURE_2D_ARRAY, harmonics)
            glUniform3f(glGetUniformLocation(colorPass, "eye"), now.eye.x, now.eye.y, now.eye.z)
            glDrawArrays(GL_TRIANGLES, 0, 3)
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
        }
        val quick = moving
        val w = if (quick) coarse(width) else width
        val h = if (quick) coarse(height) else height
        glBindFramebuffer(GL_FRAMEBUFFER, if (quick) coarseTarget else 0)
        glViewport(0, 0, w, h)
        glClear(GL_COLOR_BUFFER_BIT)
        if (drawable) drawSplats(now, w, h)
        if (quick) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0)
            glBlitFramebuffer(0, 0, w, h, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_LINEAR)
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
        }
    }

    private fun drawSplats(now: RoomPose, w: Int, h: Int) {
        glEnable(GL_BLEND)
        glUseProgram(splatPass)
        bind(splatPass, "shape", 0, GL_TEXTURE_2D_ARRAY, shape)
        bind(splatPass, "colors", 1, GL_TEXTURE_2D, colors)
        fun vector(name: String, p: Point) = glUniform3f(glGetUniformLocation(splatPass, name), p.x, p.y, p.z)
        vector("eye", now.eye)
        vector("right", now.right)
        vector("up", now.up)
        vector("forward", now.forward)
        glUniform2f(glGetUniformLocation(splatPass, "screen"), w.toFloat(), h.toFloat())
        glUniform1f(glGetUniformLocation(splatPass, "focal"), focalLength(w, h))
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, cloud.count)
    }

    private fun bind(program: Int, name: String, unit: Int, target: Int, texture: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(target, texture)
        glUniform1i(glGetUniformLocation(program, name), unit)
    }

    /** Half the memory traffic. Left to the driver, the conversion silently fails on the emulator. */
    @SuppressLint("HalfFloat") // The buffer holds the bits, nothing calculates with them.
    private fun halves(data: FloatBuffer): Buffer {
        val out = ByteBuffer.allocateDirect(data.capacity() * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in 0 until data.capacity()) out.put(i, Half.toHalf(data.get(i)))
        return out
    }

    private fun texture(layers: Int, internal: Int, type: Int, data: Buffer): Int {
        val id = newTexture(GL_TEXTURE_2D_ARRAY)
        glTexStorage3D(GL_TEXTURE_2D_ARRAY, 1, internal, SPLAT_COLUMNS, cloud.rows, layers)
        glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, 0, SPLAT_COLUMNS, cloud.rows, layers, GL_RGBA, type, data)
        check(glGetError() == GL_NO_ERROR) { "Not enough graphics memory" }
        return id
    }

    private fun targetTexture(internal: Int, w: Int, h: Int): Int {
        val id = newTexture(GL_TEXTURE_2D)
        glTexStorage2D(GL_TEXTURE_2D, 1, internal, w, h)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, id, 0)
        return id
    }

    private fun newTexture(target: Int): Int {
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(target, ids[0])
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        return ids[0]
    }

    private companion object {
        const val FULL_SCREEN = """#version 300 es
            void main() { gl_Position = vec4(gl_VertexID == 1 ? 3. : -1., gl_VertexID == 2 ? 3. : -1., 0., 1.); }
        """

        /** Real spherical harmonics up to degree three, signs as in the 3D Gaussian Splatting reference code. */
        const val COLOR_FRAGMENT = """#version 300 es
            precision highp float;
            precision highp sampler2DArray;
            uniform sampler2DArray shape;
            uniform sampler2DArray harmonics;
            uniform vec3 eye;
            out vec4 color;
            void main() {
                ivec2 at = ivec2(gl_FragCoord.xy);
                vec3 d = normalize(texelFetch(shape, ivec3(at, 0), 0).xyz - eye);
                float x = d.x, y = d.y, z = d.z;
                float basis[16] = float[16](
                    .2820948,
                    -.4886025 * y, .4886025 * z, -.4886025 * x,
                    1.0925485 * x * y, -1.0925485 * y * z, .9461747 * z * z - .3153916, -1.0925485 * x * z, .5462742 * (x * x - y * y),
                    -.5900436 * y * (3. * x * x - y * y), 2.8906114 * x * y * z, y * (.4570458 - 2.285229 * z * z),
                    z * (1.8658817 * z * z - 1.119529), x * (.4570458 - 2.285229 * z * z),
                    1.4453057 * z * (x * x - y * y), -.5900436 * x * (x * x - 3. * y * y));
                vec3 sum = vec3(.5);
                for (int i = 0; i < LAYERS; i++) sum += basis[i] * texelFetch(harmonics, ivec3(at, i), 0).rgb;
                color = vec4(sum, 1.);
            }
        """

        const val SPLAT_VERTEX = """#version 300 es
            precision highp float;
            precision highp int;
            precision highp sampler2DArray;
            layout(location = 0) in uint index;
            uniform sampler2DArray shape;
            uniform highp sampler2D colors;
            uniform vec3 eye, right, up, forward;
            uniform vec2 screen;
            uniform float focal;
            out vec2 offset;
            flat out vec4 color;
            void main() {
                gl_Position = vec4(2., 2., 2., 1.);
                ivec2 at = ivec2(int(index) & ((1 << COLUMN_BITS) - 1), int(index) >> COLUMN_BITS);
                vec4 center = texelFetch(shape, ivec3(at, 0), 0);
                vec3 d = center.xyz - eye;
                vec3 p = vec3(dot(d, right), dot(d, up), dot(d, forward));
                if (p.z < .1) return;
                vec2 middle = focal * p.xy / p.z;
                vec4 a = texelFetch(shape, ivec3(at, 1), 0);
                vec4 b = texelFetch(shape, ivec3(at, 2), 0);
                mat3 cov = mat3(a.x, a.y, a.z, a.y, a.w, b.x, a.z, b.x, b.y);
                // Slope of the projection. Limited as in training, it grows without bounds beside the picture.
                vec2 limit = .65 * screen / focal;
                vec2 q = clamp(p.xy / p.z, -limit, limit);
                float s = focal / p.z;
                vec3 ju = s * (right - q.x * forward);
                vec3 jv = s * (up - q.y * forward);
                vec3 cu = cov * ju;
                float uu = dot(cu, ju), uv = dot(cu, jv), vv = dot(cov * jv, jv);
                // Mip-Splatting: never thinner than a pixel, and paler instead.
                float sharp = max(uu * vv - uv * uv, 0.);
                uu += .1;
                vv += .1;
                float alpha = min(center.w * sqrt(sharp / (uu * vv - uv * uv)), .999);
                if (alpha < 1. / 255.) return;
                float mean = .5 * (uu + vv);
                float spread = length(vec2(.5 * (uu - vv), uv));
                float major = mean + spread;
                float minor = max(mean - spread, .05);
                vec2 axis = abs(uv) > 1e-5 * major ? normalize(vec2(uv, major - uu)) : (uu >= vv ? vec2(1., 0.) : vec2(0., 1.));
                // Out to where it falls below one step of brightness.
                float reach = sqrt(2. * log(255. * alpha));
                vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2. - 1.;
                offset = corner * reach;
                vec2 pixel = middle + axis * offset.x * sqrt(major) + vec2(-axis.y, axis.x) * offset.y * sqrt(minor);
                color = vec4(texelFetch(colors, at, 0).rgb, alpha);
                gl_Position = vec4(2. * pixel / screen, 0., 1.);
            }
        """

        const val SPLAT_FRAGMENT = """#version 300 es
            precision highp float;
            in vec2 offset;
            flat in vec4 color;
            out vec4 result;
            void main() {
                float alpha = color.a * exp(-.5 * dot(offset, offset));
                if (alpha < 1. / 255.) discard;
                result = vec4(color.rgb * alpha, alpha);
            }
        """
    }
}
