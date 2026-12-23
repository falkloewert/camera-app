package de.falkloewert.cameraapp.feature.filmchen.export

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One pass over only the marked source ranges, then the ordinary render pass over the whole film. */
internal class Stabilization(private val plan: ExportPlan) {
    private val workMs = plan.analysisMs.toDouble() + plan.totalMs

    fun renderProgress(fraction: Float): Float =
        ((plan.analysisMs + plan.totalMs * fraction.coerceIn(0f, 1f).toDouble()) / workMs).toFloat()

    /** Kept in piece order, not keyed by URI: two cuts of one clip can need different paths. */
    suspend fun analyze(
        progress: (piece: Int, fraction: Float) -> Unit,
        decode: suspend (ExportPiece, (Long) -> Unit) -> CorrectionTrack,
    ): List<CorrectionTrack?> {
        var doneMs = 0L
        val context = currentCoroutineContext()
        return plan.pieces.mapIndexed { index, p ->
            context.ensureActive()
            if (p.stabilize == null) return@mapIndexed null
            progress(index + 1, (doneMs / workMs).toFloat())
            val track = decode(p) { elapsedUs ->
                context.ensureActive()
                val position = (elapsedUs / 1000).coerceIn(0L, p.sourceLengthMs)
                progress(index + 1, ((doneMs + position) / workMs).toFloat())
            }
            context.ensureActive()
            doneMs += p.sourceLengthMs
            track
        }
    }
}
