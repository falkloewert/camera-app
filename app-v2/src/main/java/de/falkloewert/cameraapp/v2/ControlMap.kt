package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoTool
import de.falkloewert.cameraapp.feature.gallery.GalleryTool

/** The half of the camera a mode belongs to; the Foto/Video switch picks one (docs/DESIGN-SYSTEM.md §6.5). */
enum class CaptureWorld { PHOTO, VIDEO }

/**
 * One mode the screen can be in: the engine's [capture] mode, with [dual] the dual camera (selfie bubble) on top. The
 * mode bar shows only the capture modes; dual is a switch in the rail (#125), so DUAL_PHOTO and DUAL_VIDEO are the
 * combinations, kept here because they offer other controls. [night] is the engine's night mode (#142), a photo that
 * always runs night; [astro] is the long-exposure astro mode (#224) on top of it, with its own controls. Unlike dual
 * both have their own place in the mode bar. PANORAMA and SPHERE share one place there, see [barMode].
 */
enum class ScreenMode(val capture: CaptureMode, val dual: Boolean = false, val night: Boolean = false, val astro: Boolean = false) {
    PHOTO(CaptureMode.PHOTO),
    DUAL_PHOTO(CaptureMode.PHOTO, dual = true),
    NIGHT(CaptureMode.PHOTO, night = true),
    ASTRO(CaptureMode.PHOTO, astro = true),
    PANORAMA(CaptureMode.PHOTO),
    SPHERE(CaptureMode.PHOTO),
    SWEEP(CaptureMode.PHOTO),
    SCAN(CaptureMode.PHOTO),
    VIDEO(CaptureMode.VIDEO),
    DUAL_VIDEO(CaptureMode.VIDEO, dual = true),
    SLOW_MOTION(CaptureMode.SLOW_MOTION),
    TIME_LAPSE(CaptureMode.TIME_LAPSE),
    ;

    val guided get() = this == PANORAMA || this == SPHERE || this == SWEEP

    /** The entry of the mode bar this mode belongs to: one „Pano/360°“ for both guided series (#335). */
    val barMode get() = if (this == SPHERE || this == SWEEP) PANORAMA else this

    companion object {
        fun of(capture: CaptureMode, dual: Boolean, night: Boolean = false, astro: Boolean = false): ScreenMode =
            entries.first {
                !it.guided && it != SCAN && it.capture == capture && it.dual == dual &&
                    it.night == (night && !dual && !astro && capture == CaptureMode.PHOTO) &&
                    it.astro == (astro && !dual && !night && capture == CaptureMode.PHOTO)
            }
    }
}

/** Where on the camera screen a control sits. */
enum class Place(val label: String) {
    VIEWFINDER("Sucher"),
    STATUS_BAND("Schwarzband oben"),
    TOP_BAR("Kopfzeile"),
    FOCUS_RING("am Fokus-Ring"),
    ABOVE_SHUTTER("über dem Auslöser"),
    SHUTTER_ROW("Auslöser-Zeile"),
    DOCK("Dock links"),
    DOCK_RIGHT("Dock rechts"),
    PRO_PANEL("Regler-Blatt"),
    RAIL("Leiste oben rechts"),
    RAIL_MORE("Leiste, aufgeklappt"),
    SETTINGS_SHEET("Einstellungs-Blatt"),
    BUBBLE("an der Blase"),
}

