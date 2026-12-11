package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.CaptureMode

/** The half of the camera a mode belongs to; the Foto/Video switch picks one (docs/DESIGN-SYSTEM.md §6.5). */
enum class CaptureWorld { PHOTO, VIDEO }

/** One mode of the mode bar: the engine's [capture] mode, with [dual] the dual camera (selfie bubble) on top. */
enum class ScreenMode(val capture: CaptureMode, val dual: Boolean = false) {
    PHOTO(CaptureMode.PHOTO),
    DUAL_PHOTO(CaptureMode.PHOTO, dual = true),
    VIDEO(CaptureMode.VIDEO),
    DUAL_VIDEO(CaptureMode.VIDEO, dual = true),
    SLOW_MOTION(CaptureMode.SLOW_MOTION),
    TIME_LAPSE(CaptureMode.TIME_LAPSE),
    ;

    companion object {
        fun of(capture: CaptureMode, dual: Boolean): ScreenMode = entries.first { it.capture == capture && it.dual == dual }
    }
}

/** Where on the camera screen a control sits. */
enum class Place(val label: String) {
    TOP_BAR("Kopfzeile"),
    FOCUS_RING("am Fokus-Ring"),
    ABOVE_SHUTTER("über dem Auslöser"),
    SHUTTER_ROW("Auslöser-Zeile"),
    DOCK("Dock links"),
    DOCK_RIGHT("Dock rechts"),
    SETTINGS_SHEET("Einstellungs-Blatt"),
    BUBBLE("an der Blase"),
}

/** Every control the camera screen can show, each at exactly one [place]. */
enum class Control(val label: String, val place: Place) {
    NIGHT("Nacht-Anzeige", Place.TOP_BAR),
    SLOW_MOTION_RATE("Zeitlupen-Stärke", Place.TOP_BAR),
    TIME_LAPSE_FACTOR("Zeitraffer-Stärke", Place.TOP_BAR),
    MIC_HINT("Hinweis „Kein Ton“", Place.TOP_BAR),
    BRIGHTNESS("Helligkeit", Place.FOCUS_RING),
    WARMTH("Warm/Kalt", Place.FOCUS_RING),
    ZOOM("Zoom-Stufen", Place.ABOVE_SHUTTER),
    LENS_SWITCH("Kamera wechseln", Place.SHUTTER_ROW),
    PAUSE("Pause", Place.SHUTTER_ROW),
    SETTINGS("Einstellungen", Place.DOCK),
    FILMCHEN("Filmchen", Place.DOCK_RIGHT),
    TIMER("Timer", Place.SETTINGS_SHEET),
    PHOTO_ASPECT("Seitenverhältnis", Place.SETTINGS_SHEET),
    LIGHT("Mehr Licht", Place.SETTINGS_SHEET),
    VIDEO_QUALITY("Video-Auflösung", Place.SETTINGS_SHEET),
    TORCH("Taschenlampe", Place.SETTINGS_SHEET),
    BUBBLE_SIZE("Blasen-Griff", Place.BUBBLE),
    BUBBLE_LOOK("Blasen-Look", Place.BUBBLE),
    BUBBLE_LOOKS("Blasen-Looks im Durchschalten", Place.SETTINGS_SHEET),
    BUBBLE_BORDER("Blasen-Randfarbe", Place.SETTINGS_SHEET),
}

/** One mode: its world and the controls it may show (each still only where the camera supports it). */
data class ModeEntry(val mode: ScreenMode, val label: String, val world: CaptureWorld, val controls: Set<Control>)

/**
 * The single place that decides which mode belongs to which world and which control may appear where: the
 * screen shows at most what this map allows, the camera (capabilities, night or high-speed session) may still
 * withhold a control. docs/DESIGN-SYSTEM.md carries the same table ([markdownTable], kept in sync by a test).
 * A new feature changes this map first, so its place is decided once and visible in one diff.
 */
object ControlMap {

