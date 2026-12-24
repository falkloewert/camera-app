package de.falkloewert.cameraapp.feature.panorama

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlinx.coroutines.*
import kotlin.math.*

internal data class ViewAngle(val yaw: Float = 0f, val pitch: Float = 0f, val fov: Float = 85f) {
    fun move(dx: Float, dy: Float, scale: Float, width: Int): ViewAngle {
        val degrees = fov / width.coerceAtLeast(1)
        return ViewAngle(wrap((yaw - dx * degrees).toDouble()).toFloat(),
            (pitch + dy * degrees).coerceIn(-89.9f, 89.9f), (fov / scale).coerceIn(35f, 110f))
    }
}

/** Only the viewer gets a bounded texture. Capture and stitching never allocate a Kotlin bitmap. */
@Composable
fun SphereViewer(uri: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            bitmap = withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val size = info.size
                    require(size.width == 2 * size.height)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    if (size.width > 2048) decoder.setTargetSize(2048, 1024)
                }
            }
        } catch (e: Exception) {
            ensureActive()
            failed = true
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val image = bitmap
        when {
            failed -> Text(
                stringResource(R.string.viewer_failed),
                Modifier.padding(32.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White,
            )
            image == null -> CircularProgressIndicator()
            else -> {
                val renderer = remember(image) { SphereRenderer(image) { failed = true } }
                val surface = remember(renderer) {
                    GLSurfaceView(context).apply {
                        setEGLContextClientVersion(2)
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    }
                }
                LifecycleStartEffect(surface) {
                    surface.onResume()
                    onStopOrDispose { surface.onPause() }
                }
                val description = stringResource(R.string.viewer_image)
                AndroidView(
                    factory = { surface },
                    modifier = Modifier.fillMaxSize().pointerInput(surface) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            renderer.angle = renderer.angle.move(pan.x, pan.y, zoom, size.width)
                            surface.requestRender()
                        }
                    },
                    // On the embedded view itself, that is what TalkBack visits.
                    update = { it.contentDescription = description },
                )
            }
        }
        TextButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp).background(CameraChromeColors.overlayContainer, CircleShape),
        ) { Text(stringResource(R.string.close), color = Color.White) }
    }
}

/** Perspective ray per fragment. Longitude wraps and latitude follows the ray all the way to the poles. */
private class SphereRenderer(private val image: Bitmap, private val failed: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var angle = ViewAngle()
    private var program = 0
    private var viewport = -1
    private var view = -1
    private val vertices = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            program = glCreateProgram()
            fun attach(type: Int, code: String) {
                val id = glCreateShader(type)
                glShaderSource(id, code)
                glCompileShader(id)
                glAttachShader(program, id)
                glDeleteShader(id)
            }
            attach(GL_VERTEX_SHADER, "attribute vec2 p; void main(){gl_Position=vec4(p,0.,1.);}")
            attach(GL_FRAGMENT_SHADER, """
                precision highp float;
                uniform sampler2D photo;
                uniform vec2 viewport;
                uniform vec3 view;
                void main() {
                    vec2 xy = (2.0 * gl_FragCoord.xy - viewport) / viewport.x * view.z;
                    vec3 d = normalize(vec3(xy, 1.0));
                    float c = cos(view.y), s = sin(view.y);
                    vec2 yz = vec2(c*d.y + s*d.z, c*d.z - s*d.y);
                    float u = fract(0.5 + (atan(d.x, yz.y) + view.x) / 6.283185307);
                    float v = 0.5 - asin(clamp(yz.x,-1.0,1.0)) / 3.141592654;
                    gl_FragColor = texture2D(photo, vec2(u,v));
                }
            """.trimIndent())
            glBindAttribLocation(program, 0, "p")
            glLinkProgram(program)
            val ids = IntArray(1)
            glGetProgramiv(program, GL_LINK_STATUS, ids, 0)
            check(ids[0] == GL_TRUE)
            glUseProgram(program)
            glEnableVertexAttribArray(0)
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
            viewport = glGetUniformLocation(program, "viewport")
            view = glGetUniformLocation(program, "view")
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, image, 0)
            check(glGetError() == GL_NO_ERROR)
        } catch (_: RuntimeException) {
            program = 0
            failed()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        glViewport(0, 0, width, height)
        if (program != 0) glUniform2f(viewport, width.toFloat(), height.toFloat())
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        val current = angle
        val rad = (PI / 180).toFloat()
        glUniform3f(view, current.yaw * rad, current.pitch * rad, tan(current.fov * rad / 2))
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }
}
