package de.falkloewert.cameraapp.scan

import android.opengl.GLES20.*
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * Draws the live surface coverage overlay directly over ARCore's live depth image on a 32x18 grid.
 * Supports all 4 selectable styles ([OverlayStyle]), rejects triangles across depth discontinuities,
 * and temporally smooths coverage weights so depth noise never flickers.
 */
internal class CoverageOverlayGl(private val density: Float) {
    private val program = glProgram(
        """
        attribute vec2 point;
        attribute vec3 weights;
        varying mediump vec3 w;
        void main() {
            gl_Position = vec4(point, 0., 1.);
            w = weights;
        }
        """,
        """
        precision mediump float;
        varying mediump vec3 w;
        uniform int style;
        uniform float density;
        void main() {
            // w.x = missing (0 views), w.y = few (1-2 views), w.z = enough (>=3 views)
            float total = w.x + w.y + w.z;
            if (total < 0.02) discard;
            float diag = (gl_FragCoord.x + gl_FragCoord.y) / max(density, 1.0);
            vec4 col = vec4(0.0);
            if (style == 0) {
                // Variant 2 (default): Darken + subtle diagonal light hatch on gaps, clear when enough.
                float hDense = step(mod(diag, 11.0), 1.6);
                float hSparse = step(mod(diag, 22.0), 1.1);
                vec4 missC = mix(vec4(0.0, 0.0, 0.0, 0.48), vec4(1.0, 1.0, 1.0, 0.50), hDense * 0.55);
                vec4 fewC = mix(vec4(0.0, 0.0, 0.0, 0.20), vec4(1.0, 1.0, 1.0, 0.32), hSparse * 0.45);
                col = missC * w.x + fewC * w.y;
            } else if (style == 1) {
                // Variant 1: Pure darken -> brighten (Fog-of-War).
                col = vec4(0.0, 0.0, 0.0, 0.62 * w.x + 0.28 * w.y);
            } else if (style == 2) {
                // Variant 3: Monochrome Scaniverse-style hatch only.
                float dBand = mod(diag, 10.0);
                float sBand = mod(diag, 20.0);
                vec4 missC = dBand < 1.8 ? vec4(1.0, 1.0, 1.0, 0.72)
                    : (dBand < 3.4 ? vec4(0.0, 0.0, 0.0, 0.54) : vec4(0.0, 0.0, 0.0, 0.14));
                vec4 fewC = sBand < 1.3 ? vec4(1.0, 1.0, 1.0, 0.48)
                    : (sBand < 2.5 ? vec4(0.0, 0.0, 0.0, 0.34) : vec4(0.0));
                col = missC * w.x + fewC * w.y;
            } else {
                // Variant 4: Traffic light (Red / Yellow / subtle Green) for side-by-side comparison.
                vec4 missC = vec4(0.898, 0.224, 0.208, 0.30);
                vec4 fewC = vec4(0.996, 0.906, 0.361, 0.24);
                vec4 okC = vec4(0.298, 0.686, 0.314, 0.14);
                col = missC * w.x + fewC * w.y + okC * w.z;
            }
            if (col.a < 0.01) discard;
            gl_FragColor = col;
        }
        """,
    )

    private val styleLoc = glGetUniformLocation(program, "style")
    private val densityLoc = glGetUniformLocation(program, "density")

    private val cols = MINI_DEPTH_W
    private val rows = MINI_DEPTH_H
    private val cellCount = cols * rows
    private val texCoords = FloatArray(cellCount * 2)
    private val ndcCoords = FloatArray(cellCount * 2)
    private val depthMm = IntArray(cellCount)

    // Target and temporally smoothed per-cell weights [missing, few, enough].
    private val targetW = FloatArray(cellCount * 3)
    private val smoothW = FloatArray(cellCount * 3)
    private var lastEvalMs = 0L