/** Every control the camera screen can show, each at exactly one [place]. */
enum class Control(val label: String, val place: Place) {
    SCAN_COVERAGE("3D-Abdeckung", Place.VIEWFINDER),
    SCAN_COMPUTER("Computer koppeln", Place.SETTINGS_SHEET),
    GUIDE("Ziel und Fortschritt", Place.VIEWFINDER),
    /** Line at the horizon, cross looking straight down (#300). In the normal modes only while the phone is held still. */
    LEVEL("Wasserwaage", Place.VIEWFINDER),
    PANO_LENS("Feste Linsenstufen", Place.ABOVE_SHUTTER),
    PANO_CANCEL("Serie abbrechen", Place.SHUTTER_ROW),
    /** What „Pano/360°“ takes now, like [NIGHT_PILL]; a tap opens the sheet with [PANO_KIND] (#335). */
    PANO_PILL("Pano-Pille", Place.DOCK_RIGHT),
    PANO_KIND("Panorama, 360° oder Sweep", Place.PRO_PANEL),
    /** The „?“ opening Info & Hilfe (#138): general things, not camera settings; in every mode, gone while busy like the rail. */
    HELP("Info & Hilfe", Place.STATUS_BAND),
    /** Mode glyph and current speed right of the Foto/Video switch (#265): a tap opens the sheet on [PRO_SPEED]. */
    SPEED_PILL("Stärke-Pille", Place.DOCK_RIGHT),
    MIC_HINT("Hinweis „Kein Ton“", Place.TOP_BAR),
    BRIGHTNESS("Helligkeit", Place.FOCUS_RING),
    WARMTH("Warm/Kalt", Place.FOCUS_RING),

    /** Badge while brightness or warm/cold is off neutral (#112); a tap resets both. Shows only what the session takes. */
    ADJUSTMENTS("Verstellt-Hinweis", Place.TOP_BAR),
    ZOOM("Zoom-Pille mit Rad", Place.ABOVE_SHUTTER),

    /** Moon and the estimated seconds right of the Foto/Video switch (#142): in photo only while night runs, a tap picks night mode. */
    NIGHT_PILL("Nacht-Pille", Place.DOCK_RIGHT),
    /** Auto/Max/Astro choice of the night sheet (#218), in the zoom pill's place above the shutter while the night tile is open. */
    NIGHT_SETTING("Nacht-Stufen", Place.ABOVE_SHUTTER),
    PRO("Regler öffnen", Place.DOCK_RIGHT),
    PRO_BRIGHTNESS("Helligkeit", Place.PRO_PANEL),
    PRO_WARMTH("Weißabgleich", Place.PRO_PANEL),
    PRO_FOCUS("Fokus", Place.PRO_PANEL),
    PRO_ISO("ISO", Place.PRO_PANEL),
    PRO_SHUTTER("Verschlusszeit", Place.PRO_PANEL),
    PRO_RESET("Alle zurücksetzen", Place.PRO_PANEL),
    PRO_RULER("Maßband", Place.ABOVE_SHUTTER),
    /** The night tile of the Regler-Blatt (#218): only in night mode, the tile row has no other entry there. */
    PRO_NIGHT("Nacht", Place.PRO_PANEL),
    /** The speed tile of the Regler-Blatt (#265): slow motion and time lapse open the sheet on it. */
    PRO_SPEED("Geschwindigkeit", Place.PRO_PANEL),
    /** Speed choices over the shutter while [PRO_SPEED] is open (#265), in the zoom pill's place; time lapse with a wheel (#217). */
    SPEED_SETTING("Geschwindigkeit-Stufen", Place.ABOVE_SHUTTER),
    /** Time lapse (#219): ends by itself after so much filming. Coupled with [PRO_CLIP_LENGTH] through the speed. */
    PRO_RECORD_TIME("Aufnahmedauer", Place.PRO_PANEL),
    /** Time lapse (#219): ends by itself once the video is so long. */
    PRO_CLIP_LENGTH("Videolänge", Place.PRO_PANEL),
    /** Times over the shutter while [PRO_RECORD_TIME] or [PRO_CLIP_LENGTH] is open, stops and wheel. */
    LENGTH_SETTING("Längen-Stufen mit Rad", Place.ABOVE_SHUTTER),

    /** Right of the shutter, never while recording: there [VIDEO_PHOTO] takes the place and [RECORDING_LENS_SWITCH] moves up (#195). */
    LENS_SWITCH("Kamera wechseln", Place.SHUTTER_ROW),

