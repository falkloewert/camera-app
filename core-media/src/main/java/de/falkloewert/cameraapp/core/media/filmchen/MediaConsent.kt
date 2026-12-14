package de.falkloewert.cameraapp.core.media.filmchen

import android.content.IntentSender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The system's "Allow?" for media this app does not own (clips of an earlier install): [ask] hands the request of
 * `MediaStore.createTrashRequest` to the activity, which shows it and calls [Request.answer].
 * One request at a time; without an activity in the foreground, or unanswered for [TIMEOUT_MS], it counts as no.
 */
object MediaConsent {
    class Request(val sender: IntentSender) {
        internal val result = CompletableDeferred<Boolean>()
        fun answer(allowed: Boolean) {
            result.complete(allowed)
        }
    }

    private val mutex = Mutex()
    private val _pending = MutableStateFlow<Request?>(null)

    /** The request the activity should show now. */
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    /** True while an activity collects [pending] in the foreground and can show the system dialog. */
    fun canAsk(): Boolean = _pending.subscriptionCount.value > 0

    suspend fun ask(sender: IntentSender): Boolean = mutex.withLock {
        if (!canAsk()) return false
        val request = Request(sender)
        _pending.value = request
        try {
            withTimeoutOrNull(TIMEOUT_MS) { request.result.await() } ?: false
        } finally {
            _pending.value = null
        }
    }

    private const val TIMEOUT_MS = 5 * 60_000L
}
