package de.falkloewert.cameraapp.core.camera

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Runs slow calls one after the other in [context]. While one runs, only the newest of the submitted ones is kept:
 * a zoom gesture asks far more often than a night session can answer (#328).
 */
internal class LatestCall(scope: CoroutineScope, context: CoroutineContext) {
    private val calls = Channel<() -> Unit>(Channel.CONFLATED)

    init {
        scope.launch(context) { for (call in calls) call() }
    }

    fun submit(call: () -> Unit) {
        calls.trySend(call)
    }

    /** Forgets a call that has not begun. */
    fun drop() {
        calls.tryReceive()
    }
}