    /** Only while recording (#195, like Google Camera), also paused: a photo, the clip goes on. In the lens switch's place. */
    VIDEO_PHOTO("Foto beim Filmen", Place.SHUTTER_ROW),
    PAUSE("Pause", Place.SHUTTER_ROW),
    SETTINGS("Einstellungen", Place.DOCK),

    /**
     * The lens switch while recording and paused (#195, like Snapchat): top of the rail, above the light. Only where a
     * clip goes on with the other lens; before and after the recording it is [LENS_SWITCH].
     */
    RECORDING_LENS_SWITCH("Kamera wechseln beim Filmen", Place.RAIL),

    /**
     * Flash for a photo, the torch for a recording, the screen in front as ring light (#123); one button, what
     * it lights depends on mode and lens.
     */
    LIGHT("Licht", Place.RAIL),

    /** Auto night (moon with an A): night only in the dark; shares [de.falkloewert.cameraapp.core.camera.CaptureSettings.light] with the flash, so one turns the other off. */
    NIGHT("Nacht", Place.RAIL),
    DUAL("Dual", Place.RAIL),
    FILMCHEN("Filmchen", Place.RAIL),
    /** Only in a paused recording (#197): delays the next resume, for one resume only, never stored. */
    PAUSE_TIMER("Pause-Timer", Place.RAIL),
    /** Self-timer for every mode (#180, one value for photo and video): the countdown ends in the photo or the start of the recording. */
    TIMER("Timer", Place.RAIL_MORE),
    GRID("Raster", Place.RAIL_MORE),
    PHOTO_ASPECT("Seitenverhältnis", Place.SETTINGS_SHEET),
    PHOTO_RESOLUTION("Foto-Auflösung", Place.SETTINGS_SHEET),
    VIDEO_QUALITY("Video-Auflösung", Place.SETTINGS_SHEET),
    BUBBLE_SIZE("Blasen-Griff", Place.BUBBLE),
    BUBBLE_LOOK("Blasen-Look", Place.BUBBLE),
    BUBBLE_LOOKS("Blasen-Looks im Durchschalten", Place.SETTINGS_SHEET),
    BUBBLE_BORDER("Blasen-Randfarbe", Place.SETTINGS_SHEET),
}

/**
 * One mode: its world and the controls it may show (each still only where the camera supports it). [locked] are rail
 * buttons this mode rules out though its world has them (#160): they stay grey at their place and a tap says why,
 * instead of leaving the user wondering where they went.
 */
data class ModeEntry(
    val mode: ScreenMode,
    val label: String,
    val world: CaptureWorld,
    val controls: Set<Control>,
    val locked: Set<Control> = emptySet(),
    val upcoming: Set<Control> = emptySet(),
    /** Controls of the mode's sheet that stay grey with a mode-specific reason (in place, like [upcoming]). */
    val unavailable: Set<Control> = emptySet(),
)

/**
 * The single place that decides which mode belongs to which world and which control may appear where: the
 * screen shows at most what this map allows, the camera (capabilities, night or high-speed session) may still
 * withhold a control. docs/DESIGN-SYSTEM.md carries the same table ([markdownTable], kept in sync by a test).
 * A new feature changes this map first, so its place is decided once and visible in one diff.
 */
object ControlMap {

