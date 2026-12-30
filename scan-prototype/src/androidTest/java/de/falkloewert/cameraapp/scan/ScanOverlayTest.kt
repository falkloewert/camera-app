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
        val guide = Guide(R.string.offset, survey.snapshot(wall), 12)
        var stopped = false
        var paused = false
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { CameraAppTheme { ScanOverlay(guide, false, { paused = it }, { }) { stopped = true } } }
        }
        compose.onNodeWithContentDescription("Room map · Directions with photos 0 · Enough views 0").assertIsDisplayed()
        compose.onNodeWithText("Photos 12").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.offset)).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause photos and show the room").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(paused) }
        compose.onNodeWithContentDescription("Stop room scan").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }

    private fun show(guide: () -> Guide, paused: Boolean = false, turn: (Float) -> Unit = { }) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CameraAppTheme { Box(Modifier.fillMaxSize().background(Color.Black)) { ScanOverlay(guide(), paused, { }, turn) { } } }
            }
        }
        compose.waitForIdle()
    }

    private fun picture(name: String): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap().also {
        if (InstrumentationRegistry.getArguments().getString("picture") == "true") {
            File(compose.activity.filesDir, name).outputStream().use { out -> it.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
    }

    private fun edge(picture: Bitmap) = picture.getPixel(picture.width / 100, picture.height / 2) and 255

    @Test fun everyAddedPhotoFlashesOnce() {
        val guide = mutableStateOf(Guide(0, null, 10))
        show({ guide.value })
        assertEquals(0, edge(picture("calm.png")))
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { guide.value = guide.value.copy(views = 11) }
        compose.mainClock.advanceTimeBy(80)
        val bright = edge(picture("flash.png"))
        assertTrue("$bright", bright > 180)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(0, edge(picture("calm.png")))
    }

    @Test fun fullScanSaysSoAndStopsFlashing() {
        val guide = mutableStateOf(Guide(R.string.photo_limit, null, MAX_CAPTURE_FRAMES))
        show({ guide.value })
        compose.onNodeWithText("Photos 300 · Full").assertIsDisplayed()
        compose.onNodeWithText("All 300 photos taken · Stop to save the room").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        // What a silent swap publishes: the same number.
        compose.runOnUiThread { guide.value = guide.value.copy(plan = null) }
        compose.mainClock.advanceTimeBy(80)
        assertEquals(0, edge(picture("full.png")))
    }

    @Test fun pausedScanTurnsWithTheFingerAndOffersToContinue() {
        var turned = 0f
        show({ Guide(R.string.paused, null, 40) }, paused = true) { turned += it }
        compose.onNodeWithContentDescription("Continue taking photos").assertIsDisplayed()
        compose.onNodeWithText("Paused · Yellow and empty areas need photos · Drag to turn").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipe(center, centerRight, 200) }
        compose.runOnIdle { assertTrue("$turned", turned < -.5f) }
        picture("paused.png")
    }
}
