package androidx.camera.core.processing.concurrent

import android.annotation.SuppressLint
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CompositionSettings
import androidx.camera.core.DynamicRange
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.impl.DeferrableSurface
import androidx.camera.core.processing.ShaderProvider
import androidx.camera.core.processing.util.GLUtils.InputFormat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * CameraX 1.7 binds the dual compositor internally. Its factory is the only injection point
 * for the shared preview and recording shader. The processor constructor is package-private.
 */
@SuppressLint("RestrictedApi")
internal object DualEdgeAntialiasing {
    private val shader = object : ShaderProvider {
        override fun createFragmentShader(sampler: String, coordinates: String): String =
            """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_OES_standard_derivatives
            #extension GL_OES_standard_derivatives : enable
            #endif
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES $sampler;
            uniform float uAlphaScale;
            uniform float uCornerRadiusRatio;
            uniform float uAspectRatio;
            uniform float uBorderWidth;
            uniform vec4 uBorderColor;
            varying vec2 $coordinates;
            varying vec2 vPosition;

            float coverage(float distance) {
                #ifdef GL_OES_standard_derivatives
                float halfPixel = max(0.5 * fwidth(distance), 0.000001);
                return 1.0 - smoothstep(-halfPixel, halfPixel, distance);
                #else
                return step(distance, 0.0);
                #endif
            }

            void main() {
                vec4 image = vec4(texture2D($sampler, $coordinates).rgb, uAlphaScale);
                if (uCornerRadiusRatio <= 0.0 && uBorderWidth <= 0.0) {
                    gl_FragColor = image;
                    return;
                }

                // Express the signed distance in units of half the shorter side.
                vec2 halfSize = vec2(max(1.0, uAspectRatio), max(1.0, 1.0 / uAspectRatio));
                vec2 fromCorner = abs(vPosition) * halfSize - halfSize + uCornerRadiusRatio;
                float distance = length(max(fromCorner, 0.0))
                    + min(max(fromCorner.x, fromCorner.y), 0.0) - uCornerRadiusRatio;
                float edge = coverage(distance);
                float border = uBorderWidth > 0.0 ? 1.0 - coverage(distance + uBorderWidth) : 0.0;
                gl_FragColor = mix(image, uBorderColor, border);
                gl_FragColor.a *= edge;
            }
            """.trimIndent()
    }

    private val shaders = mapOf(InputFormat.DEFAULT to shader, InputFormat.YUV to shader)

    /** What `ConcurrentCamera` keeps to itself in a composition, filled while the pair binds (#302). */
    class Inputs {
        /** The second camera of the pair: the way to zoom and focus it. */
        var secondary: Camera? = null
            internal set
        internal val surfaces = mutableListOf<DeferrableSurface>()

        /** Suspends until both unbound cameras let go of the compositor: their capture sessions are really closed. */
        suspend fun awaitReleased() = surfaces.forEach { surface ->
            suspendCancellableCoroutine { cont -> surface.terminationFuture.addListener({ cont.resume(Unit) }, Runnable::run) }
        }
    }

    /** The next dual binding reports its [inputs]. */
    fun install(inputs: Inputs) {
        DualSurfaceProcessor.Factory.setSupplier { range, primary, secondary ->
            if (range == DynamicRange.SDR) {
                try {
                    Processor(range, shaders, primary, secondary, inputs)
                } catch (failure: IllegalStateException) {
                    Log.w("DualEdgeAntialiasing", "Using the default dual-camera shader", failure)
                    Processor(range, emptyMap(), primary, secondary, inputs)
                }
            } else {
                Processor(range, emptyMap(), primary, secondary, inputs)
            }
        }
    }

    private class Processor(
        range: DynamicRange,
        shaders: Map<InputFormat, ShaderProvider>,
        primary: CompositionSettings,
        secondary: CompositionSettings,
        private val inputs: Inputs,
    ) : DualSurfaceProcessor(range, shaders, primary, secondary) {
        override fun onInputSurface(surfaceRequest: SurfaceRequest) {
            if (!surfaceRequest.isPrimary) inputs.secondary = surfaceRequest.camera
            inputs.surfaces += surfaceRequest.deferrableSurface
            super.onInputSurface(surfaceRequest)
        }
    }
}
