package de.falkloewert.cameraapp.core.media

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect

/**
 * One history texture per playback or export. Only applied to our SDR slow-motion recordings. Frames further apart than
 * [maxGapUs] are not blended: seeks, new clips, dropped sections.
 */
@OptIn(UnstableApi::class)
class SlowMotionDenoise(private val maxGapUs: Long = 50_000) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram = try {
        DenoiseProgram(maxGapUs)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
}

@OptIn(UnstableApi::class)
private class DenoiseProgram(private val maxGapUs: Long) : BaseGlShaderProgram(false, 1) {
    private val program = GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute("position", GlUtil.getNormalizedCoordinateBounds(), 4)
    }
    private var previous = 0
    private var lastUs: Long? = null
    private var width = 0
    private var height = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = inputWidth
        height = inputHeight
        lastUs = null
        if (previous != 0) GlUtil.deleteTexture(previous)
        previous = GlUtil.createTexture(width, height, false)
        return Size(width, height)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val reuse = lastUs?.let { presentationTimeUs - it in 1L..maxGapUs } == true
        program.use()
        program.setSamplerTexIdUniform("frame", inputTexId, 0)
        program.setSamplerTexIdUniform("history", if (reuse) previous else inputTexId, 1)
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        // The output belongs to Media3. Keep a GPU-only copy before returning it to the pool.
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previous)
        GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height)
        GlUtil.checkGlError()
        lastUs = presentationTimeUs
    }

    override fun flush() {
        lastUs = null
        super.flush()
    }

    override fun release() {
        try {
            if (previous != 0) GlUtil.deleteTexture(previous)
            program.delete()
        } finally {
            super.release()
        }
    }
}

private const val VERTEX = """
    attribute vec4 position;
    varying vec2 uv;
    void main() {
        uv = position.xy * 0.5 + 0.5;
        gl_Position = position;
    }
"""

// Average small fluctuations. A moving edge or a large change in any channel immediately
// replaces history, so a moving subject never gets a trail of its earlier positions.
private const val FRAGMENT = """
    precision highp float;
    uniform sampler2D frame;
    uniform sampler2D history;
    varying vec2 uv;
    void main() {
        vec4 current = texture2D(frame, uv);
        vec3 old = texture2D(history, uv).rgb;
        vec3 diff = abs(current.rgb - old);
        float change = max(diff.r, max(diff.g, diff.b));
        float retain = 0.72 * (1.0 - smoothstep(0.016, 0.05, change));
        gl_FragColor = vec4(mix(current.rgb, old, retain), current.a);
    }
"""