    val entries: List<ModeEntry> = listOf(
        // Order of the mode bar (#335): what catches more light on the left, Foto and Video selected at the start.
        // Astro (#224): a night photo with long multi-frame exposure, its own countdown instead of the self-timer, no
        // light, no dual, no manual white balance; the night choice pill (Aus/Auto/Max/Astro) shows Astro active.
        ModeEntry(
            ScreenMode.ASTRO, "Astro", CaptureWorld.PHOTO,
            setOf(
                Control.HELP, Control.LEVEL, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.ZOOM, Control.NIGHT_PILL, Control.NIGHT_SETTING,
                Control.PRO_NIGHT, Control.PRO_BRIGHTNESS, Control.PRO_RESET, Control.PRO_RULER,
                Control.LENS_SWITCH, Control.SETTINGS, Control.FILMCHEN, Control.GRID, Control.PHOTO_ASPECT,
            ),
            locked = setOf(Control.LIGHT, Control.DUAL),
            upcoming = setOf(Control.PRO_FOCUS, Control.PRO_ISO, Control.PRO_SHUTTER),
            unavailable = setOf(Control.PRO_WARMTH),
        ),
        // Night always (#142): no flash (light) and no auto night, the session runs night anyway; no dual (a snapshot
        // of the preview) and no warmth (the night extension takes no manual white balance). Light and dual stay grey:
        // a product choice (#160), the reducer could switch to dual like slow motion does, but night would silently end.
        ModeEntry(
            ScreenMode.NIGHT, "Nacht", CaptureWorld.PHOTO,
            setOf(
                Control.HELP, Control.LEVEL, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.ZOOM, Control.NIGHT_PILL, Control.NIGHT_SETTING,
                Control.PRO_NIGHT, Control.PRO_BRIGHTNESS, Control.PRO_RESET, Control.PRO_RULER,
                Control.LENS_SWITCH, Control.SETTINGS, Control.FILMCHEN, Control.TIMER, Control.GRID, Control.PHOTO_ASPECT,
            ),
            locked = setOf(Control.LIGHT, Control.DUAL),
            upcoming = setOf(Control.PRO_FOCUS, Control.PRO_ISO, Control.PRO_SHUTTER),
            unavailable = setOf(Control.PRO_WARMTH),
        ),
        ModeEntry(
            ScreenMode.PHOTO, "Foto", CaptureWorld.PHOTO,
            setOf(
                Control.HELP, Control.LEVEL, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.WARMTH, Control.ZOOM, Control.NIGHT_PILL, Control.NIGHT_SETTING,
                Control.LENS_SWITCH, Control.SETTINGS, Control.PRO, Control.PRO_BRIGHTNESS, Control.PRO_WARMTH, Control.PRO_RESET,
                Control.PRO_RULER, Control.PRO_NIGHT,
                Control.LIGHT, Control.NIGHT, Control.DUAL, Control.FILMCHEN, Control.TIMER, Control.GRID, Control.PHOTO_ASPECT,
                Control.PHOTO_RESOLUTION,
            ),
            upcoming = setOf(Control.PRO_FOCUS, Control.PRO_ISO, Control.PRO_SHUTTER),
        ),
        // A snapshot of the composited preview: no night, no flash, no manual white balance; light is the ring light
        // plus the torch for the frame (#123). The lens button swaps frame and bubble; zoom, focus and brightness act
        // on the camera in the frame.
        ModeEntry(
            ScreenMode.DUAL_PHOTO, "Dual", CaptureWorld.PHOTO,
            setOf(
                Control.HELP, Control.LEVEL, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.ZOOM, Control.LENS_SWITCH, Control.SETTINGS, Control.LIGHT,
                Control.DUAL, Control.FILMCHEN,
                Control.TIMER, Control.GRID, Control.PHOTO_ASPECT, Control.BUBBLE_SIZE, Control.BUBBLE_LOOK,
                Control.BUBBLE_LOOKS, Control.BUBBLE_BORDER,
            ),
            locked = setOf(Control.NIGHT),
        ),
        // Two kinds of one mode „Pano/360°“ in the bar (#335), chosen in the sheet; two entries because the controls differ.
        // Independent, fixed 4:3 capture sessions. Never route a series past an active Filmchen.
        ModeEntry(
            ScreenMode.PANORAMA, "Panorama", CaptureWorld.PHOTO,
            setOf(Control.GUIDE, Control.LEVEL, Control.PANO_LENS, Control.PANO_CANCEL, Control.PANO_PILL, Control.PANO_KIND, Control.LENS_SWITCH),
            locked = setOf(Control.LIGHT, Control.DUAL),
        ),
        ModeEntry(
            ScreenMode.SPHERE, "360°", CaptureWorld.PHOTO,
            setOf(Control.GUIDE, Control.LEVEL, Control.PANO_LENS, Control.PANO_CANCEL, Control.PANO_PILL, Control.PANO_KIND),
            locked = setOf(Control.LIGHT, Control.DUAL),
        ),
        // Free sweep (#268): same place in the bar and sheet as Panorama/360°, own fixed back-camera session.
        ModeEntry(
            ScreenMode.SWEEP, "Sweep", CaptureWorld.PHOTO,
            setOf(Control.GUIDE, Control.PANO_CANCEL, Control.PANO_PILL, Control.PANO_KIND),
            locked = setOf(Control.LIGHT, Control.DUAL),
        ),
        ModeEntry(
            ScreenMode.SCAN, "3D scan", CaptureWorld.PHOTO,
            setOf(Control.HELP, Control.SETTINGS, Control.SCAN_COMPUTER, Control.SCAN_COVERAGE, Control.PAUSE),
            locked = setOf(Control.LIGHT, Control.DUAL),
        ),
        // Light is the torch here, the only help in the dark: night video was dropped (#126).
        ModeEntry(
            ScreenMode.VIDEO, "Video", CaptureWorld.VIDEO,
            setOf(
                Control.HELP, Control.LEVEL, Control.MIC_HINT, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.WARMTH, Control.ZOOM, Control.LENS_SWITCH, Control.PAUSE,
                Control.VIDEO_PHOTO, Control.RECORDING_LENS_SWITCH, Control.PAUSE_TIMER, Control.SETTINGS, Control.LIGHT, Control.DUAL, Control.FILMCHEN,
                Control.TIMER, Control.GRID, Control.VIDEO_QUALITY,
            ),
        ),
        // Records the composited frame in a fixed quality (two cameras at once stream at most 1440p). The photo while
        // recording saves that frame from the preview, like the dual photo; the lens switch swaps frame and bubble live.
        ModeEntry(
            ScreenMode.DUAL_VIDEO, "Dual", CaptureWorld.VIDEO,
            setOf(
                Control.HELP, Control.LEVEL, Control.MIC_HINT, Control.BRIGHTNESS, Control.ADJUSTMENTS, Control.ZOOM, Control.LENS_SWITCH, Control.PAUSE, Control.PAUSE_TIMER,
                Control.VIDEO_PHOTO, Control.RECORDING_LENS_SWITCH,
                Control.SETTINGS, Control.LIGHT, Control.DUAL, Control.FILMCHEN, Control.TIMER, Control.GRID, Control.BUBBLE_SIZE, Control.BUBBLE_LOOK,
                Control.BUBBLE_LOOKS, Control.BUBBLE_BORDER,
            ),
        ),
        // The high-speed session takes no manual white balance and records its own quality, so settings has nothing.
        // Dual turns on with video (CameraStateReducer: SetDual).
        ModeEntry(
            ScreenMode.SLOW_MOTION, "Zeitlupe", CaptureWorld.VIDEO,
            setOf(
                Control.HELP, Control.LEVEL, Control.SPEED_PILL, Control.PRO_SPEED, Control.SPEED_SETTING, Control.BRIGHTNESS, Control.ADJUSTMENTS,
                Control.ZOOM, Control.LENS_SWITCH, Control.LIGHT, Control.DUAL, Control.FILMCHEN, Control.TIMER, Control.GRID,
            ),
        ),
        // Time-lapse clips carry no sound, so no microphone hint.
        ModeEntry(
            ScreenMode.TIME_LAPSE, "Zeitraffer", CaptureWorld.VIDEO,
            setOf(
                Control.HELP, Control.LEVEL, Control.SPEED_PILL, Control.PRO_SPEED, Control.SPEED_SETTING, Control.PRO_RECORD_TIME,
                Control.PRO_CLIP_LENGTH, Control.LENGTH_SETTING, Control.BRIGHTNESS, Control.ADJUSTMENTS,
                Control.WARMTH, Control.ZOOM, Control.LENS_SWITCH, Control.PAUSE, Control.SETTINGS, Control.LIGHT, Control.DUAL, Control.FILMCHEN, Control.TIMER,
                Control.GRID, Control.VIDEO_QUALITY,
            ),
        ),
    )

