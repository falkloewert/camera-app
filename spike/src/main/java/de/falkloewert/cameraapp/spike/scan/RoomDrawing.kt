package de.falkloewert.cameraapp.spike.scan

import android.opengl.GLES20.*
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal fun glProgram(vertex: String, fragment: String): Int {
    val program = glCreateProgram()
    fun attach(type: Int, source: String) {
        val id = glCreateShader(type)
        glShaderSource(id, source.trimIndent())
        glCompileShader(id)
        glAttachShader(program, id)
        glDeleteShader(id)
    }
    attach(GL_VERTEX_SHADER, vertex)
    attach(GL_FRAGMENT_SHADER, fragment)
    glBindAttribLocation(program, 0, "point")
    glBindAttribLocation(program, 1, "tex")
    glLinkProgram(program)
    val linked = IntArray(1)
    glGetProgramiv(program, GL_LINK_STATUS, linked, 0)
    check(linked[0] == GL_TRUE) { glGetProgramInfoLog(program) }
    return program
}

internal fun floats(count: Int): FloatBuffer =
    ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

/** Rendering owns all colours, fade durations and sizes. It never feeds back into the coverage map. */
internal class RoomDrawing {
    private val surface = glProgram("""
        uniform mat4 vp;
        uniform float time;
        uniform mediump float overview;
        attribute vec4 point;
        varying mediump float spark;
        void main() {
            gl_Position = vp * vec4(point.xyz, 1.);
            spark = (1. - smoothstep(0., 1.15, time - point.w)) * (1. - overview);
            gl_PointSize = mix(11., 4., overview) + spark * 5.;
        }
    """, """
        precision mediump float;
        varying mediump float spark;
        uniform float dots;
        uniform mediump float overview;
        void main() {
            float alpha = .115 + .24 * spark + .10 * overview;
            float rim = 0.;
            if (dots > .5) {
                float radius = length(gl_PointCoord - .5);
                rim = smoothstep(.27, .39, radius) * (1. - overview);
                alpha = (1. - smoothstep(.39, .5, radius)) * (.74 + .26 * spark + .16 * overview);
            }
            vec3 tint = mix(vec3(.17, .87, .78), vec3(.87, 1., .98), max(spark, dots * .55));
            gl_FragColor = vec4(mix(tint, vec3(.015, .18, .19), rim), alpha);
        }
    """)
    private val card = glProgram("""
        uniform mat4 reprojection;
        attribute vec2 point;
        varying mediump vec2 uv;
        void main() {
            uv = .5 * point + .5;
            gl_Position = reprojection * vec4(point * .19 + vec2(0., -.22), 0., 1.);
        }
    """, """
        precision mediump float;
        uniform sampler2D photo;
        uniform float opacity;
        varying mediump vec2 uv;
        void main() {
            vec2 edge = min(uv, 1. - uv);
            vec3 colour = texture2D(photo, uv).rgb;
            if (min(edge.x, edge.y) < .024) colour = vec3(1.);
            gl_FragColor = vec4(colour, opacity);
        }
    """)
    private val dots = floats(RoomMap.MAX_POINTS * 4)
    private val triangles = floats(RoomMap.MAX_FACES * 12)
    private var dotCount = 0
    private var faceCount = 0
    private val quad = floats(8).apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }
    private val photo = IntArray(1)
    private val photoToWorld = FloatArray(16)
    private val reprojection = FloatArray(16)
    private var taken = 0f

    // Copy only the small preview drawn before overlays. No CPU readback or saved photograph.
    fun rememberPhoto(width: Int, height: Int, vp: FloatArray, time: Float) {
        if (!Matrix.invertM(photoToWorld, 0, vp, 0)) return
        // NDC depth of a plane 80 cm in front of the camera (near 0.05, far 100).
        Matrix.translateM(photoToWorld, 0, 0f, 0f, 0.87594f)
        if (photo[0] == 0) glGenTextures(1, photo, 0)
        glBindTexture(GL_TEXTURE_2D, photo[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_RGB, 0, 0, width, height, 0)
        taken = time
    }

    fun clearPhoto() {
        if (photo[0] == 0) return
        glDeleteTextures(1, photo, 0)
        photo[0] = 0
    }

    fun draw(map: RoomMap, vp: FloatArray, time: Float, overview: Float) {
        // Append only newly measured data. Draw calls use the written prefix of each direct buffer.
        fun FloatBuffer.vertex(p: Point, born: Float) {
            put(p.x).put(p.y).put(p.z).put(born)
        }
        dots.position(dotCount * 4)
        while (dotCount < map.points.size) {
            val p = map.points[dotCount++]
            dots.vertex(p.point, p.born)
        }
        triangles.position(faceCount * 12)
        while (faceCount < map.faces.size) {
            val face = map.faces[faceCount++]
            triangles.vertex(face.a, face.born)
            triangles.vertex(face.b, face.born)
            triangles.vertex(face.c, face.born)
        }
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glDisableVertexAttribArray(1)
        glEnableVertexAttribArray(0)
        glUseProgram(surface)
        glUniformMatrix4fv(glGetUniformLocation(surface, "vp"), 1, false, vp, 0)
        glUniform1f(glGetUniformLocation(surface, "time"), time)
        glUniform1f(glGetUniformLocation(surface, "overview"), overview)
        fun batch(buffer: FloatBuffer, count: Int, mode: Int) {
            if (count == 0) return
            buffer.rewind()
            glUniform1f(glGetUniformLocation(surface, "dots"), if (mode == GL_POINTS) 1f else 0f)
            glVertexAttribPointer(0, 4, GL_FLOAT, false, 0, buffer)
            glDrawArrays(mode, 0, count)
        }
        batch(triangles, faceCount * 3, GL_TRIANGLES)
        batch(dots, dotCount, GL_POINTS)
        val age = time - taken
        if (age >= 1.4f) clearPhoto()
        if (photo[0] != 0) {
            Matrix.multiplyMM(reprojection, 0, vp, 0, photoToWorld, 0)
            glUseProgram(card)
            glBindTexture(GL_TEXTURE_2D, photo[0])
            glUniformMatrix4fv(glGetUniformLocation(card, "reprojection"), 1, false, reprojection, 0)
            val opacity = minOf(age / .16f, 1f, (1.4f - age) / .56f)
            glUniform1f(glGetUniformLocation(card, "opacity"), opacity * .83f)
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        glDisable(GL_BLEND)
    }
}
