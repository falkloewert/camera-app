package de.falkloewert.cameraapp.v2.agent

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
        Control.PAUSE to "pause",
        Control.LIGHT to "licht",
        Control.NIGHT to "nachtautomatik",
        Control.DUAL to "dual",
        Control.TIMER to "timer",
        Control.GRID to "raster",
    )

    /** Not yet, with why (order of #191: settings, bubble, Filmchen and the sliders later). */
    private val notYet = mapOf(
        Control.SLOW_MOTION_RATE to "Zeitlupen-Stärke: später",
        Control.TIME_LAPSE_FACTOR to "Zeitraffer-Stärke: später",
        Control.MIC_HINT to "nur ein Hinweis; sein Tipp öffnet die Rechte-Abfrage, Agenten geben das Recht per pm grant",
        Control.BRIGHTNESS to "Schieber am Fokus-Ring: später",
        Control.WARMTH to "Schieber am Fokus-Ring: später",
        Control.ADJUSTMENTS to "setzt Helligkeit und Warm zurück, kommt mit ihnen",
        Control.SETTINGS to "öffnet nur das Blatt; seine Zeilen kommen einzeln",
        Control.FILMCHEN to "eigene Karte mit Liste und Editor: später",
        Control.PHOTO_ASPECT to "Einstellungen: später",
        Control.VIDEO_QUALITY to "Einstellungen: später",
        Control.BUBBLE_SIZE to "Blase: später",
        Control.BUBBLE_LOOK to "Blase: später",
        Control.BUBBLE_LOOKS to "Blase: später",
        Control.BUBBLE_BORDER to "Blase: später",
    )

    @Test
    fun everyControlHasACommandOrAReasonWhyNotYet() {
        val missing = Control.entries.filter { it !in covered && it !in notYet }
        assertEquals(
            "Neues Bedienelement ohne Agenten-Befehl: in AgentControl einen Befehl bauen oder hier unter notYet mit Grund eintragen " +
                "(docs/agent-steuerung.md)",
            emptyList<Control>(),
            missing,
        )
        assertEquals("both at once", emptySet<Control>(), covered.keys intersect notYet.keys)
    }

    @Test
    fun theCoveredCommandsExist() {
        covered.forEach { (control, command) -> assertTrue("$control: $command", command in AgentControl.COMMANDS) }
    }
}