    val entries: List<ModeEntry> = listOf(
        ModeEntry(
            ScreenMode.PHOTO, "Foto", CaptureWorld.PHOTO,
            setOf(
                Control.NIGHT, Control.BRIGHTNESS, Control.WARMTH, Control.ZOOM, Control.LENS_SWITCH,
                Control.SETTINGS, Control.FILMCHEN, Control.TIMER, Control.PHOTO_ASPECT, Control.LIGHT,
            ),
        ),
        // A snapshot of the composited preview: no night, no flash, no manual white balance. The lens button
        // swaps frame and bubble; zoom, focus and brightness act on the camera in the frame.
        ModeEntry(
            ScreenMode.DUAL_PHOTO, "Dual", CaptureWorld.PHOTO,
            setOf(
                Control.BRIGHTNESS, Control.ZOOM, Control.LENS_SWITCH, Control.SETTINGS, Control.FILMCHEN, Control.TIMER,
                Control.PHOTO_ASPECT, Control.BUBBLE_SIZE, Control.BUBBLE_LOOK, Control.BUBBLE_LOOKS, Control.BUBBLE_BORDER,
            ),
        ),
        ModeEntry(
            ScreenMode.VIDEO, "Video", CaptureWorld.VIDEO,
            setOf(
                Control.NIGHT, Control.MIC_HINT, Control.FILMCHEN, Control.BRIGHTNESS, Control.WARMTH, Control.ZOOM,
                Control.LENS_SWITCH, Control.PAUSE, Control.SETTINGS, Control.LIGHT, Control.VIDEO_QUALITY, Control.TORCH,
            ),
        ),
        // Records the composited frame in a fixed quality (two cameras at once stream at most 1440p).
        ModeEntry(
            ScreenMode.DUAL_VIDEO, "Dual", CaptureWorld.VIDEO,
            setOf(
                Control.MIC_HINT, Control.FILMCHEN, Control.BRIGHTNESS, Control.ZOOM, Control.LENS_SWITCH, Control.PAUSE,
                Control.SETTINGS, Control.TORCH, Control.BUBBLE_SIZE, Control.BUBBLE_LOOK, Control.BUBBLE_LOOKS, Control.BUBBLE_BORDER,
            ),
        ),
        // The high-speed session takes no manual white balance and records its own quality.
        ModeEntry(
            ScreenMode.SLOW_MOTION, "Zeitlupe", CaptureWorld.VIDEO,
            setOf(
                Control.SLOW_MOTION_RATE, Control.BRIGHTNESS, Control.ZOOM, Control.LENS_SWITCH,
                Control.SETTINGS, Control.FILMCHEN, Control.TORCH,
            ),
        ),
        // Time-lapse clips carry no sound, so no microphone hint.
        ModeEntry(
            ScreenMode.TIME_LAPSE, "Zeitraffer", CaptureWorld.VIDEO,
            setOf(
                Control.TIME_LAPSE_FACTOR, Control.BRIGHTNESS, Control.WARMTH, Control.ZOOM, Control.LENS_SWITCH,
                Control.SETTINGS, Control.FILMCHEN, Control.VIDEO_QUALITY, Control.TORCH,
            ),
        ),
    )

    private val byMode = entries.associateBy { it.mode }

    fun entry(mode: ScreenMode): ModeEntry = checkNotNull(byMode[mode]) { "$mode missing in ControlMap" }

    fun allows(mode: ScreenMode, control: Control): Boolean = control in entry(mode).controls

    fun world(mode: ScreenMode): CaptureWorld = entry(mode).world

    /** Modes of [world] in the order of the mode bar. */
    fun modes(world: CaptureWorld): List<ScreenMode> = entries.filter { it.world == world }.map { it.mode }

    /** The table as it stands in docs/DESIGN-SYSTEM.md: one row per control, one column per mode. */
    fun markdownTable(): String = buildString {
        // The `NAME`s are the test tags the acceptance UI walk reads (scripts/acceptance/ui-walk.py).
        appendLine("| Bedienelement | Ort | " + entries.joinToString(" | ") { "${it.label} (${worldLabel(it.world)}) `${it.mode.name}`" } + " |")
        appendLine("|---|---|" + entries.joinToString("") { "---|" })
        Control.entries.forEach { control ->
            appendLine(
                "| ${control.label} `${control.name}` | ${control.place.label} | " +
                    entries.joinToString(" | ") { if (control in it.controls) "✓" else "–" } + " |",
            )
        }
    }

    private fun worldLabel(world: CaptureWorld) = when (world) {
        CaptureWorld.PHOTO -> "Foto"
        CaptureWorld.VIDEO -> "Video"
    }
}
