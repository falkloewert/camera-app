package de.falkloewert.cameraapp.core.media.filmchen

import android.content.IntentSender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The system's "Allow?" for media this app does not own (clips of an earlier install): [ask] hands the request of
 * `MediaStore.createTrashRequest` to the activity, which shows it and calls [Request.answer] (or [answerCurrent] if the
 * activity was recreated while the system dialog was on screen).
 * One request at a time; if no activity is collecting in the foreground, or if the activity stops before launching the
 * dialog, or if unanswered for [TIMEOUT_MS], it returns false without stalling the controller queue.
 */
object MediaConsent {
    class Request(val id: Long, val sender: IntentSender) {
        internal val result = CompletableDeferred<Boolean>()
        private val launched = AtomicBoolean(false)

        /** True only for the first caller that launches [sender]; prevents relaunching a spent IntentSender on recreation. */
        fun markLaunched(): Boolean = launched.compareAndSet(false, true)

        val isLaunched: Boolean get() = launched.get()

        fun answer(allowed: Boolean) {
            result.complete(allowed)
        }
    }

    private val nextId = AtomicLong(1)
    private val mutex = Mutex()
    private val _pending = MutableStateFlow<Request?>(null)

    /** The request the activity should show now. */
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    /** True while an activity collects [pending] in the foreground and can show the system dialog. */
    fun canAsk(): Boolean = _pending.subscriptionCount.value > 0

    /** Answers whichever request is currently pending (survives Activity recreation while the system dialog is up). */
    fun answerCurrent(allowed: Boolean) {
        _pending.value?.answer(allowed)
    }

    suspend fun ask(sender: IntentSender): Boolean = mutex.withLock {
        if (!canAsk()) return false
        val request = Request(nextId.getAndIncrement(), sender)
        _pending.value = request
        try {
            coroutineScope {
                // Guard the TOCTOU window where the activity goes to background between canAsk() and launch().
                val watcher = launch {
                    _pending.subscriptionCount.first { it == 0 }
                    if (!request.isLaunched) request.answer(false)
                }
                try {
                    withTimeoutOrNull(TIMEOUT_MS) { request.result.await() } ?: false
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            _pending.value = null
        }
    }

    private const val TIMEOUT_MS = 5 * 60_000L
}
