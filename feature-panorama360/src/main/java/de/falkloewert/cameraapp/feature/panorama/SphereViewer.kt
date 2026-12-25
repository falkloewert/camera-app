package de.falkloewert.cameraapp.feature.panorama

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.scale
import androidx.lifecycle.compose.LifecycleStartEffect
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlinx.coroutines.*
import kotlin.math.*

/** Where the viewer looks, in degrees: [yaw] along the sweep, [pitch] across it, [fov] over the width of the screen. */
internal data class ViewAngle(val yaw: Float, val pitch: Float, val fov: Float)

/**
 * What part of the surroundings a picture shows, in degrees: [along] the sweep, [across] it around [middle]. A vertical
 * panorama is a horizontal one turned by 90°, so there "along" runs up and down.
 */
internal data class Coverage(val vertical: Boolean, val along: Float, val across: Float, val middle: Float = 0f) {
    private val round get() = along >= 360f
    private val poles get() = across >= 179f

    /** The angle over the screen's width at which the picture just fills it in both directions, or in one. */
    private fun filling(height: Float, both: Boolean): Float {
        fun half(degrees: Float) = tan((degrees / 2).coerceAtMost(80f).rad())
        val (wide, high) = if (vertical) half(across) to half(along) else half(along) to half(across)
        return 2 * atan(if (both) min(wide, high / height) else max(wide, high / height)).deg()
    }

    /** [height] of the screen in widths. */
    fun start(height: Float) = limit(ViewAngle(0f, middle, filling(height, both = true).coerceAtMost(START_FOV)), height)

    /** A drag by [dx], [dy] in screen widths moves the picture along with the finger. */
    fun move(from: ViewAngle, dx: Float, dy: Float, scale: Float, height: Float): ViewAngle {
        val x = dx * from.fov
        val y = dy * from.fov
        return limit(ViewAngle(from.yaw + if (vertical) y else -x, from.pitch + if (vertical) -x else y, from.fov / scale), height)
    }

    private fun limit(angle: ViewAngle, height: Float): ViewAngle {
        val nearest = filling(height, both = true).coerceAtMost(START_FOV)
        val fov = angle.fov.coerceIn(nearest / 3, max(nearest, filling(height, both = false).coerceAtMost(110f)))
        val wide = tan((fov / 2).rad())
        val (a, b) = if (vertical) wide * height to wide else wide to wide * height
        val room = (across / 2 - atan(b).deg()).coerceAtLeast(0f)
        val pitch = if (poles) angle.pitch.coerceIn(-89.9f, 89.9f) else angle.pitch.coerceIn(middle - room, middle + room)
        if (round) return ViewAngle(wrap(angle.yaw.toDouble()).toFloat(), pitch, fov)
        // Tilted, the corners of the screen see further round.
        val t = abs(pitch).rad()
        val end = (along / 2 - atan2(a, cos(t) - b * sin(t)).deg()).coerceAtLeast(0f)
        return ViewAngle(angle.yaw.coerceIn(-end, end), pitch, fov)
    }

    companion object {
        private const val START_FOV = 85f

        /** Vertical panoramas from before the comment: the long side of a photo at 1x, less what the crop takes. */
        private const val OLD_ACROSS = 65f

        /**
         * [head] is the start of the file. The stitcher names the angles there, in GPano (also other apps') or in a
         * comment. Without them it is a sphere if it has the shape of one, else an old vertical panorama.
         */
        fun of(width: Int, height: Int, head: String): Coverage {
            fun number(name: String) = Regex("$name(?:=\"|>)(\\d+)").find(head)?.groupValues?.get(1)?.toFloat()
            val full = number("FullPanoWidthPixels")?.coerceAtLeast(1f)
            val scale = 360f / when {
                full != null -> full
                width == 2 * height -> width.toFloat()
                else -> width * 360f / OLD_ACROSS
            }
            if (full == null && width != 2 * height || "Panorama=\"vertical\"" in head) {
                return Coverage(true, (height * scale).coerceAtMost(360f), (width * scale).coerceAtMost(180f))
            }
            val across = (height * scale).coerceAtMost(180f)
            val top = (number("CroppedAreaTopPixels") ?: 0f) * scale
            return Coverage(false, (width * scale).coerceAtMost(360f), across, 90 - top - across / 2)
        }
    }
}

