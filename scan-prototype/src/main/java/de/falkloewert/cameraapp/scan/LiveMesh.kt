package de.falkloewert.cameraapp.scan

import android.opengl.GLES30.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One static instance per measured patch or photo. Only the view and occluders change every frame. */
internal class LiveMesh {
    private val program = glProgram("""
        #version 300 es
        layout(location=0) in vec4 center;
        layout(location=1) in vec4 axis;
        layout(location=2) in vec4 paint;
        uniform mat4 vp;
        uniform mat4 nativeView;
        uniform float now;
        uniform float radius;
        out vec2 local;
        out vec3 ray;
        flat out vec4 color;
        flat out float kind;

        void main() {
            local = vec2((gl_VertexID & 1) * 2 - 1, (gl_VertexID & 2) - 1);
            kind = center.w;
            vec3 p = center.xyz;
            if (kind == 3.) {
                // A 10 cm frame centred at the actual lens, including roll.
                p += .05 * (local.x * axis.xyz + local.y * paint.xyz * axis.w);
                float distanceToEye = length((nativeView * vec4(center.xyz, 1.)).xyz);
                color = vec4(1., 1., 1., .68 * smoothstep(.25, .65, distanceToEye));
            } else {
                vec3 n = axis.xyz;
                vec3 t = normalize(cross(abs(n.y) < .9 ? vec3(0,1,0) : vec3(0,0,1), n));
                p += radius * (t * local.x + cross(n, t) * local.y);
                color = vec4(paint.rgb, smoothstep(0., .25, now - paint.w));
            }
            gl_Position = vp * vec4(p, 1.);
            ray = (nativeView * vec4(p, 1.)).xyz;
        }
    """, """
        #version 300 es
        precision highp float;
        uniform highp usampler2D depthMap;
        uniform vec4 lens;
        in vec2 local;
        in vec3 ray;
        flat in vec4 color;
        flat in float kind;
        out vec4 frag;

        void main() {
            if (color.a <= .001) discard;
            float z = -ray.z;
            if (lens.x > 0.) {
                vec2 uv = lens.zw + lens.xy * vec2(ray.x, -ray.y) / z;
                float mm = float(texture(depthMap, uv).r);
                if (mm > 0. && z * 1000. > mm + 180.) discard;
            }
            vec2 edge = abs(local);
            float r = max(edge.x, edge.y);
            if (kind == 3.) {
                vec2 width = max(vec2(.035), fwidth(local) * 1.4);
                vec2 stroke = smoothstep(vec2(1.) - width, vec2(1.), edge);
                float a = max(stroke.x, stroke.y);
                if (a <= .01) discard;
                frag = vec4(color.rgb, color.a * a);
            } else if (kind == 1.) {
                float gray = dot(color.rgb, vec3(.299, .587, .114));
                vec3 pale = mix(vec3(.48 + .32 * gray), color.rgb, .18);
                frag = vec4(pale, color.a * (.38 + .29 * smoothstep(.90, .98, r)));
            } else {
                frag = color;
            }
        }
    """)
    private val data = floats((POINT_BUDGET + MAX_CAPTURE_FRAMES) * 12)
    private val vbo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
    private val texture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
    private val vpLocation = glGetUniformLocation(program, "vp")
    private val nativeLocation = glGetUniformLocation(program, "nativeView")
    private val lensLocation = glGetUniformLocation(program, "lens")
    private val timeLocation = glGetUniformLocation(program, "now")
    private val radiusLocation = glGetUniformLocation(program, "radius")
    private var revision = -1
    private var added = -1
    private var instances = 0
    private var depthWidth = 0
    private var depthHeight = 0
    private var scratch = ByteBuffer.allocateDirect(0)
    var hasTiles = false
        private set

    init {
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        allocateDepth(1, 1)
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
        for (m in map.marks) {
            if (m.level == CoverageLevel.MISSING) continue
            val p = m.point
            data.put(p.x).put(p.y).put(p.z).put(m.level.byteValue.toFloat())
            data.put(m.normal.x).put(m.normal.y).put(m.normal.z).put(0f)
            data.put((p.rgb shr 16 and 255) / 255f).put((p.rgb shr 8 and 255) / 255f)
                .put((p.rgb and 255) / 255f).put(m.born)
        }
        hasTiles = data.position() > 0
        for (photo in map.coverage.photos) {
            val pose = photo.pose
            val k = photo.intrinsics
            data.put(pose.eye.x).put(pose.eye.y).put(pose.eye.z).put(3f)
            data.put(pose.right.x).put(pose.right.y).put(pose.right.z).put(k.height.toFloat() / k.width)
            data.put(pose.up.x).put(pose.up.y).put(pose.up.z).put(0f)
        }
        instances = data.position() / 12
        data.flip()
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, data.remaining() * 4, data, GL_DYNAMIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    fun draw(map: RoomMap, vp: FloatArray, nativeView: FloatArray, seconds: Float, grid: DepthGrid?, k: CameraIntrinsicsData?) {
        upload(map)
        if (instances == 0) return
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
        glUniform1f(radiusLocation, minOf(.15f, map.spacing * .79f))
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        for (i in 0..2) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i, 4, GL_FLOAT, false, 48, 16 * i)
            glVertexAttribDivisor(i, 1)
        }
        glEnable(GL_DEPTH_TEST)
        glDepthMask(true)
        glClear(GL_DEPTH_BUFFER_BIT)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, instances)
        for (i in 0..2) {
            glVertexAttribDivisor(i, 0)
            glDisableVertexAttribArray(i)
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glDisable(GL_BLEND)
        glDisable(GL_DEPTH_TEST)
    }
}
