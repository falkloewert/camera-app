package de.falkloewert.cameraapp.scan

import android.media.Image
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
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

/** Both paths draw the camera independently of tracking. */
internal class CameraPreview {
    private val vertices = floats(8).apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }
    private val uv = floats(8)
    private val shader = """
        attribute vec2 point;
        attribute vec2 tex;
        varying mediump vec2 uv;
        void main() { gl_Position = vec4(point, 0., 1.); uv = tex; }
    """
    private val external = glProgram(shader, """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying mediump vec2 uv;
        uniform samplerExternalOES feed;
        uniform float gain;
        void main() { gl_FragColor = vec4(texture2D(feed, uv).rgb * gain, 1.); }
    """)
    private val feed = glGetUniformLocation(external, "feed")
    val texture = texture(GL_TEXTURE_EXTERNAL_OES)
    private var yuv: YuvPreview? = null
    private var direct = false
    private val pixels = ByteBuffer.allocateDirect(16 * 16 * 4)

    fun prepare(frame: Frame, image: Image?, useDirect: Boolean) {
        direct = useDirect && image != null
        if (direct) {
            val fallback = yuv ?: YuvPreview(shader).also { yuv = it }
            fallback.upload(requireNotNull(image))
        }
        vertices.rewind()
        uv.rewind()
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, vertices,
            if (direct) Coordinates2d.IMAGE_NORMALIZED else Coordinates2d.TEXTURE_NORMALIZED, uv,
        )
    }

    fun draw(gain: Float = 1f) {
        // Session.update() can change GL state. Never rely on the startup binding.
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        if (direct) {
            checkNotNull(yuv).bind(gain)
        } else {
            glUseProgram(external)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
            glUniform1i(feed, 0)
            glUniform1f(glGetUniformLocation(external, "gain"), gain)
        }
        glEnableVertexAttribArray(0)
        glEnableVertexAttribArray(1)
        vertices.rewind()
        uv.rewind()
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 0, uv)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    fun brightness(width: Int, height: Int): Int {
        val w = minOf(width, 16)
        val h = minOf(height, 16)
        glViewport(0, 0, w, h)
        draw()
        pixels.clear()
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        glViewport(0, 0, width, height)
        var luma = 0
        repeat(w * h) {
            val i = it * 4
            luma += (pixels[i].toInt() and 255) + 2 * (pixels[i + 1].toInt() and 255) +
                (pixels[i + 2].toInt() and 255)
        }
        return luma / (4 * w * h)
    }
}

private fun texture(target: Int): Int {
    val id = IntArray(1)
    glGenTextures(1, id, 0)
    glActiveTexture(GL_TEXTURE0)
    glBindTexture(target, id[0])
    glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    return id[0]
}

/** Allocate only after repeated black output with a lit CPU image. Upload each plane once per frame. */
private class YuvPreview(vertex: String) {
    private val program = glProgram(vertex, """
        precision mediump float;
        varying mediump vec2 uv;
        uniform float gain;
        uniform sampler2D planeY;
        uniform sampler2D planeU;
        uniform sampler2D planeV;
        void main() {
            float y = (texture2D(planeY, uv).r - 16./255.) * 1.164;
            float u = texture2D(planeU, uv).r - 128./255.;
            float v = texture2D(planeV, uv).r - 128./255.;
            gl_FragColor = vec4(gain * vec3(y + 1.596*v, y - .392*u - .813*v, y + 2.017*u), 1.);
        }
    """)
    private val ids = IntArray(3) { texture(GL_TEXTURE_2D) }
    private val samplers = listOf("planeY", "planeU", "planeV").map { glGetUniformLocation(program, it) }
    private var scratch = ByteBuffer.allocateDirect(0)
    private var width = 0
    private var height = 0

    fun upload(image: Image) {
        val resize = width != image.width || height != image.height
        width = image.width
        height = image.height
        if (resize) scratch = ByteBuffer.allocateDirect(width * height)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        image.planes.forEachIndexed { index, plane ->
            val w = if (index == 0) width else (width + 1) / 2
            val h = if (index == 0) height else (height + 1) / 2
            packPlane(plane.buffer, plane.rowStride, plane.pixelStride, w, h, scratch)
            glActiveTexture(GL_TEXTURE0 + index)
            glBindTexture(GL_TEXTURE_2D, ids[index])
            if (resize) {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, w, h, 0, GL_LUMINANCE, GL_UNSIGNED_BYTE, scratch)
            } else {
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_LUMINANCE, GL_UNSIGNED_BYTE, scratch)
            }
        }
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        glActiveTexture(GL_TEXTURE0)
    }

    fun bind(gain: Float) {
        glUseProgram(program)
        glUniform1f(glGetUniformLocation(program, "gain"), gain)
        ids.forEachIndexed { i, id ->
            glActiveTexture(GL_TEXTURE0 + i)
            glBindTexture(GL_TEXTURE_2D, id)
            glUniform1i(samplers[i], i)
        }
        glActiveTexture(GL_TEXTURE0)
    }
}
/** Planes may be padded or interleaved. Do not read the padding of the final row. */
internal fun packPlane(src: ByteBuffer, row: Int, pixel: Int, width: Int, height: Int, dst: ByteBuffer) {
    dst.clear()
    val data = src.duplicate()
    val base = data.position()
    val limit = data.limit()
    for (y in 0 until height) {
        val offset = base + y * row
        if (pixel == 1) {
            data.limit(limit)
            data.position(offset)
            data.limit(offset + width)
            dst.put(data)
        } else {
            for (x in 0 until width) dst.put(data.get(offset + x * pixel))
        }
    }
    dst.flip()
}