    // Max 2 triangles * 3 vertices * 5 floats (x, y, wMiss, wFew, wOk) per quad.
    private val maxVerts = (cols - 1) * (rows - 1) * 6
    private val vertexBuf = ByteBuffer.allocateDirect(maxVerts * 5 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val ray = FloatArray(3)
    private val world = FloatArray(3)

    init {
        var idx = 0
        for (cy in 0 until rows) {
            val ny = (cy + 0.5f) / rows
            for (cx in 0 until cols) {
                texCoords[idx++] = (cx + 0.5f) / cols
                texCoords[idx++] = ny
            }
        }
    }

    /** Center-of-screen live status for hints (missing / few / enough / null if > 6 m no depth). */
    var centerLevel: CoverageLevel? = null
        private set

    fun reset() {
        targetW.fill(0f)
        smoothW.fill(0f)
        centerLevel = null
        lastEvalMs = 0L
    }

    fun draw(
        frame: Frame,
        pose: Pose,
        grid: DepthGrid,
        fx: Float,
        fy: Float,
        cx: Float,
        cy: Float,
        tracker: CoverageTracker,
        style: OverlayStyle,
        nowMs: Long,
    ) {
        // Transform depth texture normalized grid into screen NDC (handles display rotation & aspect crop).
        frame.transformCoordinates2d(
            Coordinates2d.TEXTURE_NORMALIZED, texCoords,
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, ndcCoords,
        )

        val shouldEval = nowMs - lastEvalMs >= 180L
        if (shouldEval) {
            lastEvalMs = nowMs
            var centerValid = 0
            var centerMiss = 0
            var centerFew = 0
            var centerOk = 0
            for (gy in 0 until rows) {
                val py = ((gy + 0.5f) * grid.height / rows).toInt().coerceIn(1, grid.height - 2)
                for (gx in 0 until cols) {
                    val px = ((gx + 0.5f) * grid.width / cols).toInt().coerceIn(1, grid.width - 2)
                    val ci = gy * cols + gx
                    val d = grid.mm(px, py)
                    if (d !in 250..6000) {
                        depthMm[ci] = 0
                        targetW[ci * 3] = 0f
                        targetW[ci * 3 + 1] = 0f
                        targetW[ci * 3 + 2] = 0f
                        continue
                    }
                    depthMm[ci] = d
                    val z = d * 0.001f
                    ray[0] = (px + 0.5f - cx) * z / fx
                    ray[1] = (cy - py - 0.5f) * z / fy
                    ray[2] = -z
                    pose.transformPoint(ray, 0, world, 0)
                    val lvl = tracker.evaluateLivePoint(Point(world[0], world[1], world[2]))
                    targetW[ci * 3] = if (lvl == CoverageLevel.MISSING) 1f else 0f
                    targetW[ci * 3 + 1] = if (lvl == CoverageLevel.FEW) 1f else 0f
                    targetW[ci * 3 + 2] = if (lvl == CoverageLevel.ENOUGH) 1f else 0f
                    if (gx in (cols / 2 - 2)..(cols / 2 + 1) && gy in (rows / 2 - 1)..(rows / 2 + 1)) {
                        centerValid++
                        when (lvl) {
                            CoverageLevel.MISSING -> centerMiss++
                            CoverageLevel.FEW -> centerFew++
                            CoverageLevel.ENOUGH -> centerOk++
                        }
                    }
                }
            }
            centerLevel = when {
                centerValid == 0 -> null
                centerMiss >= centerFew && centerMiss >= centerOk -> CoverageLevel.MISSING
                centerFew >= centerOk -> CoverageLevel.FEW
                else -> CoverageLevel.ENOUGH
            }
        } else {
            // Still update depthMm cheaply so edge rejection follows motion cleanly.
            for (gy in 0 until rows) {
                val py = ((gy + 0.5f) * grid.height / rows).toInt().coerceIn(1, grid.height - 2)
                for (gx in 0 until cols) {
                    val px = ((gx + 0.5f) * grid.width / cols).toInt().coerceIn(1, grid.width - 2)
                    val d = grid.mm(px, py)
                    depthMm[gy * cols + gx] = if (d in 250..6000) d else 0
                }
            }
        }

        // Temporal smoothing to eliminate flicker on noisy depth boundaries.
        val alpha = 0.28f
        for (i in smoothW.indices) {
            smoothW[i] += (targetW[i] - smoothW[i]) * alpha
        }

        vertexBuf.clear()
        var vertCount = 0
        fun putVert(ci: Int) {
            vertexBuf.put(ndcCoords[ci * 2])
            vertexBuf.put(ndcCoords[ci * 2 + 1])
            vertexBuf.put(smoothW[ci * 3])
            vertexBuf.put(smoothW[ci * 3 + 1])
            vertexBuf.put(smoothW[ci * 3 + 2])
            vertCount++
        }
        fun continuous(a: Int, b: Int, c: Int): Boolean {
            val da = depthMm[a]; val db = depthMm[b]; val dc = depthMm[c]
            if (da == 0 || db == 0 || dc == 0) return false
            val maxD = max(da, max(db, dc))
            val lim = max(140, maxD / 10)
            return abs(da - db) <= lim && abs(db - dc) <= lim && abs(da - dc) <= lim
        }

        for (gy in 0 until rows - 1) {
            for (gx in 0 until cols - 1) {
                val tl = gy * cols + gx
                val tr = tl + 1
                val bl = tl + cols
                val br = bl + 1
                if (continuous(tl, bl, tr)) {
                    putVert(tl); putVert(bl); putVert(tr)
                }
                if (continuous(tr, bl, br)) {
                    putVert(tr); putVert(bl); putVert(br)
                }
            }
        }
        if (vertCount == 0) return

        vertexBuf.rewind()
        glUseProgram(program)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glUniform1i(styleLoc, style.shaderMode)
        glUniform1f(densityLoc, density)

        val stride = 5 * 4
        val posLoc = glGetAttribLocation(program, "point")
        val wLoc = glGetAttribLocation(program, "weights")
        glEnableVertexAttribArray(posLoc)
        glEnableVertexAttribArray(wLoc)
        vertexBuf.position(0)
        glVertexAttribPointer(posLoc, 2, GL_FLOAT, false, stride, vertexBuf)
        vertexBuf.position(2)
        glVertexAttribPointer(wLoc, 3, GL_FLOAT, false, stride, vertexBuf)
        glDrawArrays(GL_TRIANGLES, 0, vertCount)
        glDisableVertexAttribArray(wLoc)
        glDisable(GL_BLEND)
    }
}
