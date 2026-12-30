package de.falkloewert.cameraapp.scan

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ScanOverlayTest {
    @get:Rule val compose = createAndroidComposeRule<ScanActivity>()

    @Test fun roomGuideKeepsCoverageHintCountAndStopVisible() {
        val survey = Survey()
        survey.aim(Point(0f, 0f, 0f), Point(0f, 0f, -1f))
        survey.confirmDirection()
        survey.aim(Point(.8f, 0f, 0f), Point(.5f, 0f, -.866f))
        val wall = List(48) { RoomMap.Mark(Point(it * .1f - 2f, 0f, -2f)) }
        val guide = Guide(R.string.offset, survey.snapshot(wall), 12, shots = 1)
        var stopped = false
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { CameraAppTheme { ScanOverlay(guide) { stopped = true } } }
        }
        compose.onNodeWithContentDescription("Room map · Directions with photos 0 · Enough views 0").assertIsDisplayed()
        compose.onNodeWithText("Photos 12").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.offset)).assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop room scan").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }
}
