package de.falkloewert.cameraapp.scan

import android.opengl.GLES30.*

private const val MASK_SCALE = 4
/** Camera brightness where nothing is measured or photographed yet. */
internal const val DARK = .28f

/** The first answer to the shutter has to be seen on a camera picture that is not dark yet. Later drafts step back. */
private const val DRAFT_ALONE = .3f
private const val DRAFT_BESIDE = .1f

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
        uniform float draft;
        out float alpha;
        void main() {
            gl_Position = vp * vec4(position, 1.);
            float level = mix(light.x, light.y, progress);
            // Clearest while more photos are needed, bright for a moment when light arrives, calm when done.
            float ink = level < .5 ? mix(.08, .13, level * 2.) : mix(.13, .06, level * 2. - 1.);
            ink += .7 * max(0., light.y - light.x);
            if (draft > 0.) ink = draft;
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
        uniform float gaps;
        out vec4 frag;
        void main() {
            // Depth is missing in a thin seam around every object. Such seams close, real gaps stay dark with a soft edge.
            vec2 light = smoothstep(.12, .55, texture(source, uv).rg);
            float gain = mix(background, max(.66, background), light.r);
            // Paused: yellow where photos are missing, fainter where only other viewpoints are.
            float cover = gaps * (1. - light.g) * mix(.6, .3, light.r);
            frag = vec4(vec3(1., .91, .36) * cover, mix(gain, 1., light.g) * (1. - cover));
        }
    """)
    private val buffers = IntArray(4).also { glGenBuffers(4, it, 0) }
    private val masks = IntArray(2) { newTexture() }
    private val targets = IntArray(2).also { glGenFramebuffers(2, it, 0) }
    private val barrier = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
    private val surfaceVp = glGetUniformLocation(surface, "vp")
    private val surfaceProgress = glGetUniformLocation(surface, "progress")
    private val wireVp = glGetUniformLocation(wire, "vp")
    private val wireProgress = glGetUniformLocation(wire, "progress")
    private val wireDraft = glGetUniformLocation(wire, "draft")
    private val blurStride = glGetUniformLocation(blur, "stride")
    private val background = glGetUniformLocation(reveal, "background")
    private val gapsShown = glGetUniformLocation(reveal, "gaps")
    private var triangles = 0
    private var lines = 0
    private var drafts = 0
    private var uploaded = 0f
    private var draftInk = DRAFT_ALONE
    private var drawn = 0f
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
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[3])
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.drafts.remaining() * 4, mesh.drafts, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        triangles = mesh.triangles.remaining()
        lines = mesh.lines.remaining()
        drafts = mesh.drafts.remaining()
        uploaded = seconds
    }

    private fun drawSurface() {
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        glDrawElements(GL_TRIANGLES, triangles, GL_UNSIGNED_INT, 0)
    }

    /** [dark] is the camera's brightness where photos are missing, [gaps] how strongly such places are tinted, 0 to 1. */
    fun draw(vp: FloatArray, seconds: Float, dark: Float = DARK, gaps: Float = 0f) {
        val progress = ((seconds - uploaded) / .25f).coerceIn(0f, 1f)
        val step = (seconds - drawn).coerceIn(0f, .05f) * .4f
        draftInk += ((if (triangles > 0) DRAFT_BESIDE else DRAFT_ALONE) - draftInk).coerceIn(-step, step)
        drawn = seconds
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
        glBlendFunc(GL_ONE, GL_SRC_ALPHA)
        glUseProgram(reveal)
        glBindTexture(GL_TEXTURE_2D, masks[0])
        glUniform1f(background, dark)
        glUniform1f(gapsShown, gaps)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        if (lines > 0 || drafts > 0) {
            // The surface itself hides the lines behind it.
            attributes(true)
            glEnable(GL_DEPTH_TEST)
            glClear(GL_DEPTH_BUFFER_BIT)
            glColorMask(false, false, false, false)
            glEnable(GL_POLYGON_OFFSET_FILL)
            glPolygonOffset(2f, 4f)
            glUseProgram(surface)
            if (triangles > 0) drawSurface()
            glDisable(GL_POLYGON_OFFSET_FILL)
            glColorMask(true, true, true, true)
            glDepthMask(false)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(wire)
            glUniformMatrix4fv(wireVp, 1, false, vp, 0)
            glUniform1f(wireProgress, progress)
            glLineWidth(2f)
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[2])
            glUniform1f(wireDraft, 0f)
            glDrawElements(GL_LINES, lines, GL_UNSIGNED_INT, 0)
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[3])
            glUniform1f(wireDraft, draftInk)
            glDrawElements(GL_LINES, drafts, GL_UNSIGNED_INT, 0)
            glDepthMask(true)
            attributes(false)
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        glDisable(GL_BLEND)
        glDisable(GL_DEPTH_TEST)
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
