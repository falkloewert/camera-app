package de.falkloewert.cameraapp.v2

/**
 * State machine of the frozen viewfinder frame over a rebind, shared by every mode, lens, dual and night switch
 * (#238). Hardware-independent so JVM tests hold all switches to the same rule: a held frame stays visible from
 * [begin] until the new session streams, then the UI fades it out and calls [clear]. A rebind during a fade keeps
 * the held frame and starts over.
 */
internal class ViewfinderTransition {

    enum class Phase {
        /** No rebind running; nothing covers the preview. */
        IDLE,
        /** The old session closes and the new one binds; the frozen frame (if any) covers the black preview. */
        WAITING,
        /** The new session streams; its first frames are covered before the frozen frame fades out. */
        STREAMING,
    }

    var phase = Phase.IDLE
        private set

    /** Counts rebinds; the new session of [cycle] replaces the frame frozen by [begin]. */
    var cycle = 0
        private set

    /** A frozen frame for the running [cycle] is held by the UI. */
    var hasFrame = false
        private set

    // The old session stopped streaming since [begin]; the next STREAMING report is the new session.
    private var left = false

    val streaming: Boolean get() = phase == Phase.STREAMING

    /**
     * Starts a rebind before the old session closes; [oldStreaming] is whether the preview streams right now.
     * Returns true when a new frame has to be captured. A frame of a rebind that is still running stays.
     */
    fun begin(oldStreaming: Boolean): Boolean {
        cycle++
        phase = Phase.WAITING
        left = !oldStreaming
        return !hasFrame
    }

    /**
     * The capture started for [frameCycle] finished. True when the UI should show it: it must belong to the
     * running rebind, no frame may be held yet and the new session must not stream already (a late copy of a
     * fast rebind would otherwise cover fresh frames).
     */
    fun frameArrived(frameCycle: Int): Boolean {
        if (frameCycle != cycle || phase != Phase.WAITING || hasFrame) return false
        hasFrame = true
        return true
    }

    /** PreviewView stream state changed; [streaming] false marks the old session leaving. */
    fun streamState(streaming: Boolean) {
        if (!streaming) {
            left = true
            return
        }
        if (left && phase == Phase.WAITING) {
            left = false
            phase = Phase.STREAMING
        }
    }

    /** [viewStreams] as an answer about the new session. [strict] doubts it until the old session's end was seen. */
    fun newSessionStreams(viewStreams: Boolean, strict: Boolean): Boolean = viewStreams && (!strict || phase != Phase.WAITING)

    /** Fade finished, timeout hit or bind failed: forget the frame; late captures of this cycle are dropped. */
    fun clear() {
        phase = Phase.IDLE
        hasFrame = false
        left = false
    }
}
