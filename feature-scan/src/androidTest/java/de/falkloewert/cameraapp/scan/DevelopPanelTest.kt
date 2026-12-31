package de.falkloewert.cameraapp.scan

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DevelopPanelTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val pc = PairedComputer("PC", listOf("10.0.0.2"), 7420, "c".repeat(64), "token")
    private val scan = SavedScan("20261230-140000-001", photos = 300)
    private val chosen = mutableListOf<Preset>()

    private fun show(scan: SavedScan, computer: ReachableComputer?) {
        chosen.clear()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CameraAppTheme {
                    Surface(color = Color.Black, contentColor = Color.White) {
                        Column { DevelopPanel(scan, null, pc, computer, {}) { preset, _ -> chosen += preset } }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun picture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("picture") != "true") return
        File(compose.activity.filesDir, name).outputStream().use {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun computerOffersThreeQualities() {
        show(scan, ReachableComputer(pc, "10.0.0.2", false, null, true))
        compose.onNodeWithText("Develop").performClick()
        listOf("Light", "Medium", "Maximum").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        picture("quality.png")
        compose.onNodeWithText("Maximum").performClick()
        compose.runOnIdle { assertEquals(listOf(Preset.MAXIMUM), chosen) }
        compose.onNodeWithText("Quality").assertDoesNotExist()
    }

    @Test fun finishedRoomCanBeDevelopedAgainOnTheComputerOnly() {
        val done = scan.copy(model = Uri.EMPTY)
        show(done, ReachableComputer(pc, "10.0.0.2", false, null, true))
        compose.onNodeWithText("Develop again").performClick()
        compose.onNodeWithText("replaces this one", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Medium").performClick()
        compose.runOnIdle { assertEquals(listOf(Preset.MEDIUM), chosen) }
        show(done, null)
        compose.onNodeWithText("Develop again").assertDoesNotExist()
    }

    @Test fun noQuestionWhenThereIsNothingToChoose() {
        // The connection broke while this scan was developing there.
        show(scan, ReachableComputer(pc, "10.0.0.2", true, scan.stamp, true))
        compose.onNodeWithText("Develop").performClick()
        compose.runOnIdle { assertEquals(1, chosen.size) }
        // An older version of the program.
        show(scan, ReachableComputer(pc, "10.0.0.2", false, null, false))
        compose.onNodeWithText("Develop").performClick()
        compose.runOnIdle { assertEquals(listOf(Preset.FULL), chosen) }
    }

    @Test fun qualityOnTheComputerIsOfferedAsDownload() {
        compose.setContent { CameraAppTheme { QualityDialog(true, emptyMap(), setOf(Preset.MEDIUM), false, {}) { chosen += it } } }
        compose.onAllNodesWithText("Download").assertCountEquals(1)
        compose.onNodeWithText("Medium").performClick()
        compose.runOnIdle { assertEquals(listOf(Preset.MEDIUM), chosen) }
    }
}