private fun Float.rad() = this * (PI / 180).toFloat()
private fun Float.deg() = this * (180 / PI).toFloat()

/**
 * A sphere or panorama to look around in. Only the viewer gets a bounded texture. Capture and stitching never allocate a
 * Kotlin bitmap.
 */
@Composable
fun SphereViewer(uri: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    var picture by remember(uri) { mutableStateOf<Pair<Bitmap, Coverage>?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            picture = withContext(Dispatchers.IO) {
                val head = context.contentResolver.openInputStream(uri)!!.buffered(HEAD_BYTES).use {
                    val bytes = ByteArray(HEAD_BYTES)
                    String(bytes, 0, it.read(bytes).coerceAtLeast(0), Charsets.ISO_8859_1)
                }
                lateinit var coverage: Coverage
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val size = info.size
                    coverage = Coverage.of(size.width, size.height, head)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(sampleSize(size.width, size.height))
                }
                bitmap to coverage
            }
        } catch (e: Exception) {
            ensureActive()
            Log.w(TAG, "Cannot decode sphere image $uri", e)
            failed = true
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val image = picture
        when {
            failed -> Text(
                stringResource(R.string.viewer_failed),
                Modifier.padding(32.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White,
            )
            image == null -> CircularProgressIndicator()
            else -> {
                val renderer = remember(image) { SphereRenderer(image.first, image.second) { failed = true } }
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
                val decay = rememberSplineBasedDecay<Offset>()
                AndroidView(
                    factory = { surface },
                    modifier = Modifier.fillMaxSize().pointerInput(surface) {
                        detectLookAround(decay) { pan, zoom ->
                            renderer.move(pan.x / size.width, pan.y / size.width, zoom)
                            surface.requestRender()
                        }
                    },
                    // On the embedded view itself, that is what TalkBack visits.
                    update = { it.contentDescription = description },
                )
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp).background(CameraChromeColors.overlayContainer, CircleShape),
        ) { Icon(painterResource(R.drawable.ic_viewer_close), stringResource(R.string.close), tint = Color.White) }
    }
}

/** Like the system's lists, the glide stays one with animations turned off; else it would jump to its end. */
private object FullMotion : MotionDurationScale {
    override val scaleFactor = 1f
}

/**
 * The way of a finger over its last moments, so a flick always goes on where the finger went. Compose's VelocityTracker
 * fits a curve instead and turns short, hard flicks around.
 */
internal class FingerSpeed(downMs: Long) {
    private val samples = ArrayDeque(listOf(downMs to Offset.Zero))

    fun moved(ms: Long, way: Offset) {
        samples += ms to way
        while (samples.size > 2 && ms - samples[1].first >= WINDOW_MS) samples.removeFirst()
    }

    /** In pixels per second; none if the finger rested before it left. */
    fun lifted(ms: Long, limit: Float): Offset {
        val (start, from) = samples.first()
        val (end, to) = samples.last()
        if (end == start || ms - end > REST_MS) return Offset.Zero
        val speed = (to - from) * (1000f / (end - start))
        return speed * min(1f, limit / speed.getDistance().coerceAtLeast(1f))
    }

    private companion object {
        const val WINDOW_MS = 50L
        const val REST_MS = 40L
    }
}

