package de.falkloewert.cameraapp.v2.agent

import de.falkloewert.cameraapp.core.camera.CameraError
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.v2.CameraAccess
import de.falkloewert.cameraapp.v2.CameraScreenState
import de.falkloewert.cameraapp.v2.CameraViewModel
import de.falkloewert.cameraapp.v2.CaptureWorld
import de.falkloewert.cameraapp.v2.LapseDial
import de.falkloewert.cameraapp.v2.LapseSetting
import de.falkloewert.cameraapp.v2.LightKind
import de.falkloewert.cameraapp.v2.SettingRow
import de.falkloewert.cameraapp.v2.Control
import de.falkloewert.cameraapp.v2.ControlMap
import de.falkloewert.cameraapp.v2.ScreenMode
import de.falkloewert.cameraapp.v2.TIMER_SECONDS
import de.falkloewert.cameraapp.v2.TimeLapseLimit
import de.falkloewert.cameraapp.v2.lapse
import de.falkloewert.cameraapp.v2.modeBarId
import kotlin.math.abs
import kotlin.math.roundToInt

/** What `am broadcast` prints: [ok] becomes the result code, [json] the result data; [fehler] is the error code in it. */
data class AgentAnswer(val ok: Boolean, val json: String, val fehler: String? = null) {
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

        fun error(code: String, vararg details: Pair<String, Any?>) = AgentAnswer(false, json("ok" to false, "fehler" to code, *details), code)
    }
}

/**
 * Time for the commands that take longer than one broadcast step (#188: series, waiting): the receiver posts to the main
 * thread's Handler, so the camera works on between the steps; tests run a virtual clock.
 */
interface AgentTicker {
    fun now(): Long
    fun after(delayMs: Long, block: () -> Unit)
}

