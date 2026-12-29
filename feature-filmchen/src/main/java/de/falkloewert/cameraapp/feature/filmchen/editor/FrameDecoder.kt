package de.falkloewert.cameraapp.feature.filmchen.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.core.net.toUri
import de.falkloewert.cameraapp.feature.filmchen.export.decode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Decodes the frames of [uri] from [fromUs] until [toUs] in one go, upright and small ([SHORT_SIDE]); true = the video
 * ended before. Blocks; [checkWanted] throws to stop it. Decoder and GL live only this long, playback needs them too.
 */
internal fun decodeFrames(
    context: Context, uri: String, fromUs: Long, toUs: Long, checkWanted: () -> Unit, onFrame: (us: Long, Bitmap) -> Unit,
): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri.toUri(), null)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        extractor.selectTrack(track)
        extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val format = extractor.getTrackFormat(track)
        val turned = format.getInteger(MediaFormat.KEY_ROTATION, 0) % 180 != 0
        val w = format.getInteger(MediaFormat.KEY_WIDTH)
        val h = format.getInteger(MediaFormat.KEY_HEIGHT)
        val scale = minOf(1f, SHORT_SIDE / minOf(w, h))
        val width = ((if (turned) h else w) * scale).toInt()
        val height = ((if (turned) w else h) * scale).toInt()
        format.setInteger(MediaFormat.KEY_PRIORITY, 1)
        format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt()) // as fast as it can
        val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084) {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        FrameCatcher(width, height).use { catcher ->
            val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, catcher.surface, null, 0)
                codec.start()
                return decode(extractor, codec, fromUs, toUs, checkWanted, toSurface = true) { _, us -> onFrame(us, catcher.take()) }
            } finally {
                codec.release()
            }
        }
    } finally {
        extractor.release()
    }
}

/** A surface for a decoder whose frames come out as bitmaps of [width] x [height]; one thread only. */
private class FrameCatcher(private val width: Int, private val height: Int) : AutoCloseable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var target = EGL14.EGL_NO_SURFACE
    private val thread = HandlerThread("frames").apply { start() }
    private val arrived = Semaphore(0)
    private val matrix = FloatArray(16)
    private val pixels = ByteBuffer.allocateDirect(width * height * 4)
    private var texture: SurfaceTexture? = null
    private var program = 0
    val surface: Surface

    init {
        try {
            check(EGL14.eglInitialize(display, null, 0, null, 0))
            val configs = arrayOfNulls<EGLConfig>(1)
            val wanted = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0))
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            target = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, target, target, context)) { "no GL" }
            program = GLES20.glCreateProgram()
            for ((type, code) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, code)
                GLES20.glCompileShader(shader)
                GLES20.glAttachShader(program, shader)
            }
            GLES20.glLinkProgram(program)
            GLES20.glUseProgram(program)
            val corners = ByteBuffer.allocateDirect(CORNERS.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(CORNERS)
            corners.position(0)
            val corner = GLES20.glGetAttribLocation(program, "corner")
            GLES20.glEnableVertexAttribArray(corner)
            GLES20.glVertexAttribPointer(corner, 2, GLES20.GL_FLOAT, false, 0, corners)
            GLES20.glViewport(0, 0, width, height)
            val name = IntArray(1)
            GLES20.glGenTextures(1, name, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, name[0])
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            texture = SurfaceTexture(name[0]).apply { setOnFrameAvailableListener({ arrived.release() }, Handler(thread.looper)) }
            surface = Surface(texture)
        } catch (e: RuntimeException) {
            release()
            throw e
        }
    }

    /** The frame just sent to [surface]. */
    @SuppressLint("WrongConstant") // the data space of a video is one of those with colors
    fun take(): Bitmap {
        check(arrived.tryAcquire(2, TimeUnit.SECONDS)) { "frame lost" }
        val texture = checkNotNull(texture)
        texture.updateTexImage()
        texture.getTransformMatrix(matrix)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "matrix"), 1, false, matrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        pixels.position(0)
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(pixels)
            // The same colors as in the player's TextureView, which converts from the video's color space.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { ColorSpace.getFromDataSpace(texture.dataSpace)?.let(::setColorSpace) }
            }
        }
    }

    override fun close() {
        surface.release()
        release()
    }

    private fun release() {
        texture?.release()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (target != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, target)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
        thread.quitSafely()
    }

    private companion object {
        val CORNERS = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        // Upside down: glReadPixels starts at the bottom, a bitmap at the top.
        const val VERTEX = "attribute vec2 corner; uniform mat4 matrix; varying vec2 at;" +
            "void main() { gl_Position = vec4(corner, 0.0, 1.0); at = (matrix * vec4(corner.x * 0.5 + 0.5, 0.5 - corner.y * 0.5, 0.0, 1.0)).xy; }"
        const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 at; uniform samplerExternalOES frame;" +
            "void main() { gl_FragColor = vec4(texture2D(frame, at).rgb, 1.0); }"
    }
}

private const val SHORT_SIDE = 720f
