package de.falkloewert.cameraapp.feature.filmchen.editor

/**
 * Undo and redo over whole states (like Ctrl+Z / Ctrl+Y), only while the editor is open. A new state after an
 * undo drops the redo steps; [MAX_STEPS] bounds the memory.
 */
class EditHistory<T>(initial: T) {
    var current: T = initial
        private set
    private val undos = ArrayDeque<T>()
    private val redos = ArrayDeque<T>()

    val canUndo: Boolean get() = undos.isNotEmpty()
    val canRedo: Boolean get() = redos.isNotEmpty()

    /** False if [next] equals the current state (nothing to remember). */
    fun push(next: T): Boolean {
        if (next == current) return false
        undos.addLast(current)
        if (undos.size > MAX_STEPS) undos.removeFirst()
        redos.clear()
        current = next
        return true
    }

    fun undo(): T? {
        val previous = undos.removeLastOrNull() ?: return null
        redos.addLast(current)
        current = previous
        return previous
    }

    fun redo(): T? {
        val next = redos.removeLastOrNull() ?: return null
        undos.addLast(current)
        current = next
        return next
    }

    /** Starts over from [state], e.g. after a change from outside. */
    fun reset(state: T) {
        current = state
        undos.clear()
        redos.clear()
    }

    companion object {
        const val MAX_STEPS = 200
    }
}
