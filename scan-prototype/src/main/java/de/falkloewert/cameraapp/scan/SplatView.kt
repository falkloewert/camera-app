package de.falkloewert.cameraapp.scan

import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

@Composable
internal fun SplatView(model: Model, view: Viewpoint, modifier: Modifier) {
    val renderer = remember(model) { SplatRenderer(model) }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            GLSurfaceView(context).apply {
                setEGLContextClientVersion(2)
                setRenderer(renderer)
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
        },
        update = {
            renderer.camera = Look(view.yaw, view.tilt, view.zoom, view.pan.x, view.pan.y)
            it.requestRender()
        },
        onRelease = { it.onPause() },
    )
}

internal data class Look(val yaw: Float, val tilt: Float, val zoom: Float, val dx: Float, val dy: Float)

/** Depth-ordered alpha compositing. Pan moves the viewpoint along the camera plane. */
internal class SplatRenderer(private val model: Model) : GLSurfaceView.Renderer {
    @Volatile var camera = Look(0f, 0f, 1f, 0f, 0f)
    private var program = 0
    private var width = 1
    private var height = 1
    private val order = LongArray(model.splats.size)
    private val vertices = floats(order.size * 8)
    private val projected = FloatArray(order.size * 3)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = glProgram("""
            attribute vec3 point;
            attribute vec4 tex;
            varying mediump vec4 color;
            void main() {
                gl_Position = vec4(point.xy, 0., 1.);
                gl_PointSize = point.z;
                color = tex;
            }
        """, """
            precision mediump float;
            varying mediump vec4 color;
            void main() {
                vec2 d = (gl_PointCoord - .5) * 6.;
                float q = dot(d,d);
                if (q > 9.) discard;
                gl_FragColor = vec4(color.rgb, color.a * exp(-.5*q));
            }
        """)
        glClearColor(0f, 0f, 0f, 1f)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(program)
        glEnableVertexAttribArray(0)
        glEnableVertexAttribArray(1)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        val look = camera
        val c = cos(look.yaw)
        val s = sin(look.yaw)
        val ct = cos(look.tilt)
        val st = sin(look.tilt)
        val focal = .84f * max(width, height) * look.zoom
        val panX = (look.dx * 1.6f / focal).coerceIn(-1f, 1f)
        val panY = (look.dy * 1.6f / focal).coerceIn(-1f, 1f)
        val eye = model.eye
        var n = 0
        for (i in model.splats.indices) {
            val splat = model.splats[i]
            val x = splat.point.x - eye.x
            val y = splat.point.y - eye.y
            val z = splat.point.z - eye.z
            val back = s * x + c * z
            val depth = -ct * back - st * y
            if (depth < .15f) continue
            val scale = focal / depth
            val u = (c * x - s * z + panX) * scale
            val v = (ct * y - st * back - panY) * scale
            val diameter = (6 * splat.sigma * scale).coerceIn(1f, 256f)
            if (2 * abs(u) > width + diameter || 2 * abs(v) > height + diameter) continue
            projected[3 * i] = 2 * u / width
            projected[3 * i + 1] = 2 * v / height
            projected[3 * i + 2] = diameter
            order[n++] = (depth.toBits().toLong() shl 32) or i.toLong()
        }
        order.sort(0, n)
        vertices.clear()
        for (slot in n - 1 downTo 0) {
            val i = order[slot].toInt()
            val splat = model.splats[i]
            val rgb = splat.point.rgb
            vertices.put(projected, i * 3, 3)
                .put((rgb shr 16) / 255f).put((rgb shr 8 and 255) / 255f).put((rgb and 255) / 255f)
                .put(splat.opacity)
        }
        glClear(GL_COLOR_BUFFER_BIT)
        vertices.position(0)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 28, vertices)
        vertices.position(3)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, 28, vertices)
        glDrawArrays(GL_POINTS, 0, n)
    }
}
