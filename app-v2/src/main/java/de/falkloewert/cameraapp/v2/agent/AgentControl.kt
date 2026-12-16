package de.falkloewert.cameraapp.v2.agent

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.v2.CameraAccess
import de.falkloewert.cameraapp.v2.CameraScreenState
import de.falkloewert.cameraapp.v2.CameraViewModel
import de.falkloewert.cameraapp.v2.CaptureWorld
import de.falkloewert.cameraapp.v2.Control
import de.falkloewert.cameraapp.v2.ControlMap
import de.falkloewert.cameraapp.v2.ScreenMode
import de.falkloewert.cameraapp.v2.TIMER_SECONDS
import de.falkloewert.cameraapp.v2.modeBarId

/** What `am broadcast` prints: [ok] becomes the result code, [json] the result data. */
data class AgentAnswer(val ok: Boolean, val json: String) {
    companion object {
        val developerOff = error(
            "entwickler-aus",
            "hinweis" to "Die Agenten-Steuerung ist aus. In der App oben rechts auf ? tippen, 7-mal auf Version tippen, " +
                "dann im Bereich Entwickler die Agenten-Steuerung einschalten.",
        )
        val notOpen = error(
            "app-nicht-offen",
            "hinweis" to "Die App ist nicht im Vordergrund: adb shell am start -n de.falkloewert.cameraapp.v2/.MainActivity",
        )

        fun error(code: String, vararg details: Pair<String, Any?>) = AgentAnswer(false, json("ok" to false, "fehler" to code, *details))
    }
}

/** The page the app shows, as the agent control names it. */
enum class AgentPage(val id: String) {
    CAMERA("kamera"),
    HELP("hilfe"),
    FILMCHEN_LIST("filmchen-liste"),
    FILMCHEN_EDITOR("filmchen-editor"),
    PERMISSION("berechtigung"),
}

/**
 * The agent control (#151, docs/agent-steuerung.md): adb commands that call the same [CameraViewModel] functions as the
 * buttons, and only where that button is there to tap right now ([CameraScreenState]), so no state comes about that a
 * tap could not reach. Main thread only, like the taps.
 */
class AgentControl(private val viewModel: CameraViewModel) {

    fun handle(cmd: String?, value: String?): AgentAnswer = when (cmd) {
        "status" -> AgentAnswer(true, status())
        "modus" -> MODES[value]?.let { target -> onCamera { mode(target) } } ?: unknownValue(cmd, value, MODES.keys)
        "dual" -> ON_OFF[value]?.let { on ->
            onCamera { state ->
                when {
                    state.rail.locked?.controls?.contains(Control.DUAL) == true -> unavailable("Dual ist im Modus Nacht gesperrt.")
                    state.rail.dual == null -> unavailable("Der Dual-Schalter ist gerade nicht da.")
                    else -> done { viewModel.setDual(on) }
                }
            }
        } ?: unknownValue(cmd, value, ON_OFF.keys)
        "timer" -> value?.toIntOrNull()?.takeIf { it in TIMER_SECONDS }?.let { seconds ->
            onCamera { state ->
                if (state.rail.timer == null) unavailable("Der Timer ist während Aufnahme, Countdown und Nachtfoto weg.") else done { viewModel.setTimer(seconds) }
            }
        } ?: unknownValue(cmd, value, TIMER_SECONDS.map { it.toString() })
        "kamera" -> LENSES[value]?.let { lens ->
            onCamera { state ->
                when {
                    state.lens == lens -> done {}
                    !state.canSwitchLens -> unavailable("Kamera wechseln geht gerade nicht.")
                    else -> done { viewModel.selectLens(lens) }
                }
            }
        } ?: unknownValue(cmd, value, LENSES.keys)
        "ausloesen" -> onCamera { state ->
            if (!state.shutterEnabled) unavailable("Der Auslöser ist gerade gesperrt (Kamera bindet oder speichert).") else done { viewModel.onShutter() }
        }
        "seite" -> when (value) {
            AgentPage.HELP.id -> when {
                page() != AgentPage.CAMERA -> unavailable("Das ? gibt es nur auf der Kamera-Seite.")
                !viewModel.currentScreenState().showHelp -> unavailable("Das ? ist während Aufnahme, Countdown und Nachtfoto weg.")
                else -> done { viewModel.openHelp() }
            }
            AgentPage.CAMERA.id -> done {
                viewModel.closeHelp()
                viewModel.closeFilmchenList()
            }
            else -> unknownValue(cmd, value, listOf(AgentPage.CAMERA.id, AgentPage.HELP.id))
        }
        else -> AgentAnswer.error("unbekannt", "befehl" to cmd, "befehle" to COMMANDS)
    }

