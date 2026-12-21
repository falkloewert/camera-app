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
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class ScanRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    val room: RoomScan?,
    private val settled: () -> Unit,
    private val publish: (String) -> Unit,
    private val fail: (Exception) -> Unit,
) : GLSurfaceView.Renderer {
    val stats = ScanStats()
    private var nextUpdate = 0L
    private var failed = false
    private var program = 0
    private val start = SystemClock.elapsedRealtime()
    private fun seconds() = (SystemClock.elapsedRealtime() - start) * .001f
    private var width = 1
    private var height = 1
    private var notified = false

    fun finishRoom() = room?.finish(seconds()) == true

    private val vertices = floats(8).apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }
    private val uv = floats(8)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        room?.create()
        if (room?.inOverview == true) return@guarded
        val texture = IntArray(1)
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        session.setCameraTextureName(texture[0])
        program = glProgram("""
            attribute vec2 point;
            attribute vec2 tex;
            varying mediump vec2 uv;
            void main() { gl_Position = vec4(point, 0., 1.); uv = tex; }
        """, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying mediump vec2 uv;
            uniform samplerExternalOES feed;
            void main() { gl_FragColor = texture2D(feed, uv); }
        """)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded {
        glViewport(0, 0, width, height)
        this.width = width
        this.height = height
        if (room?.inOverview != true) session.setDisplayGeometry(rotation(), width, height)
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        if (room?.inOverview == true) {
            if (room.overview(seconds()) && !notified) {
                notified = true
                settled()
            }
            return@guarded
        }
        val frame = session.update()
        if (frame.timestamp == 0L) return@guarded
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, vertices, Coordinates2d.TEXTURE_NORMALIZED, uv,
        )
        drawCamera()

        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val before = stats.matched
        stats.record(frame.timestamp, tracking) { frame.sample() }
        room?.live(session, frame, stats.matched != before, seconds(), width, height, ::drawCamera)
        val now = SystemClock.elapsedRealtime()
        if (now >= nextUpdate) {
            nextUpdate = now + 250
            val state = if (tracking) "Tracking aktiv" else "Suche Position · ${camera.trackingFailureReason}"
            val progress = room?.let { "\n${it.summary()}" }.orEmpty()
            publish("$state$progress\n${stats.report()}")
        }
    }

    private fun drawCamera() {
        glUseProgram(program)
        glEnableVertexAttribArray(0)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 0, uv)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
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
