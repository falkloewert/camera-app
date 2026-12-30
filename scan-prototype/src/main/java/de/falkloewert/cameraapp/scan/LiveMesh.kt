package de.falkloewert.cameraapp.scan

import android.opengl.GLES30.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The room comes from the full-resolution camera. Anchored geometry controls how much light gets through. */
internal class LiveMesh {
    private val program = glProgram("""
        #version 300 es
        layout(location=0) in vec4 center;
        layout(location=1) in vec4 axis;
        layout(location=2) in vec4 extra;
        uniform mat4 vp;
        uniform mat4 nativeView;
        uniform float now;
        uniform float radius;
        uniform highp int pass;
        out vec2 local;
        out vec3 ray;
        out float strength;
        flat out float kind;

        void main() {
            local = vec2((gl_VertexID & 1) * 2 - 1, (gl_VertexID & 2) - 1);
            kind = center.w;
            vec3 p = center.xyz;
            strength = smoothstep(0., .25, now - extra.w);
            if (pass == 2) {
                strength *= kind == 2. ? .09 : .19;
            } else if (kind == 3.) {
                p += .05 * (local.x * axis.xyz + local.y * extra.xyz * axis.w);
                float distanceToEye = length((nativeView * vec4(center.xyz, 1.)).xyz);
                strength = .68 * smoothstep(.25, .65, distanceToEye);
            } else {
                vec3 n = axis.xyz;
                vec3 t = normalize(cross(abs(n.y) < .9 ? vec3(0,1,0) : vec3(0,0,1), n));
                p += radius * (t * local.x + cross(n, t) * local.y);
            }
            gl_Position = vp * vec4(p, 1.);
            ray = (nativeView * vec4(p, 1.)).xyz;
            // Put the depth barrier 12 cm behind the front surface so neighbours can feather together.
            if (pass == 0) gl_Position.z += .2 * .12 / max(.12, gl_Position.w + .12);
        }
    """, """
        #version 300 es
        precision highp float;
        uniform highp usampler2D depthMap;
        uniform vec4 lens;
        uniform highp int pass;
        in vec2 local;
        in vec3 ray;
        in float strength;
        flat in float kind;
        out vec4 frag;

        void main() {
            if (strength <= .001) discard;
            float z = -ray.z;
            if (lens.x > 0.) {
                vec2 uv = lens.zw + lens.xy * vec2(ray.x, -ray.y) / z;
                float mm = float(texture(depthMap, uv).r);
                if (mm > 0. && z * 1000. > mm + 180.) discard;
            }
            if (pass == 2) {
                frag = vec4(1., 1., 1., strength);
            } else if (kind == 3.) {
                vec2 width = max(vec2(.035), fwidth(local) * 1.4);
                vec2 stroke = smoothstep(vec2(1.) - width, vec2(1.), abs(local));
                float a = max(stroke.x, stroke.y);
                if (a <= .01) discard;
                frag = vec4(1., 1., 1., strength * a);
            } else {
                float weight = strength * (1. - smoothstep(.42, 1., dot(local, local)));
                if (weight <= .001) discard;
                frag = vec4(weight, kind == 2. ? weight : 0., 0., 1.);
            }
        }
    """)
    private val reveal = glProgram("""
        #version 300 es
        out vec2 uv;
        void main() {
            uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
            gl_Position = vec4(uv * 2. - 1., 0., 1.);
        }
    """, """
        #version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D coverage;
        uniform float background;
        out vec4 frag;
        void main() {
            vec2 light = texture(coverage, uv).rg;
            float gain = mix(background, max(.56, background), light.r);
            frag = vec4(vec3(mix(gain, 1., light.g)), 1.);
        }
    """)
    private val data = floats((POINT_BUDGET + MAX_CAPTURE_FRAMES) * 12)
    private val edges = ByteBuffer.allocateDirect(POINT_BUDGET * 3 * 2 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
    private val vbo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
    private val ibo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
    private val texture = newTexture(GL_NEAREST)
    private val mask = newTexture(GL_LINEAR)
    private val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
    private val barrier = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
    private val vpLocation = glGetUniformLocation(program, "vp")
    private val nativeLocation = glGetUniformLocation(program, "nativeView")
    private val lensLocation = glGetUniformLocation(program, "lens")
    private val timeLocation = glGetUniformLocation(program, "now")
    private val radiusLocation = glGetUniformLocation(program, "radius")
    private val passLocation = glGetUniformLocation(program, "pass")
    private val backgroundLocation = glGetUniformLocation(reveal, "background")
    private var revision = -1
    private var added = -1
    private var surfaces = 0
    private var photos = 0
    private var width = 0
    private var height = 0
    private var depthWidth = 0
    private var depthHeight = 0
    private var scratch = ByteBuffer.allocateDirect(0)
    val hasTiles get() = surfaces > 0

    init {
        glBindTexture(GL_TEXTURE_2D, texture)
        allocateDepth(1, 1)
    }

    private fun newTexture(filter: Int): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, id)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id
    }

    fun resize(w: Int, h: Int) {
        width = w
        height = h
        val mw = (w + 2) / 3
        val mh = (h + 2) / 3
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glBindTexture(GL_TEXTURE_2D, mask)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RG8, mw, mh, 0, GL_RG, GL_UNSIGNED_BYTE, null)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, mask, 0)
        glBindRenderbuffer(GL_RENDERBUFFER, barrier)
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, mw, mh)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, barrier)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    private fun allocateDepth(w: Int, h: Int) {
        depthWidth = w
        depthHeight = h
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R16UI, w, h, 0, GL_RED_INTEGER, GL_UNSIGNED_SHORT, null)
        scratch = ByteBuffer.allocateDirect(w * h * 2).order(ByteOrder.nativeOrder())
    }

    private fun upload(map: RoomMap) {
        if (revision == map.coverage.revision && added == map.totalAdded) return
        revision = map.coverage.revision
        added = map.totalAdded
        data.clear()
        edges.clear()
        for (m in map.marks) {
            m.vertex = -1
            if (m.level == CoverageLevel.MISSING) continue
            m.vertex = data.position() / 12
            val p = m.point
            data.put(p.x).put(p.y).put(p.z).put(m.level.byteValue.toFloat())
            data.put(m.normal.x).put(m.normal.y).put(m.normal.z).put(0f)
            data.put(0f).put(0f).put(0f).put(m.born)
            for (prev in m.links) {
                if (prev != null && prev.vertex >= 0) edges.put(m.vertex.toShort()).put(prev.vertex.toShort())
            }
        }
        surfaces = data.position() / 12
        val frames = map.coverage.photos
        photos = frames.size
        for (photo in frames) {
            val pose = photo.pose
            val k = photo.intrinsics
            data.put(pose.eye.x).put(pose.eye.y).put(pose.eye.z).put(3f)
            data.put(pose.right.x).put(pose.right.y).put(pose.right.z).put(k.height.toFloat() / k.width)
            data.put(pose.up.x).put(pose.up.y).put(pose.up.z).put(0f)
        }
        data.flip()
        edges.flip()
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, data.remaining() * 4, data, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, edges.remaining() * 2, edges, GL_DYNAMIC_DRAW)
    }

    private fun attributes(start: Int, divisor: Int) {
        for (i in 0..2) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i, 4, GL_FLOAT, false, 48, 48 * start + 16 * i)
            glVertexAttribDivisor(i, divisor)
        }
    }

    fun draw(map: RoomMap, vp: FloatArray, nativeView: FloatArray, seconds: Float, grid: DepthGrid?,
             k: CameraIntrinsicsData?, background: Float = .18f) {
        upload(map)
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture)
        if (grid != null && k != null) {
            if (grid.width != depthWidth || grid.height != depthHeight) allocateDepth(grid.width, grid.height)
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, grid.width, grid.height, GL_RED_INTEGER, GL_UNSIGNED_SHORT, grid.packed(scratch))
            glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
            glUniform4f(lensLocation, k.fx / k.width, k.fy / k.height, k.cx / k.width, k.cy / k.height)
        } else glUniform4f(lensLocation, 0f, 0f, 0f, 0f)
        glUniformMatrix4fv(vpLocation, 1, false, vp, 0)
        glUniformMatrix4fv(nativeLocation, 1, false, nativeView, 0)
        glUniform1f(timeLocation, seconds)
        glUniform1f(radiusLocation, minOf(.23f, map.spacing * 1.38f))
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, (width + 2) / 3, (height + 2) / 3)
        glClearColor(0f, 0f, 0f, 0f)
        glDepthMask(true)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        if (hasTiles) {
            attributes(0, 1)
            glUniform1i(passLocation, 0)
            glColorMask(false, false, false, false)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, surfaces)
            glColorMask(true, true, true, true)
            glDepthMask(false)
            // Take the union, so a wall measured many times never gets brighter from overlap.
            glEnable(GL_BLEND)
            glBlendEquation(GL_MAX)
            glUniform1i(passLocation, 1)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, surfaces)
            glDepthMask(true)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glDisable(GL_DEPTH_TEST)
        glEnable(GL_BLEND)
        glBlendEquation(GL_FUNC_ADD)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(reveal)
        glBindTexture(GL_TEXTURE_2D, mask)
        glUniform1f(backgroundLocation, background)
        for (i in 0..2) glDisableVertexAttribArray(i)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        // Thin real neighbour links and the retained photos stay sharp at display resolution.
        glUseProgram(program)
        glBindTexture(GL_TEXTURE_2D, texture)
        glEnable(GL_DEPTH_TEST)
        glClear(GL_DEPTH_BUFFER_BIT)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        if (edges.hasRemaining()) {
            glUniform1i(passLocation, 2)
            attributes(0, 0)
            glDrawElements(GL_LINES, edges.remaining(), GL_UNSIGNED_SHORT, 0)
        }
        if (photos > 0) {
            glUniform1i(passLocation, 3)
            attributes(surfaces, 1)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, photos)
        }
        for (i in 0..2) {
            glVertexAttribDivisor(i, 0)
            glDisableVertexAttribArray(i)
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        glDisable(GL_BLEND)
        glDisable(GL_DEPTH_TEST)
    }
}
