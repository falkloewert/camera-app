package de.falkloewert.cameraapp.v2.agent

import de.falkloewert.cameraapp.feature.filmchen.editor.VideoTool
import de.falkloewert.cameraapp.feature.gallery.GalleryTool
import de.falkloewert.cameraapp.v2.Control
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every control of the Bedien-Landkarte ([Control]) has an agent command or a reason why not yet (#191): a new control
 * without either turns the build red, so the agent control does not fall behind the screen unnoticed.
 */
class AgentCoverageTest {

    /** The command that taps the control. */
    private val covered = mapOf(
        Control.HELP to "seite",
        Control.ZOOM to "zoom",
        // The pill's tap picks night mode.
        Control.NIGHT_PILL to "modus",
        Control.LENS_SWITCH to "kamera",
        Control.RECORDING_LENS_SWITCH to "kamera",
        Control.VIDEO_PHOTO to "foto",
        Control.PAUSE to "pause",
        Control.PAUSE_TIMER to "pausetimer",
        Control.LIGHT to "licht",
        Control.NIGHT to "nachtautomatik",
        Control.DUAL to "dual",
        Control.TIMER to "timer",
        Control.GRID to "raster",
        Control.SPEED_SETTING to "staerke",
        Control.PRO_RECORD_TIME to "aufnahmedauer",
        Control.PRO_CLIP_LENGTH to "videolaenge",
        Control.LENGTH_SETTING to "aufnahmedauer",
        Control.PRO_BRIGHTNESS to "helligkeit",
        Control.PRO_WARMTH to "warm",
        Control.PRO_RESET to "zuruecksetzen",
        Control.BRIGHTNESS to "helligkeit",
        Control.WARMTH to "warm",
        Control.ADJUSTMENTS to "zuruecksetzen",
        Control.FILMCHEN to "filmchen",
        Control.PHOTO_ASPECT to "seitenverhaeltnis",
        Control.PHOTO_RESOLUTION to "fotoaufloesung",
        Control.VIDEO_QUALITY to "aufloesung",
    )

    /** No command of its own, with why. */
    private val withoutCommand = mapOf(
        Control.SCAN_COVERAGE to "noch nicht, die Aufnahme braucht Bewegung und echte Tiefendaten",
        Control.SCAN_COMPUTER to "noch nicht, Kopplung nur am Gerät per QR-Code",
        Control.GUIDE to "noch nicht, Zielpunkte erfordern eine reale Drehbewegung",
        Control.LEVEL to "nur Anzeige, folgt der Haltung des Geräts",
        Control.PANO_LENS to "noch nicht, eigene Kamera-Sitzung ohne freien Zoom",
        Control.PANO_CANCEL to "noch nicht, die Serie startet nur am Gerät",
        Control.PANO_PILL to "öffnet nur das Blatt mit PANO_KIND",
        Control.PANO_KIND to "noch nicht, der Befehl modus kennt die geführten Serien nicht",
        Control.PRO to "öffnet nur das Blatt, die Werte haben Befehle",
        Control.PRO_RULER to "steuert den gewählten Wert über helligkeit oder warm",
        Control.PRO_FOCUS to "noch nicht implementiert, nur Vorschau",
        Control.PRO_ISO to "noch nicht implementiert, nur Vorschau",
        Control.PRO_SHUTTER to "noch nicht implementiert, nur Vorschau",
        Control.PRO_NIGHT to "Nacht-Reiter im Regler-Blatt; den Modus schaltet der Befehl modus",
        Control.NIGHT_SETTING to "Auswahl im Nacht-Blatt (Astro auch per modus astro); die Stufe schaltet den Modus bzw. Lichtwunsch",
        Control.SPEED_PILL to "öffnet nur das Blatt mit SPEED_SETTING",
        Control.PRO_SPEED to "Kachel im Regler-Blatt; die Stufe wählt der Befehl staerke",
        Control.MIC_HINT to "nur ein Hinweis; sein Tipp öffnet die Rechte-Abfrage, Agenten geben das Recht per pm grant",
        Control.SETTINGS to "öffnet nur das Blatt; seine Zeilen haben eigene Befehle, die kein Öffnen brauchen",
        Control.BUBBLE_SIZE to "Blase: Aussehen, das prüft ein Screenshot besser als ein Befehl",
        Control.BUBBLE_LOOK to "Blase: Aussehen, das prüft ein Screenshot besser als ein Befehl",
        Control.BUBBLE_LOOKS to "Blase: Aussehen, das prüft ein Screenshot besser als ein Befehl",
        Control.BUBBLE_BORDER to "Blase: Aussehen, das prüft ein Screenshot besser als ein Befehl",
    )

    @Test
    fun galleryToolsWithoutACommandHaveAReason() {
        val withoutCommand = mapOf(
            GalleryTool.PREVIOUS_FRAME to "noch nicht, der Kamera-Agent kann keine Aufnahme in der Galerie auswählen",
            GalleryTool.NEXT_FRAME to "noch nicht, der Kamera-Agent kann keine Aufnahme in der Galerie auswählen",
            GalleryTool.SLO_RANGE to "noch nicht, der Kamera-Agent kann keine Aufnahme in der Galerie auswählen",
            GalleryTool.SLO_SHARE_ORIGINAL to "noch nicht, der Kamera-Agent kann keine Aufnahme in der Galerie auswählen",
        )
        assertEquals(GalleryTool.entries.toSet(), withoutCommand.keys)
    }

    @Test
    fun editorToolsWithoutACommandHaveAReason() {
        val withoutCommand = mapOf(
            VideoTool.EDITOR_STABILIZE to "noch nicht, der Kamera-Agent kann im Editor kein Stück auswählen",
            VideoTool.EDITOR_SPEED_RANGE to "noch nicht, der Kamera-Agent kann im Editor kein Stück auswählen",
        )
        assertEquals(VideoTool.entries.toSet(), withoutCommand.keys)
    }

    @Test
    fun everyControlHasACommandOrAReasonWhyNot() {
        val missing = Control.entries.filter { it !in covered && it !in withoutCommand }
        assertEquals(
            "Neues Bedienelement ohne Agenten-Befehl: in AgentControl einen Befehl bauen oder hier unter withoutCommand mit Grund eintragen " +
                "(docs/agent-steuerung.md)",
            emptyList<Control>(),
            missing,
        )
        assertEquals("both at once", emptySet<Control>(), covered.keys intersect withoutCommand.keys)
    }

    @Test
    fun theCoveredCommandsExist() {
        covered.forEach { (control, command) -> assertTrue("$control: $command", command in AgentControl.COMMANDS) }
    }
}
