package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen

/** Video-only tools of the editor, outside the capture screen's mode map. */
enum class VideoTool(val label: String, val place: String, val visible: String) {
    EDITOR_STABILIZE("Stabilisieren", "Werkzeugleiste", "An/aus für das gewählte Video; blass bei Foto oder ohne Auswahl"),
    EDITOR_SPEED_RANGE("Tempo-Bereich", "Filmstreifen statt Zeitleiste", "Zwei Griffe auf dem Film, solange „Speed“ für das gewählte Video offen ist"),
}

/**
 * The open editor: the Filmchen as edited, the selected piece and the undo/redo history. Every change is saved
 * right away through [save] (expected = the state it was made from, see FilmchenController.replace); there is
 * no save button. The history lives only as long as this object.
 */
class FilmchenEditorState(initial: Filmchen, private val save: (expected: Filmchen, next: Filmchen) -> Unit) {
    private val history = EditHistory(initial)

    var filmchen by mutableStateOf(initial)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var selectedId by mutableStateOf<String?>(null)

    val selected get() = filmchen.clips.firstOrNull { it.id == selectedId }

    /** False if [change] refused (returned null); an unchanged result is no step. */
    fun apply(change: (Filmchen) -> Filmchen?): Boolean {
        val before = history.current
        val next = change(before) ?: return false
        if (history.push(next)) {
            save(before, next)
            publish()
        }
        return true
    }

    fun undo() = step(history::undo)

    fun redo() = step(history::redo)

    /** Saves [next] without an undo step, for facts the app learned (clip durations), not the user's edits. */
    fun settle(next: Filmchen) {
        if (next == history.current) return
        save(history.current, next)
        history.reset(next)
        publish()
    }

    /** After a change from outside: start over from [latest], the history is gone. */
    fun reload(latest: Filmchen) {
        history.reset(latest)
        publish()
    }

    private fun step(move: () -> Filmchen?) {
        val before = history.current
        val next = move() ?: return
        save(before, next)
        publish()
    }

    private fun publish() {
        filmchen = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
        if (filmchen.clips.none { it.id == selectedId }) selectedId = null
    }
}