    private val byMode = entries.associateBy { it.mode }

    init {
        // ponytail: only the rail's visible buttons lock; the hint would cover the name pills behind the arrow.
        // Lock RAIL_MORE too once timer or grid can be ruled out by a mode.
        entries.forEach { e ->
            require(e.upcoming.all { it.place == Place.PRO_PANEL && it !in e.controls })
            require(e.unavailable.all { it.place == Place.PRO_PANEL && it !in e.controls && it !in e.upcoming })
            require(e.locked.none { it in e.controls || it.place != Place.RAIL }) { "${e.mode}: locked controls are rail buttons it does not offer" }
        }
    }

    fun entry(mode: ScreenMode): ModeEntry = checkNotNull(byMode[mode]) { "$mode missing in ControlMap" }

    fun allows(mode: ScreenMode, control: Control): Boolean = control in entry(mode).controls

    fun world(mode: ScreenMode): CaptureWorld = entry(mode).world

    /** Modes of [world] in the order of the mode bar: the capture modes, dual is the rail's switch. */
    fun modes(world: CaptureWorld): List<ScreenMode> = entries.filter { it.world == world && !it.mode.dual }.map { it.mode }

    /** A hint on the selfie strip only. Never include a locked mode in camera or agent choices. */
    fun showRearOnlySlowMotion(world: CaptureWorld, front: Boolean, frontSlow: Boolean, rearSlow: Boolean) =
        world == CaptureWorld.VIDEO && front && !frontSlow && rearSlow

