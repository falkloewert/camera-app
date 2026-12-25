package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.ExposureRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Strength pill, speed tile and speed choices of slow motion and time lapse (#265). */
class SpeedPillTest {
    private val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
    private val slow = CameraUiState(binding = BindingStatus.BOUND, mode = CaptureMode.SLOW_MOTION)
    private val lapse = slow.copy(mode = CaptureMode.TIME_LAPSE)
    private fun screen(engine: CameraUiState, countdown: Int? = null) = buildScreenState(engine, caps, LocalState(countdown = countdown))

    @Test fun thePillShowsTheActiveStrengthAndOpensTheSheetWithoutTheReglerButton() {
        assertEquals(SpeedPillState(ScreenMode.SLOW_MOTION, 8, open = true), screen(slow).speedPill)
        assertEquals(SpeedPillState(ScreenMode.TIME_LAPSE, 30, open = true), screen(lapse.copy(timeLapseFactor = 30)).speedPill)
        for (engine in listOf(slow, lapse)) {
            assertTrue(screen(engine).proSheetAllowed)
            assertFalse("both buttons in one place", screen(engine).canOpenPro)
        }
        assertNull(screen(slow.copy(mode = CaptureMode.VIDEO)).speedPill)
        assertNull(screen(slow.copy(mode = CaptureMode.PHOTO)).speedPill)
    }

    @Test fun aRebindKeepsTheSheetButCountdownRecordingAndAMissingCameraDoNot() {
        for (engine in listOf(slow, lapse)) {
            val binding = screen(engine.copy(binding = BindingStatus.BINDING))
            assertTrue(binding.proSheetAllowed)
            assertEquals(true, binding.speedPill?.open)
            for (busy in listOf(screen(engine, countdown = 2), screen(engine.copy(isRecording = true)))) {
                assertNull(busy.speedPill)
                assertNull(busy.speedSettingOptions())
                assertFalse(busy.proSheetAllowed)
            }
            val gone = screen(engine.copy(binding = BindingStatus.UNAVAILABLE))
            assertFalse(gone.proSheetAllowed)
            assertFalse("a tap would open a locked sheet", gone.speedPill?.open == true)
        }
    }

    @Test fun choicesRunFromSlowestToFastestAndKeepTheActiveOne() {
        val slowMotion = checkNotNull(screen(slow).speedSettingOptions())
        assertEquals(listOf(SpeedOption(ScreenMode.SLOW_MOTION, 8, 240), SpeedOption(ScreenMode.SLOW_MOTION, 4, 120)), slowMotion.options)
        assertEquals(slowMotion.options.first(), slowMotion.selected)
        val timeLapse = checkNotNull(screen(lapse).speedSettingOptions())
        assertEquals(listOf(5, 10, 30, 120), timeLapse.options.map { it.factor })
        assertEquals(5, timeLapse.selected.factor)
        assertEquals("1/8×", speedChipLabel(ScreenMode.SLOW_MOTION, 8))
        assertEquals("120×", speedChipLabel(ScreenMode.TIME_LAPSE, 120))
    }

    @Test fun theActiveTileFollowsTheModeAndNeverFallsBackToNight() {
        // An agent can switch the mode while the sheet is open on brightness.
        assertEquals(Control.PRO_SPEED, resolveActiveProTile(Control.PRO_BRIGHTNESS, screen(slow)))
        assertEquals(Control.PRO_SPEED, resolveActiveProTile(Control.PRO_NIGHT, screen(lapse)))
        val photo = CameraUiState(binding = BindingStatus.BOUND, exposureRange = ExposureRange(-6, 3, 0.5f))
        assertEquals(Control.PRO_BRIGHTNESS, resolveActiveProTile(Control.PRO_SPEED, screen(photo)))
        assertEquals(Control.PRO_NIGHT, resolveActiveProTile(Control.PRO_NIGHT, screen(photo)))
        // The sliders have no values while the camera binds; the night choices must not flash up meanwhile.
        assertNull(resolveActiveProTile(Control.PRO_BRIGHTNESS, screen(photo.copy(binding = BindingStatus.BINDING))))
    }

    @Test fun cellsAreClampedForEveryNumberOfChoices() {
        assertEquals(0, choiceCellIndex(-5f, 48f, 2))
        assertEquals(1, choiceCellIndex(500f, 48f, 2))
        assertEquals(0, choiceCellIndex(100f, 48f, 0))
    }
}