/** Turns with the finger and glides on after a flick until it runs out or the next touch; two fingers zoom. */
private suspend fun PointerInputScope.detectLookAround(decay: DecayAnimationSpec<Offset>, onMove: (pan: Offset, zoom: Float) -> Unit) = coroutineScope {
    var glide: Job? = null
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        var lifted = first.uptimeMillis
        glide?.cancel()
        val speed = FingerSpeed(first.uptimeMillis)
        var way = Offset.Zero
        var fingers = 1
        do {
            val event = awaitPointerEvent()
            val pan = event.calculatePan()
            onMove(pan, event.calculateZoom())
            event.changes.forEach { it.consume() }
            val down = event.changes.count { it.pressed }
            fingers = max(fingers, down)
            way += pan
            lifted = event.changes[0].uptimeMillis
            if (pan != Offset.Zero) speed.moved(lifted, way)
        } while (down > 0)
        // Two fingers lifted one after the other are no flick.
        if (fingers > 1) return@awaitEachGesture
        val flick = speed.lifted(lifted, viewConfiguration.maximumFlingVelocity)
        glide = launch(FullMotion) {
            var last = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, flick).animateDecay(decay) {
                onMove(value - last, 1f)
                last = value
            }
        }
    }
}

private const val TAG = "SphereViewer"
private const val HEAD_BYTES = 128 * 1024
private const val MAX_PIXELS = 20_000_000L
private const val MAX_SIDE = 16_384

/** Powers of two, the decoder does those without the whole picture in memory. */
internal fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (width.toLong() * height / sample / sample > MAX_PIXELS || max(width, height) / sample > MAX_SIDE) sample *= 2
    return sample
}

/** Perspective ray per fragment. Longitude wraps and latitude follows the ray all the way to the poles. */
private class SphereRenderer(private val image: Bitmap, private val coverage: Coverage, private val failed: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile private var angle = ViewAngle(0f, 0f, 1f)
    /** Of the screen in widths, 0 before the first size. */
    @Volatile private var height = 0f
    private var program = 0
    private var viewport = -1
    private var view = -1
    private val vertices = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    fun move(dx: Float, dy: Float, scale: Float) {
        if (height > 0) angle = coverage.move(angle, dx, dy, scale, height)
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
                uniform vec3 shown; // along, across, its middle
                uniform bool vertical;
                void main() {
                    vec2 xy = (2.0 * gl_FragCoord.xy - viewport) / viewport.x * view.z;
                    if (vertical) xy = xy.yx;
                    vec3 d = normalize(vec3(xy, 1.0));
                    float c = cos(view.y), s = sin(view.y);
                    vec2 yz = vec2(c*d.y + s*d.z, c*d.z - s*d.y);
                    float turn = fract(0.5 + (atan(d.x, yz.y) + view.x) / 6.283185307) - 0.5;
                    vec2 at = vec2(turn * 6.283185307, asin(clamp(yz.x,-1.0,1.0)) - shown.z) / shown.xy;
                    vec2 uv = vertical ? vec2(0.5 + at.y, 0.5 - at.x) : vec2(0.5 + at.x, 0.5 - at.y);
                    gl_FragColor = max(abs(at.x), abs(at.y)) > 0.5001 ? vec4(0.,0.,0.,1.) : texture2D(photo, uv);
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
            glUniform3f(glGetUniformLocation(program, "shown"), coverage.along.rad(), coverage.across.rad(), coverage.middle.rad())
            glUniform1i(glGetUniformLocation(program, "vertical"), if (coverage.vertical) 1 else 0)
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            val side = IntArray(1).also { glGetIntegerv(GL_MAX_TEXTURE_SIZE, it, 0) }[0]
            val fit = min(1f, side.toFloat() / max(image.width, image.height))
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, if (fit < 1f) image.scale((image.width * fit).toInt(), (image.height * fit).toInt()) else image, 0)
            check(glGetError() == GL_NO_ERROR)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Sphere renderer setup failed", e)
            program = 0
            failed()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        glViewport(0, 0, width, height)
        if (program != 0) glUniform2f(viewport, width.toFloat(), height.toFloat())
        val screen = height.toFloat() / width
        if (screen != this.height) {
            angle = coverage.start(screen)
            this.height = screen
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        val current = angle
        glUniform3f(view, current.yaw.rad(), current.pitch.rad(), tan(current.fov.rad() / 2))
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }
}