    /** The table as it stands in docs/DESIGN-SYSTEM.md: one row per control, one column per mode. */
    fun markdownTable(): String = buildString {
        // The `NAME`s are the test tags the acceptance UI walk reads (scripts/acceptance/ui-walk.py).
        appendLine("| Bedienelement | Ort | " + entries.joinToString(" | ") { "${it.label} (${worldLabel(it.world)}) `${it.mode.name}`" } + " |")
        appendLine("|---|---|" + entries.joinToString("") { "---|" })
        Control.entries.forEach { control ->
            appendLine(
                "| ${control.label} `${control.name}` | ${control.place.label} | " +
                    entries.joinToString(" | ") {
                        when (control) {
                            in it.controls -> "✓"
                            in it.locked, in it.upcoming, in it.unavailable -> "grau"
                            else -> "–"
                        }
                    } + " |",
            )
        }
        // Editor tools have no camera mode. Keep them out of ScreenMode and camera capability checks.
        appendLine()
        appendLine("| Filmchen-Editor | Ort | Sichtbar |")
        appendLine("|---|---|---|")
        VideoTool.entries.forEach { appendLine("| ${it.label} `${it.name}` | ${it.place} | ${it.visible} |") }
        appendLine()
        appendLine("| Galerie-Betrachter | Ort | Sichtbar |")
        appendLine("|---|---|---|")
        GalleryTool.entries.forEach { appendLine("| ${it.label} `${it.name}` | ${it.place} | ${it.visible} |") }
    }

    private fun worldLabel(world: CaptureWorld) = when (world) {
        CaptureWorld.PHOTO -> "Foto"
        CaptureWorld.VIDEO -> "Video"
    }
}