/** The page the app shows, as the agent control names it. */
enum class AgentPage(val id: String) {
    CAMERA("kamera"),
    GUIDED("serie"),
    HELP("hilfe"),
    GALLERY("galerie"),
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
        "dual" -> if (value != TOGGLE && value !in ON_OFF) {
            unknownValue(cmd, value, ON_OFF.keys + TOGGLE)
        } else {
            onCamera { state ->
                when {
                    state.rail.locked?.controls?.contains(Control.DUAL) == true -> unavailable("Dual ist im Modus Nacht gesperrt.")
                    state.rail.dual == null -> unavailable("Der Dual-Schalter ist gerade nicht da.")
                    // „wechseln“ is the tap on the switch (#188), it flips whatever the camera has right now.
                    else -> done { ON_OFF[value]?.let(viewModel::setDual) ?: viewModel.toggleDual() }
                }
            }
        }
        "timer" -> value?.toIntOrNull()?.takeIf { it in TIMER_SECONDS }?.let { seconds ->
            onCamera { state ->
                if (state.rail.timer == null) unavailable("Der Timer ist während Aufnahme, Countdown und Nachtfoto weg.") else done { viewModel.setTimer(seconds) }
            }
        } ?: unknownValue(cmd, value, TIMER_SECONDS.map { it.toString() })
        "pausetimer" -> value?.toIntOrNull()?.takeIf { it in TIMER_SECONDS }?.let { seconds ->
            onCamera { state ->
                if (state.rail.pauseTimer == null) unavailable("Den Pause-Timer gibt es nur in einer pausierten Aufnahme ohne Countdown.") else done { viewModel.setPauseTimer(seconds) }
            }
        } ?: unknownValue(cmd, value, TIMER_SECONDS.map { it.toString() })
        // #191: like the rail's buttons; a mode that locks one says so, as its grey button does.
        "licht" -> switch(cmd, value, Control.LIGHT, { it.rail.lightOn.takeIf { _ -> it.rail.light != null } }) { viewModel.toggleLight() }
        "nachtautomatik" -> switch(cmd, value, Control.NIGHT, { it.rail.night }) { viewModel.toggleNight() }
        "raster" -> switch(cmd, value, Control.GRID, { it.rail.grid }) { viewModel.setGrid(!it) }
        // Counting down to resume (#197) counts as going on: „aus“ lets it run, „an“ and „wechseln“ cancel it like a tap.
        "pause" -> switch(cmd, value, Control.PAUSE, { state -> (state.isPaused && state.countdown == null).takeIf { state.showPause } }) {
            viewModel.onPauseResume()
        }
        "zoom" -> onCamera { state ->
            val stops = state.zoomChips.map { it.ratio }
            // Only the stops, like the buttons above the shutter; the agent reads them from `zoomstufen`.
            val stop = value?.toFloatOrNull()?.let { wanted -> stops.firstOrNull { abs(it - wanted) < ZOOM_MATCH } }
            when {
                stops.isEmpty() -> unavailable("Die Zoom-Stufen sind gerade nicht da (z. B. während eines Nachtfotos).")
                stop == null -> unknownValue(cmd, value, stops.map(Float::toString))
                else -> done { viewModel.setZoom(stop) }
            }
        }
        // The strength chips over the viewfinder: slow motion's slower-by, time lapse's faster-by, whichever shows.
        "staerke" -> onCamera { state ->
            val rates = state.slowMotionRates.associate { it.factor to it.fps }
            val factors = state.timeLapseFactors
            val wanted = value?.toIntOrNull() ?: -1
            val fps = rates[wanted]
            when {
                rates.isEmpty() && factors.isEmpty() -> unavailable("Die Stärke gibt es nur in Zeitlupe und Zeitraffer vor der Aufnahme, ohne Countdown.")
                fps != null -> done { viewModel.setSlowMotionRate(fps) }
                wanted in factors -> done { viewModel.setTimeLapse(LapseDial.SPEED, wanted.toLong()) }
                value == AUTO_WORD && factors.isNotEmpty() -> done { viewModel.setTimeLapse(LapseDial.SPEED, null) }
                else -> unknownValue(cmd, value, (rates.keys + factors).map(Int::toString) + listOfNotNull(AUTO_WORD.takeIf { factors.isNotEmpty() }))
            }
        }
        // What ends a time lapse by itself (#219), in seconds like the wheel's steps; setting one takes the other's place.
        "aufnahmedauer" -> length(cmd, value, LapseDial.RECORDING)
        "videolaenge" -> length(cmd, value, LapseDial.CLIP)
        // The focus ring's sliders (they show after a tap on the viewfinder; the agent needs no tap first).
        "helligkeit" -> onCamera { state ->
            val slider = state.exposure?.takeIf { state.canFocus }
            val index = value?.toIntOrNull()
            when {
                slider == null -> unavailable("Helligkeit geht gerade nicht (Kamera nicht gebunden oder Dual getauscht).")
                index == null || index !in slider.min..slider.max -> invalid("helligkeit ${slider.min} bis ${slider.max} (Stufen, 0 = neutral).")
                else -> done { viewModel.setExposure(index) }
            }
        }
        "warm" -> onCamera { state ->
            val warmth = value?.toFloatOrNull()
            when {
                state.warmth == null || !state.canFocus -> unavailable("Warm/Kalt gibt es in diesem Modus oder mit dieser Linse nicht.")
                warmth == null || warmth !in -1f..1f -> invalid("warm -1 (kalt) bis 1 (warm), 0 = neutral.")
                else -> done { viewModel.setWarmth(warmth) }
            }
        }
        "zuruecksetzen" -> onCamera { state ->
            if (state.adjustmentBadge == null) done {} else done { viewModel.resetAdjustments() }
        }
        // The settings sheet's rows; the sheet itself needs no opening, like the other open sheets (docs: Grenzen).
        "seitenverhaeltnis" -> setting(cmd, value, { it.settings?.photoAspect }, ::aspectName, viewModel::setPhotoAspect)
        "fotoaufloesung" -> setting(cmd, value, { it.settings?.photoResolution?.row }, ::photoSizeName, viewModel::setPhotoResolution)
        "aufloesung" -> setting(cmd, value, { it.settings?.videoQuality }, ::qualityName, viewModel::setVideoQuality)
        // The Filmchen capsule and sheet: off, on with the last one, a new one, or an open one by folder. Rename, delete and the editor stay with people.
        "filmchen" -> {
            val controller = viewModel.filmchen
            val films = controller?.state?.value
            when {
                controller == null || films?.loaded != true -> unavailable("Die Filmchen sind noch nicht geladen.")
                else -> onCamera { state ->
                    val choices = films.choices.map { it.folder }
                    when {
                        !state.showFilmchen -> unavailable("Der Filmchen-Knopf ist während Aufnahme, Countdown und Nachtfoto weg.")
                        value == "aus" -> done { controller.turnOff() }
                        value == "an" -> done { controller.turnOn() }
                        value == "neu" -> done { controller.chooseNew() }
                        value in choices -> done { controller.choose(value!!) }
                        else -> unknownValue(cmd, value, listOf("aus", "an", "neu") + choices)
                    }
                }
            }
        }
        "kamera" -> LENSES[value]?.let { lens ->
            onCamera { state ->
                when {
                    state.lens == lens -> done {}
                    !state.canSwitchLens -> unavailable("Kamera wechseln geht gerade nicht.")
                    else -> done { viewModel.selectLens(lens) }
                }
            }
        } ?: unknownValue(cmd, value, LENSES.keys)
        // Its own command (#195): `ausloesen` would stop the recording.
        "foto" -> onCamera { state ->
            when (state.videoPhoto) {
                null -> unavailable(
                    "Den Foto-Knopf gibt es nur während einer Video- oder Dual-Video-Aufnahme, und nur wo die Linse das Foto neben dem Video kann.",
                )
                false -> unavailable("Der Foto-Knopf ist gerade gesperrt (Kamera bindet oder die Aufnahme endet).")
                true -> done { viewModel.onVideoPhoto() }
            }
        }
        "ausloesen" -> onCamera { state ->
            if (!state.shutterEnabled) unavailable("Der Auslöser ist gerade gesperrt (Kamera bindet oder speichert).") else done { viewModel.onShutter() }
        }
        "seite" -> when (value) {
            AgentPage.HELP.id -> when {
                page() != AgentPage.CAMERA -> unavailable("Das ? gibt es nur auf der Kamera-Seite.")
                !viewModel.currentScreenState().showHelp -> unavailable("Das ? ist während Aufnahme, Countdown und Nachtfoto weg.")
                else -> done { viewModel.openHelp() }
            }
            AgentPage.CAMERA.id -> if (page() == AgentPage.GUIDED) unavailable("Eine geführte Serie am Gerät beenden.") else done {
                viewModel.closeHelp()
                viewModel.backToCamera()
            }
            // The thumbnail.
            AgentPage.GALLERY.id -> when {
                page() != AgentPage.CAMERA -> unavailable("Die Galerie öffnet sich von der Kamera-Seite.")
                viewModel.currentScreenState().thumbnailLeaves -> unavailable("Das Vorschaubild ist während Aufnahme, Countdown und Nachtfoto weg.")
                else -> done { viewModel.openGallery() }
            }
            // The thumbnail, „Übersicht“ and there the tab „Filmchen“.
            AgentPage.FILMCHEN_LIST.id -> when {
                page() != AgentPage.CAMERA -> unavailable("Die Filmchen-Liste öffnet sich von der Kamera-Seite.")
                viewModel.filmchen == null -> unavailable("Filmchen gibt es hier nicht.")
                viewModel.currentScreenState().thumbnailLeaves -> unavailable("Das Vorschaubild ist während Aufnahme, Countdown und Nachtfoto weg.")
                else -> done { viewModel.openGallery(filmchenTab = true) }
            }
            else -> unknownValue(cmd, value, listOf(AgentPage.CAMERA.id, AgentPage.HELP.id, AgentPage.GALLERY.id, AgentPage.FILMCHEN_LIST.id))
        }
        "warte" -> unavailable("warte läuft nicht in einer Serie.")
        else -> AgentAnswer.error("unbekannt", "befehl" to cmd, "befehle" to COMMANDS)
    }

    /**
     * [times] taps of [cmd] [gapMs] apart, like a fast thumb without adb's latency per tap (#188). A tap counts as taken
     * when the command answers ok and, for `wechseln`, the screen really changed: during a dual rebind the camera
     * swallows the switch silently, like the button. Answers once, after the last tap.
     */
    fun series(cmd: String?, value: String?, times: Int, gapMs: Int, ticker: AgentTicker, open: () -> Boolean, reply: (AgentAnswer) -> Unit) {
        if (times !in 1..MAX_TIMES || gapMs !in 0..MAX_GAP_MS || (times - 1).toLong() * gapMs > MAX_WAIT_MS) {
            return reply(invalid("mal 1 bis $MAX_TIMES, abstand 0 bis $MAX_GAP_MS ms, zusammen höchstens $MAX_WAIT_MS ms."))
        }
        var taken = 0
        fun tap(done: Int) {
            if (!open()) return reply(AgentAnswer.notOpen)
            val before = viewModel.currentScreenState()
            val answer = handle(cmd, value)
            if (done == 0 && answer.fehler == "unbekannt") return reply(answer)
            if (answer.ok && (value != TOGGLE || viewModel.currentScreenState() != before)) taken++
            if (done + 1 < times) return ticker.after(gapMs.toLong()) { tap(done + 1) }
            reply(AgentAnswer(true, json("ok" to true, "mal" to times, "angenommen" to taken, "verschluckt" to times - taken, "status" to statusFields().toMap())))
        }
        tap(0)
    }

    /** Answers as soon as [until] holds or after [maxMs] with the status then (#188), instead of the agent polling `status`. */
    fun await(until: String?, maxMs: Int, ticker: AgentTicker, open: () -> Boolean, reply: (AgentAnswer) -> Unit) {
        if (until != READY && until != FREE) return reply(AgentAnswer.error("unbekannt", "befehl" to "warte", "auf" to until, "werte" to listOf(READY, FREE)))
        if (maxMs !in 0..MAX_WAIT_MS) return reply(invalid("max 0 bis $MAX_WAIT_MS ms."))
        val start = ticker.now()
        fun check() {
            if (!open()) return reply(AgentAnswer.notOpen)
            val waited = ticker.now() - start
            val reached = if (until == FREE) free() else viewModel.currentScreenState().shutterEnabled
            when {
                reached ->
                    reply(AgentAnswer(true, json("ok" to true, "gewartet" to waited, "status" to statusFields().toMap())))
                waited >= maxMs -> reply(AgentAnswer.error("zeitueberschreitung", "gewartet" to waited, "status" to statusFields().toMap()))
                else -> ticker.after(minOf(POLL_MS, maxMs - waited)) { check() }
            }
        }
        check()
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

    /**
     * An on/off button that [flip]s with one tap: `an`/`aus` tap only when it is the other way, `wechseln` always.
     * [current] is null while the button is not there.
     */
    private fun switch(cmd: String?, value: String?, control: Control, current: (CameraScreenState) -> Boolean?, flip: (Boolean) -> Unit): AgentAnswer {
        if (value != TOGGLE && value !in ON_OFF) return unknownValue(cmd, value, ON_OFF.keys + TOGGLE)
        return onCamera { state ->
            val on = current(state)
            when {
                on == null && state.rail.locked?.controls?.contains(control) == true ->
                    unavailable("${control.label} ist im Modus ${ControlMap.entry(state.screenMode).label} gesperrt.")
                on == null -> unavailable("Der Knopf ${control.label} ist gerade nicht da.")
                ON_OFF[value] == on -> done {}
                else -> done { flip(on) }
            }
        }
    }

    /** One row of the settings sheet: only what it offers now, by the name the status shows. */
    private fun <T> setting(cmd: String?, value: String?, row: (CameraScreenState) -> SettingRow<T>?, name: (T) -> String, set: (T) -> Unit): AgentAnswer =
        onCamera { state ->
            val options = row(state)?.takeIf { state.canOpenSettings }?.options
                ?: return@onCamera unavailable("Die Einstellung gibt es in diesem Modus nicht oder das Blatt ist gesperrt (Countdown, Nachtfoto).")
            options.firstOrNull { name(it) == value }?.let { done { set(it) } } ?: unknownValue(cmd, value, options.map(name))
        }

    /** „12mp“, „8mp“: the sizes differ per lens and ratio, so the name comes from the row on screen. */
    private fun photoSizeName(resolution: PhotoResolution) =
        "${viewModel.currentScreenState().settings?.photoResolution?.megapixels?.get(resolution)}mp"

    /** As [de.falkloewert.cameraapp.v2.CameraApp] chooses what to show. */
    fun page(): AgentPage {
        val gallery = viewModel.gallery.value
        return when {
            viewModel.currentScreenState().access != CameraAccess.GRANTED -> AgentPage.PERMISSION
            // The editor needs the Filmchen controller, else the page under it stays.
            viewModel.filmchenEditor.value != null && viewModel.filmchen != null -> AgentPage.FILMCHEN_EDITOR
            gallery?.filmchenTab == true -> AgentPage.FILMCHEN_LIST
            gallery != null -> AgentPage.GALLERY
            viewModel.helpOpen.value -> AgentPage.HELP
            viewModel.guided.value != null -> AgentPage.GUIDED
            else -> AgentPage.CAMERA
        }
    }

    /** What the agent checks instead of a screenshot; the camera rebinds after a command, `warte` until `bereit`. */
    fun status(): String = json("ok" to true, *statusFields().toTypedArray())

    private fun statusFields(): List<Pair<String, Any?>> {
        val state = viewModel.currentScreenState()
        val camera = viewModel.cameraState()
        viewModel.guided.value?.takeIf { page() == AgentPage.GUIDED }?.let {
            return listOf("seite" to page().id, "modus" to it.modeBarId(), "bereit" to false, "frei" to false)
        }
        return listOf(
            "seite" to page().id,
            "modus" to MODES.entries.first { it.value.modeBarId() == state.screenMode.modeBarId() }.key,
            "welt" to if (state.world == CaptureWorld.PHOTO) "foto" else "video",
            "dual" to state.screenMode.dual,
            "kamera" to LENSES.entries.first { it.value == state.lens }.key,
            "timer" to state.rail.timer,
            "pausetimer" to state.rail.pauseTimer,
            // #191: the rail's switches, null while the button is not there; the zoom the camera has and its stops.
            "licht" to state.rail.light?.let { mapOf("art" to LIGHT_KINDS.getValue(it), "an" to state.rail.lightOn) },
            "nachtautomatik" to state.rail.night,
            "raster" to state.rail.grid,
            "zoom" to (camera.zoomRatio * 100).roundToInt() / 100f,
            "zoomstufen" to state.zoomChips.map { it.ratio },
            "staerke" to strength(state),
            "laenge" to state.lapse?.let(::lengths),
            "helligkeit" to state.exposure?.takeIf { state.canFocus }?.let { mapOf("wert" to it.index, "min" to it.min, "max" to it.max) },
            "warm" to state.warmth?.takeIf { state.canFocus },
            "einstellungen" to state.settings?.takeIf { state.canOpenSettings }?.let { sheet ->
                listOfNotNull(
                    sheet.photoAspect?.let { "seitenverhaeltnis" to row(it, ::aspectName) },
                    sheet.videoQuality?.let { "aufloesung" to row(it, ::qualityName) },
                    sheet.photoResolution?.let { photo -> "fotoaufloesung" to row(photo.row) { "${photo.megapixels.getValue(it)}mp" } },
                ).toMap().ifEmpty { null }
            },
            // #191 on the Pixel: whether the next photo is a night photo, and how long the camera thinks it takes.
            "nachtaktiv" to state.nightShutter,
            "nachtsekunden" to state.nightPill?.seconds,
            // What the last capture or recording gave, so the agent needs no gallery to see it; `nr` counts up.
            "letztes" to camera.lastResult?.let { result(it) + ("nr" to camera.resultSeq) },
            "countdown" to state.countdown,
            "aufnahme" to state.isRecording,
            "pausiert" to state.isPaused,
            // #195: the photo button while recording, null while it is not there.
            "foto" to state.videoPhoto,
            // #191: `bereit` stays true through a night photo (the shutter cancels it), the other controls are gone until saved.
            "beschaeftigt" to busy(state),
            "fortschritt" to camera.captureProgress?.takeIf { camera.nightCaptureRunning },
            "frei" to free(),
            "bereit" to state.shutterEnabled,
            // #188: what only the log showed so far; the error is set while the binding is UNAVAILABLE.
            "bindung" to camera.binding.name,
            "kamerafehler" to camera.cameraError?.let(::errorFields),
            "ablehnung" to camera.lastRejection?.let { errorFields(it) + ("nr" to camera.rejectionSeq) },
            // The recording target: an open Filmchen's folder, or the folder a new one will get.
            "filmchen" to viewModel.filmchen?.state?.value?.let { films -> films.target.takeIf { it.enabled }?.let { it.folder ?: films.pendingFolder } },
        )
    }

    private fun length(cmd: String, value: String?, dial: LapseDial): AgentAnswer = onCamera { state ->
        val steps = dial.steps.associateBy { it?.div(1_000)?.toString() ?: NO_LIMIT_WORD }
        val lapse = state.lapse
        when {
            lapse == null -> unavailable("Die Länge gibt es nur im Zeitraffer vor der Aufnahme, ohne Countdown.")
            value !in steps -> unknownValue(cmd, value, steps.keys)
            dial.steps.indexOf(steps[value]) !in lapse.allowed(dial) ->
                unavailable("Bei staerke auto braucht es beide Zeiten, die Aufnahme mindestens doppelt so lang wie das Video.")
            else -> done { viewModel.setTimeLapse(dial, steps[value]) }
        }
    }

    /** Both times in seconds, null in it: no limit. `gesetzt` says which one counts, the other is calculated. */
    private fun lengths(setting: LapseSetting) = mapOf(
        "aufnahmedauer" to setting.value(LapseDial.RECORDING)?.let { it / 1_000f },
        "videolaenge" to setting.value(LapseDial.CLIP)?.let { it / 1_000f },
        "gesetzt" to when (setting.limit) {
            is TimeLapseLimit.Recording -> "aufnahmedauer"
            is TimeLapseLimit.Clip -> "videolaenge"
            is TimeLapseLimit.Auto -> "beide"
            null -> null
        },
    )

    private fun strength(state: CameraScreenState): Map<String, Any?>? = when {
        state.slowMotionRates.isNotEmpty() ->
            mapOf("wert" to state.slowMotionRates.firstOrNull { it.active }?.factor, "werte" to state.slowMotionRates.map { it.factor })
        state.timeLapseFactors.isNotEmpty() ->
            mapOf(
                // Whole numbers without a decimal; two given times can come to 16.8.
                "wert" to state.timeLapseFactor?.let { if (it % 1.0 == 0.0) it.toInt() else it.toFloat() },
                "auto" to (state.timeLapseLimit is TimeLapseLimit.Auto),
                "werte" to state.timeLapseFactors,
            )
        else -> null
    }

    private fun <T> row(row: SettingRow<T>, name: (T) -> String) = mapOf("wert" to name(row.selected), "werte" to row.options.map(name))

    private fun result(result: CameraResult): Map<String, Any?> = when (result) {
        is CameraResult.Saved -> mapOf(
            "ok" to true,
            "art" to CAPTURE_MODES.getValue(result.mode),
            "uri" to result.uri,
            "filmchen" to result.subfolder,
            // A recording that ended early but was saved (e.g. the app went away).
            "abbruch" to result.endReason?.let(::errorFields),
        )
        is CameraResult.Failed -> mapOf("ok" to false, "fehler" to errorFields(result.error))
    }

    /** What runs and keeps the controls away (#191); empty when nothing does. */
    private fun busy(state: CameraScreenState): List<String> {
        val camera = viewModel.cameraState()
        return buildList {
            if (camera.nightCaptureRunning) add("nachtfoto") else if (camera.photosInProgress > 0) add("speichern")
            if (state.countdown != null) add("countdown")
            if (state.isRecording) add("aufnahme")
        }
    }

    /** Nothing runs and the controls are back: the switch (gone like the mode bar while busy), the shutter, no photo pending. */
    private fun free(): Boolean {
        val state = viewModel.currentScreenState()
        return state.worldSwitchVisible && state.shutterEnabled && viewModel.cameraState().photosInProgress == 0
    }

    /** `ok` only when the camera took it: a refusal (e.g. while a photo is saved) answers „abgelehnt“. */
    private fun done(action: () -> Unit): AgentAnswer {
        val refusals = viewModel.cameraState().rejectionSeq
        action()
        if (viewModel.cameraState().rejectionSeq != refusals) return AgentAnswer.error("abgelehnt", "grund" to "Die Kamera hat abgelehnt, z. B. weil gerade gespeichert wird.")
        return AgentAnswer(true, json("ok" to true))
    }

    private fun errorFields(error: CameraError): Map<String, Any?> = mapOf("code" to error.code.name, "text" to error.message)

    private fun invalid(reason: String) = AgentAnswer.error("ungueltig", "grund" to reason)

    private fun unavailable(reason: String) = AgentAnswer.error("nicht-verfuegbar", "grund" to reason)

    private fun unknownValue(cmd: String?, value: String?, allowed: Collection<String>) =
        AgentAnswer.error("unbekannt", "befehl" to cmd, "wert" to value, "werte" to allowed.toList())

    companion object {
        val COMMANDS = listOf(
            "status", "modus", "dual", "timer", "licht", "nachtautomatik", "raster", "zoom", "pause", "pausetimer", "staerke",
            "aufnahmedauer", "videolaenge", "helligkeit", "warm",
            "zuruecksetzen", "seitenverhaeltnis", "fotoaufloesung", "aufloesung", "filmchen", "kamera", "foto", "ausloesen", "seite", "warte",
        )

        // The receiver holds the broadcast open with goAsync meanwhile: `am broadcast` queues in the background (60 s
        // until a broadcast ANR), with --receiver-foreground 10 s; 9 s of gaps leave room for the steps themselves.
        const val MAX_WAIT_MS = 9_000
        const val MAX_TIMES = 50
        const val MAX_GAP_MS = 2_000
        private const val POLL_MS = 50L
        private const val TOGGLE = "wechseln"
        private const val READY = "bereit"
        private const val FREE = "frei"
        private const val NO_LIMIT_WORD = "unbegrenzt"
        private const val AUTO_WORD = "auto"
        private const val ZOOM_MATCH = 0.01f
        private val CAPTURE_MODES = mapOf(
            CaptureMode.PHOTO to "foto",
            CaptureMode.VIDEO to "video",
            CaptureMode.SLOW_MOTION to "zeitlupe",
            CaptureMode.TIME_LAPSE to "zeitraffer",
        )
        private val LIGHT_KINDS = mapOf(LightKind.FLASH to "blitz", LightKind.TORCH to "lampe", LightKind.RING to "ring")
        private val MODES = linkedMapOf(
            "foto" to ScreenMode.PHOTO,
            "nacht" to ScreenMode.NIGHT,
            "astro" to ScreenMode.ASTRO,
            "video" to ScreenMode.VIDEO,
            "zeitlupe" to ScreenMode.SLOW_MOTION,
            "zeitraffer" to ScreenMode.TIME_LAPSE,
        )
        private val LENSES = linkedMapOf("hinten" to LensFacing.BACK, "vorne" to LensFacing.FRONT)
        private val ON_OFF = linkedMapOf("an" to true, "aus" to false)
    }
}

private fun aspectName(aspect: PhotoAspect) = "${aspect.long}:${aspect.short}"

private fun qualityName(quality: VideoQuality) = quality.name.lowercase()

/** A JSON object; values are strings, numbers, booleans, null, lists of strings or maps (nested objects). */
internal fun json(vararg fields: Pair<String, Any?>): String =
    fields.joinToString(",", "{", "}") { (key, value) -> "${quote(key)}:${jsonValue(value)}" }

private fun jsonValue(value: Any?): String = when (value) {
    null -> "null"
    is Boolean, is Number -> value.toString()
    is Collection<*> -> value.joinToString(",", "[", "]") { jsonValue(it) }
    is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (key, v) -> "${quote(key.toString())}:${jsonValue(v)}" }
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
