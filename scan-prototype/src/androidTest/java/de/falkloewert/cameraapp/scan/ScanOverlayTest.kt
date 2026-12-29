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
        val wall = List(48) { RoomMap.Mark(Point(it * .1f - 2f, 0f, -2f), 1f) }
        val guide = Guide(wall.size, R.string.offset, survey.snapshot(wall))
        var stopped = false
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { CameraAppTheme { ScanOverlay(guide) { stopped = true } } }
        }
        compose.onNodeWithContentDescription("Room map · Directions viewed 2 · With confirmed points 1").assertIsDisplayed()
        compose.onNodeWithText("48 points").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.offset)).assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop room scan").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }
}
