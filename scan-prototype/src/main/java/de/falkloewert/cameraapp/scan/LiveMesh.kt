package de.falkloewert.cameraapp.scan

import android.opengl.GLES30.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

private const val MASK_SCALE = 4
/** Camera brightness where nothing is measured or photographed yet. */
internal const val DARK = .28f

/** The room comes from the full-resolution camera. The measured surface controls how much light gets through. */
internal class LiveMesh {
    private val surface = glProgram("""
        #version 300 es
        layout(location=0) in vec3 position;
        layout(location=1) in vec2 light;
        uniform mat4 vp;
        uniform float progress;
        out float level;
        void main() {
            gl_Position = vp * vec4(position, 1.);
            level = mix(light.x, light.y, progress);
        }
    """, """
        #version 300 es
        precision highp float;
        in float level;
        out vec4 frag;
        // Separate channels for the first photo and for enough viewpoints: blurring must not turn one into the other.
        void main() { frag = vec4(min(1., level * 2.), max(0., level * 2. - 1.), 0., 1.); }
    """)
    private val wire = glProgram("""
        #version 300 es
        layout(location=0) in vec3 position;
        layout(location=1) in vec2 light;
        uniform mat4 vp;
        uniform float progress;
        out float alpha;
        void main() {
            gl_Position = vp * vec4(position, 1.);
            float level = mix(light.x, light.y, progress);
            // Clearest while more photos are needed, bright for a moment when light arrives, calm when done.
            float ink = level < .5 ? mix(.08, .13, level * 2.) : mix(.13, .06, level * 2. - 1.);
            ink += .7 * max(0., light.y - light.x);
            // Far away the lines move together.
            alpha = min(.85, ink) * clamp(2.2 / gl_Position.w, .35, 1.);
        }
    """, """
        #version 300 es
        precision mediump float;
        in float alpha;
        out vec4 frag;
        void main() { frag = vec4(1., 1., 1., alpha); }
    """)
    // As in the live view, only finished surfaces are bright. Those without any photo are yellow, or they would look like holes.
    private val model = glProgram("""
        #version 300 es
        layout(location=0) in vec3 position;
        layout(location=1) in vec2 light;
        layout(location=2) in uint rgb;
        uniform mat4 vp;
        uniform float progress;
        out vec3 place;
        out vec3 color;
        out float level;
        void main() {
            gl_Position = vp * vec4(position, 1.);
            place = position;
            color = vec3(uvec3(rgb >> 11, rgb >> 5 & 63u, rgb & 31u)) / vec3(31., 63., 31.);
            level = mix(light.x, light.y, progress);
        }
    """, """
        #version 300 es
        precision highp float;
        in vec3 place;
        in vec3 color;
        in float level;
        out vec4 frag;
        void main() {
            vec3 normal = normalize(cross(dFdx(place), dFdy(place)));
            float shade = .55 + .45 * abs(dot(normal, vec3(.36, .8, .48)));
            // Brighter than in the photos, a model is small and rooms are often dim.
            vec3 own = pow(color, vec3(.7));
            own *= mix(.3, 1., smoothstep(.5, 1., level));
            frag = vec4(mix(vec3(1., .91, .36), own, smoothstep(0., .5, level)) * shade, 1.);
        }
    """)
    private val sign = glProgram("""
        #version 300 es
        layout(location=0) in vec3 position;
        uniform mat4 vp;
        void main() { gl_Position = vp * vec4(position, 1.); }
    """, """
        #version 300 es
        precision mediump float;
        uniform vec3 color;
        out vec4 frag;
        void main() { frag = vec4(color, 1.); }
    """)
    private val screen = """
        #version 300 es
        out vec2 uv;
        void main() {
            uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
            gl_Position = vec4(uv * 2. - 1., 0., 1.);
        }
    """
    private val blur = glProgram(screen, """
        #version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D source;
        uniform vec2 stride;
        out vec4 frag;
        void main() {
            vec2 sum = vec2(0.);
            float total = 0.;
            for (int i = -8; i <= 8; i++) {
                float w = exp(-float(i * i) / 32.);
                sum += w * texture(source, uv + float(i) * stride).rg;
                total += w;
            }
            frag = vec4(sum / total, 0., 1.);
        }
    """)
    private val reveal = glProgram(screen, """
        #version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D source;
        uniform float background;
        out vec4 frag;
        void main() {
            // Depth is missing in a thin seam around every object. Such seams close, real gaps stay dark with a soft edge.
            vec2 light = smoothstep(.12, .55, texture(source, uv).rg);
            float gain = mix(background, max(.66, background), light.r);
            frag = vec4(vec3(mix(gain, 1., light.g)), 1.);
        }
    """)
    private val buffers = IntArray(3).also { glGenBuffers(3, it, 0) }
    private val masks = IntArray(2) { newTexture() }
    private val targets = IntArray(2).also { glGenFramebuffers(2, it, 0) }
    private val barrier = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
    private val surfaceVp = glGetUniformLocation(surface, "vp")
    private val surfaceProgress = glGetUniformLocation(surface, "progress")
    private val wireVp = glGetUniformLocation(wire, "vp")
    private val wireProgress = glGetUniformLocation(wire, "progress")
    private val blurStride = glGetUniformLocation(blur, "stride")
    private val background = glGetUniformLocation(reveal, "background")
    private val modelVp = glGetUniformLocation(model, "vp")
    private val modelProgress = glGetUniformLocation(model, "progress")
    private val signVp = glGetUniformLocation(sign, "vp")
    private val signColor = glGetUniformLocation(sign, "color")
    private val arrow = ByteBuffer.allocateDirect(6 * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var triangles = 0
    private var lines = 0
    private var uploaded = 0f
    private var width = 0
    private var height = 0
    private var maskWidth = 0
    private var maskHeight = 0
    val visible get() = triangles > 0

    private fun newTexture(): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, id)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id
    }

    fun resize(w: Int, h: Int) {
        width = w
        height = h
        maskWidth = (w + MASK_SCALE - 1) / MASK_SCALE
        maskHeight = (h + MASK_SCALE - 1) / MASK_SCALE
        glActiveTexture(GL_TEXTURE0)
        for (i in 0..1) {
            glBindFramebuffer(GL_FRAMEBUFFER, targets[i])
            glBindTexture(GL_TEXTURE_2D, masks[i])
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RG8, maskWidth, maskHeight, 0, GL_RG, GL_UNSIGNED_BYTE, null)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, masks[i], 0)
            if (i == 0) {
                glBindRenderbuffer(GL_RENDERBUFFER, barrier)
                glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, maskWidth, maskHeight)
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, barrier)
            }
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    fun upload(mesh: MeshSnapshot, seconds: Float) {
        glBindBuffer(GL_ARRAY_BUFFER, buffers[0])
        glBufferData(GL_ARRAY_BUFFER, mesh.vertices.remaining(), mesh.vertices, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.triangles.remaining() * 4, mesh.triangles, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[2])
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.lines.remaining() * 4, mesh.lines, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        triangles = mesh.triangles.remaining()
        lines = mesh.lines.remaining()
        uploaded = seconds
    }

    private fun drawSurface() {
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        glDrawElements(GL_TRIANGLES, triangles, GL_UNSIGNED_INT, 0)
    }

    fun draw(vp: FloatArray, seconds: Float, dark: Float = DARK) {
        val progress = ((seconds - uploaded) / .25f).coerceIn(0f, 1f)
        // Unlit surfaces count as well: an unphotographed chair keeps the finished wall behind it dark.
        glBindFramebuffer(GL_FRAMEBUFFER, targets[0])
        glViewport(0, 0, maskWidth, maskHeight)
        glClearColor(0f, 0f, 0f, 0f)
        glDepthMask(true)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glDisable(GL_CULL_FACE)
        glDisable(GL_BLEND)
        glBindBuffer(GL_ARRAY_BUFFER, buffers[0])
        attributes(true)
        glUseProgram(surface)
        glUniformMatrix4fv(surfaceVp, 1, false, vp, 0)
        glUniform1f(surfaceProgress, progress)
        if (triangles > 0) drawSurface()
        attributes(false)

        glDisable(GL_DEPTH_TEST)
        glActiveTexture(GL_TEXTURE0)
        glUseProgram(blur)
        glBindFramebuffer(GL_FRAMEBUFFER, targets[1])
        glBindTexture(GL_TEXTURE_2D, masks[0])
        glUniform2f(blurStride, 1f / maskWidth, 0f)
        glDrawArrays(GL_TRIANGLES, 0, 3)
        glBindFramebuffer(GL_FRAMEBUFFER, targets[0])
        glBindTexture(GL_TEXTURE_2D, masks[1])
        glUniform2f(blurStride, 0f, 1f / maskHeight)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glEnable(GL_BLEND)
        glBlendEquation(GL_FUNC_ADD)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(reveal)
        glBindTexture(GL_TEXTURE_2D, masks[0])
        glUniform1f(background, dark)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        if (lines > 0) {
            // The surface itself hides the lines behind it.
            attributes(true)
            glEnable(GL_DEPTH_TEST)
            glClear(GL_DEPTH_BUFFER_BIT)
            glColorMask(false, false, false, false)
            glEnable(GL_POLYGON_OFFSET_FILL)
            glPolygonOffset(2f, 4f)
            glUseProgram(surface)
            drawSurface()
            glDisable(GL_POLYGON_OFFSET_FILL)
            glColorMask(true, true, true, true)
            glDepthMask(false)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(wire)
            glUniformMatrix4fv(wireVp, 1, false, vp, 0)
            glUniform1f(wireProgress, progress)
            glLineWidth(2f)
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[2])
            glDrawElements(GL_LINES, lines, GL_UNSIGNED_INT, 0)
            glDepthMask(true)
            attributes(false)
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        glDisable(GL_BLEND)
        glDisable(GL_DEPTH_TEST)
    }

    /** The whole room from outside, instead of the camera. Walls and ceiling seen from behind are left out. */
    fun drawModel(vp: FloatArray, seconds: Float, eye: Point, heading: Float) {
        glViewport(0, 0, width, height)
        glDepthMask(true)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glDisable(GL_BLEND)
        if (triangles > 0) {
            glEnable(GL_DEPTH_TEST)
            glDepthFunc(GL_LEQUAL)
            glEnable(GL_CULL_FACE)
            glBindBuffer(GL_ARRAY_BUFFER, buffers[0])
            attributes(true)
            glEnableVertexAttribArray(2)
            glVertexAttribIPointer(2, 1, GL_UNSIGNED_SHORT, MeshSnapshot.STRIDE, 14)
            glUseProgram(model)
            glUniformMatrix4fv(modelVp, 1, false, vp, 0)
            glUniform1f(modelProgress, ((seconds - uploaded) / .25f).coerceIn(0f, 1f))
            drawSurface()
            attributes(false)
            glDisableVertexAttribArray(2)
            glDisable(GL_CULL_FACE)
            glDisable(GL_DEPTH_TEST)
        }
        // Where the phone is, always on top.
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        glUseProgram(sign)
        glUniformMatrix4fv(signVp, 1, false, vp, 0)
        glEnableVertexAttribArray(0)
        for (rim in listOf(.05f, 0f)) {
            val c = cos(heading)
            val s = sin(heading)
            fun corner(along: Float, across: Float) {
                arrow.put(eye.x + s * along + c * across).put(eye.y).put(eye.z - c * along + s * across)
            }
            arrow.clear()
            for (side in listOf(-1, 1)) {
                corner(.24f + 2 * rim, 0f)
                corner(-.16f - rim, side * (.16f + 1.4f * rim))
                corner(-.08f - rim, 0f)
            }
            arrow.flip()
            if (rim > 0) glUniform3f(signColor, 0f, 0f, 0f) else glUniform3f(signColor, 1f, 1f, 1f)
            glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, arrow)
            glDrawArrays(GL_TRIANGLES, 0, 6)
        }
        glDisableVertexAttribArray(0)
    }

    private fun attributes(on: Boolean) {
        if (!on) {
            for (i in 0..1) glDisableVertexAttribArray(i)
            return
        }
        for (i in 0..1) glEnableVertexAttribArray(i)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, MeshSnapshot.STRIDE, 0)
        glVertexAttribPointer(1, 2, GL_UNSIGNED_BYTE, true, MeshSnapshot.STRIDE, 12)
    }
}
