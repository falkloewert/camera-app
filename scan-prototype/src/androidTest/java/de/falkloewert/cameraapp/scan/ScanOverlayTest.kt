package de.falkloewert.cameraapp.scan

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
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

    @Test fun everyPhotoFlashesOnceAlsoWhenItReplacesAnother() {
        val guide = mutableStateOf(Guide(0, null, 150, shots = 150))
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { CameraAppTheme { Box(Modifier.fillMaxSize().background(Color.Black)) { ScanOverlay(guide.value) { } } } }
        }
        compose.waitForIdle()
        fun picture() = compose.onRoot().captureToImage().asAndroidBitmap()
        fun edge(picture: Bitmap) = picture.getPixel(picture.width / 100, picture.height / 2) and 255
        assertEquals(0, edge(picture()))
        compose.mainClock.autoAdvance = false
        // The number stays at 150, the photo still counts.
        compose.runOnUiThread { guide.value = guide.value.copy(shots = 151) }
        compose.mainClock.advanceTimeBy(80)
        val bright = picture()
        if (InstrumentationRegistry.getArguments().getString("picture") == "true") {
            File(compose.activity.filesDir, "flash.png").outputStream().use { bright.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertTrue("${edge(bright)}", edge(bright) > 180)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(0, edge(picture()))
    }
}
