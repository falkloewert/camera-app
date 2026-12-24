package de.falkloewert.cameraapp.core.camera

import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.annotation.MainThread
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * The wait before a rebind closes the bound session, so that it has shown its first frame; returns the
 * milliseconds waited for that frame (0 when nothing had to be awaited). Only call it with a camera bound.
 * [streaming] is null while no preview target can tell, [cameraBound] ends the wait once the camera is gone.
 */
internal suspend fun awaitRunningSession(
    lastBoundAt: Long,
    error: Boolean,
    dualOpen: Boolean,
    dualStartTimedOut: () -> Boolean,
    cameraBound: () -> Boolean,
    streaming: () -> Boolean?,
): Long {
    // CameraX 1.7.0 crashes its camera thread when a night extension session closes before its first frame
    // (ExtensionSessionWrapper: no frame number yet), and sessions torn down while still opening broke the Pixel
    // camera service (Falk 2026-12-01: Foto/Dual switched fast, "Kamera nicht verfuegbar"; measured: dual cameras
    // closed 10 ms after opening). So a session that opens or runs gets its first frame before it goes; switches
    // made meanwhile collapse into the one bind after. The first look right after a bind comes after one poll,
    // so the preview has taken in a bind just made (it reports the old session's frames until then).
    // ponytail: leaving the app (unbind, lifecycle stop) closes without this wait; guard it too if that crash shows.
    // Right after a bind the camera state still reads CLOSED or PENDING_OPEN (posted later; measured), so only a
    // reported error skips the wait.
    // ponytail: a camera another app holds (PENDING_OPEN) costs each rebind the full timeout; skip it if that bites.
    var waitMs = 0L
    val now = SystemClock.elapsedRealtime()
    val sinceBind = now - lastBoundAt
    if (dualOpen && !dualStartTimedOut() && !error) {
        delay(dualWarmupRemaining(sinceBind))
    }
    if (!dualStartTimedOut() && needsFirstFrameWait(streaming(), error, sinceBind)) {
        Trace.beginSection("CameraXEngine.waitFirstFrame")
        val streamed = try {
            withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
                if (freshBind(sinceBind)) delay(FIRST_FRAME_POLL_MS)
                while (cameraBound() && streaming() == false) delay(FIRST_FRAME_POLL_MS)
            } != null
        } finally {
            waitMs = SystemClock.elapsedRealtime() - now
            Trace.endSection()
        }
        Log.d(TAG, "Rebind waited $waitMs ms for the first frame (streamed=$streamed)")
    }
    return waitMs
}

/**
 * Waits for the old cameras of a dual or night session to close, and for their physical teardown, before the
 * next one opens. [closingDual] is the dual binding that was just unbound, null otherwise.
 */
internal suspend fun awaitHeavySessionGone(
    cameras: List<CameraInfo>,
    closingDual: DualCameras.DualBinding?,
    closingNight: Boolean,
    mainExecutor: Executor,
) {
    withTimeoutOrNull(DUAL_CLOSE_TIMEOUT_MS) { awaitClosed(cameras, mainExecutor) }
    // CLOSED precedes the physical teardown of a dual or night session (#185). The dual one says when it is
    // done: about 80 ms on the Pixel 9 Pro (#302).
    if (closingDual != null) {
        withTimeoutOrNull(HEAVY_SESSION_SETTLE_MS) { closingDual.inputs.awaitReleased() }
            ?: Log.w(TAG, "Dual session did not report its end")
    } else if (closingNight) {
        delay(HEAVY_SESSION_SETTLE_MS)
    }
}

/**
 * Waits for the first composited frame of the preview of a session around dual; true once it stayed away too long
 * in the foreground (see [DualPreviewStart]). Ends without a verdict when [stillBound] turns false.
 */
internal suspend fun dualPreviewTimedOut(
    target: PreviewAttachment,
    streaming: () -> Boolean,
    stillBound: () -> Boolean,
): Boolean {
    val gate = DualPreviewStart()
    while (stillBound()) {
        val foreground = target.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        when (gate.check(SystemClock.elapsedRealtime(), foreground, streaming())) {
            DualPreviewStart.Status.WAIT -> delay(if (foreground) DUAL_START_POLL_MS else 250L)
            DualPreviewStart.Status.READY -> break
            DualPreviewStart.Status.TIMEOUT -> return true
        }
    }
    return false
}

/**
 * Suspends reactively until every camera in [cameras] reports [CameraState.Type.CLOSED], resuming on the
 * exact callback instead of polling. Observer cleanup is always dispatched to the main thread even when a
 * timeout cancels from a background thread.
 */
@MainThread
internal suspend fun awaitClosed(cameras: List<CameraInfo>, mainExecutor: Executor) {
    if (cameras.isEmpty() || cameras.all { it.cameraState.value?.type == CameraState.Type.CLOSED }) return
    suspendCancellableCoroutine { cont ->
        val registered = mutableListOf<Pair<LiveData<CameraState>, Observer<CameraState>>>()
        val finished = AtomicBoolean(false)
        fun cleanup() {
            val remove = {
                registered.forEach { (source, observer) -> source.removeObserver(observer) }
                registered.clear()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) remove() else mainExecutor.execute(remove)
        }
        fun check() {
            if (finished.get()) return
            if (cameras.all { it.cameraState.value?.type == CameraState.Type.CLOSED } &&
                finished.compareAndSet(false, true)
            ) {
                cleanup()
                cont.resume(Unit)
            }
        }
        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) cleanup()
        }
        for (info in cameras) {
            if (finished.get()) break
            val source = info.cameraState
            val observer = Observer<CameraState> { check() }
            registered += source to observer
            source.observeForever(observer)
        }
        check()
    }
}

private const val TAG = ENGINE_TAG

/** How long a dual/night rebind waits for the old cameras to close. */
private const val DUAL_CLOSE_TIMEOUT_MS = 1500L

/** How long a rebind waits for the first frame of the bound session, and how often it looks. */
private const val FIRST_FRAME_TIMEOUT_MS = 1500L
internal const val FIRST_FRAME_POLL_MS = 30L

/** How often a dual start looks for its first frame. Unlike [FIRST_FRAME_POLL_MS] nothing relies on the pause. */
private const val DUAL_START_POLL_MS = 10L

/** Pause after a night session closed, and the longest one after a dual session, before the next opens (see `bind`, #185). */
private const val HEAVY_SESSION_SETTLE_MS = 300L