    /**
     * Like the taps: the Foto/Video switch when the mode belongs to the other world, then the mode bar. Each step only
     * where its control is there.
     */
    private fun mode(target: ScreenMode): AgentAnswer {
        val world = ControlMap.world(target)
        var state = viewModel.currentScreenState()
        if (target !in state.modes) return unavailable("Diese Kamera kann den Modus nicht.")
        if (state.world != world) {
            if (!state.worldSwitchVisible) return unavailable("Der Foto/Video-Umschalter ist während Aufnahme, Countdown und Nachtfoto weg.")
            viewModel.selectWorld(world)
            state = viewModel.currentScreenState()
        }
        if (state.screenMode.modeBarId() == target.modeBarId()) return done {}
        if (!state.modeBarVisible) return unavailable("Die Moduswahl ist gerade nicht da.")
        if (target !in state.worldModes) return unavailable("Diese Kamera kann den Modus nicht.")
        return done { viewModel.selectBarMode(target) }
    }

    private fun onCamera(command: (CameraScreenState) -> AgentAnswer): AgentAnswer {
        val page = page()
        if (page != AgentPage.CAMERA) return unavailable("Der Befehl geht nur auf der Kamera-Seite, offen ist ${page.id}.")
        return command(viewModel.currentScreenState())
    }

    /** As [de.falkloewert.cameraapp.v2.CameraApp] chooses what to show. */
    fun page(): AgentPage {
        // The list needs the Filmchen controller, else the camera stays.
        val list = viewModel.filmchenList.value?.takeIf { viewModel.filmchen != null }
        return when {
            viewModel.currentScreenState().access != CameraAccess.GRANTED -> AgentPage.PERMISSION
            list?.editing != null -> AgentPage.FILMCHEN_EDITOR
            list != null -> AgentPage.FILMCHEN_LIST
            viewModel.helpOpen.value -> AgentPage.HELP
            else -> AgentPage.CAMERA
        }
    }

    /** What the agent checks instead of a screenshot; the camera rebinds after a command, ask again until `bereit`. */
    fun status(): String {
        val state = viewModel.currentScreenState()
        return json(
            "ok" to true,
            "seite" to page().id,
            "modus" to MODES.entries.first { it.value.modeBarId() == state.screenMode.modeBarId() }.key,
            "welt" to if (state.world == CaptureWorld.PHOTO) "foto" else "video",
            "dual" to state.screenMode.dual,
            "kamera" to LENSES.entries.first { it.value == state.lens }.key,
            "timer" to state.rail.timer,
            "countdown" to state.countdown,
            "aufnahme" to state.isRecording,
            "pausiert" to state.isPaused,
            "bereit" to state.shutterEnabled,
            "filmchen" to viewModel.filmchen?.state?.value?.active?.folder,
        )
    }

    /** `ok` only when the camera took it: a refusal (e.g. while a photo is saved) answers „abgelehnt“. */
    private fun done(action: () -> Unit): AgentAnswer {
        val refusals = viewModel.refusals()
        action()
        if (viewModel.refusals() != refusals) return AgentAnswer.error("abgelehnt", "grund" to "Die Kamera hat abgelehnt, z. B. weil gerade gespeichert wird.")
        return AgentAnswer(true, json("ok" to true))
    }

    private fun unavailable(reason: String) = AgentAnswer.error("nicht-verfuegbar", "grund" to reason)

    private fun unknownValue(cmd: String?, value: String?, allowed: Collection<String>) =
        AgentAnswer.error("unbekannt", "befehl" to cmd, "wert" to value, "werte" to allowed.toList())

    companion object {
        val COMMANDS = listOf("status", "modus", "dual", "timer", "kamera", "ausloesen", "seite")
        private val MODES = linkedMapOf(
            "foto" to ScreenMode.PHOTO,
            "nacht" to ScreenMode.NIGHT,
            "video" to ScreenMode.VIDEO,
            "zeitlupe" to ScreenMode.SLOW_MOTION,
            "zeitraffer" to ScreenMode.TIME_LAPSE,
        )
        private val LENSES = linkedMapOf("hinten" to LensFacing.BACK, "vorne" to LensFacing.FRONT)
        private val ON_OFF = linkedMapOf("an" to true, "aus" to false)
    }
}

/** A flat JSON object; values are strings, numbers, booleans, null or lists of strings. */
internal fun json(vararg fields: Pair<String, Any?>): String =
    fields.joinToString(",", "{", "}") { (key, value) -> "${quote(key)}:${jsonValue(value)}" }

private fun jsonValue(value: Any?): String = when (value) {
    null -> "null"
    is Boolean, is Int, is Long -> value.toString()
    is Collection<*> -> value.joinToString(",", "[", "]") { jsonValue(it) }
    else -> quote(value.toString())
}

private fun quote(text: String) = buildString {
    append('"')
    for (c in text) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }
    append('"')
}
