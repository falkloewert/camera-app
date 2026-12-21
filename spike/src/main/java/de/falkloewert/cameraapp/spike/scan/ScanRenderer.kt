package de.falkloewert.cameraapp.spike.scan

import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class ScanRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    private val publish: (String) -> Unit,
    private val fail: (Exception) -> Unit,
) : GLSurfaceView.Renderer {
    val stats = ScanStats()
    private var nextUpdate = 0L
    private var failed = false
    private var program = 0
    private val vertices = buffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }
    private val uv = buffer()

    private fun buffer() = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        val texture = IntArray(1)
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        session.setCameraTextureName(texture[0])
        program = glCreateProgram()
        shader(GL_VERTEX_SHADER, """
            attribute vec2 point;
            attribute vec2 tex;
            varying vec2 uv;
            void main() { gl_Position = vec4(point, 0., 1.); uv = tex; }
        """.trimIndent())
        shader(GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 uv;
            uniform samplerExternalOES feed;
            void main() { gl_FragColor = texture2D(feed, uv); }
        """.trimIndent())
        glBindAttribLocation(program, 0, "point")
        glBindAttribLocation(program, 1, "tex")
        glLinkProgram(program)
        val linked = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, linked, 0)
        check(linked[0] == GL_TRUE) { glGetProgramInfoLog(program) }
    }

    private fun shader(type: Int, source: String) {
        val id = glCreateShader(type)
        glShaderSource(id, source)
        glCompileShader(id)
        glAttachShader(program, id)
        glDeleteShader(id)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded {
        glViewport(0, 0, width, height)
        session.setDisplayGeometry(rotation(), width, height)
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        val frame = session.update()
        if (frame.timestamp == 0L) return@guarded
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, vertices, Coordinates2d.TEXTURE_NORMALIZED, uv,
        )
        glUseProgram(program)
        glEnableVertexAttribArray(0)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 0, uv)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        stats.record(frame.timestamp, tracking) { frame.sample() }
        val now = SystemClock.elapsedRealtime()
        if (now >= nextUpdate) {
            nextUpdate = now + 250
            val state = if (tracking) "Tracking aktiv" else "Suche Position · ${camera.trackingFailureReason}"
            publish("$state\n${stats.report()}")
        }
    }

    private fun Frame.sample(): Sample? = try {
        acquireCameraImage().use { image ->
            val calibration = camera.imageIntrinsics
            val pose = camera.pose
            Sample(
                image.timestamp, image.width, image.height, calibration.imageDimensions,
                calibration.focalLength, calibration.principalPoint, pose.translation, pose.rotationQuaternion,
            )
        }
    } catch (_: NotYetAvailableException) {
        null
    }

    private inline fun guarded(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (error: Exception) {
            failed = true
            fail(error)
        }
    }
}
