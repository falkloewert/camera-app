package de.falkloewert.cameraapp.v2

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * High-speed sessions have a direct encoder surface. Filter only the preview here, on the GPU,
 * without copying frames to the CPU or holding up capture. Reject neighbours across an edge.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun slowMotionPreviewEffect(): RenderEffect {
    val shader = RuntimeShader(
        """
        uniform shader frame;
        half3 sampleNear(float2 p, half3 center) {
            half3 c = frame.eval(p).rgb;
            half3 diff = abs(c - center);
            half delta = max(diff.r, max(diff.g, diff.b));
            return mix(c, center, smoothstep(0.012, 0.045, delta));
        }
        half4 main(float2 p) {
            half4 c = frame.eval(p);
            half3 sum = c.rgb;
            sum += sampleNear(p + float2( 8,  0), c.rgb);
            sum += sampleNear(p + float2(-8,  0), c.rgb);
            sum += sampleNear(p + float2( 0,  8), c.rgb);
            sum += sampleNear(p + float2( 0, -8), c.rgb);
            sum += sampleNear(p + float2( 4,  4), c.rgb);
            sum += sampleNear(p + float2(-4,  4), c.rgb);
            sum += sampleNear(p + float2( 4, -4), c.rgb);
            sum += sampleNear(p + float2(-4, -4), c.rgb);
            return half4(sum / 9.0, c.a);
        }
        """.trimIndent(),
    )
    return RenderEffect.createRuntimeShaderEffect(shader, "frame")
}
