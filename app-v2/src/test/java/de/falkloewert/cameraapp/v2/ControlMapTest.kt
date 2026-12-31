package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraStateReducer
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private const val START = "<!-- control-map:start -->"
private const val END = "<!-- control-map:end -->"

class ControlMapTest {

    @Test
    fun everyModeHasExactlyOneEntry() {
        assertEquals(ScreenMode.entries.toList(), ControlMap.entries.map { it.mode }.sortedBy { it.ordinal })
    }

    @Test
    fun theModeBarKeepsFalksOrder() {
        assertEquals(
            listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO, ScreenMode.PANORAMA, ScreenMode.SPHERE, ScreenMode.SWEEP, ScreenMode.SCAN),
            ControlMap.modes(CaptureWorld.PHOTO),
        )
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE), ControlMap.modes(CaptureWorld.VIDEO))
        // The mode bar holds the capture modes only; dual is the rail's switch (#125).
        assertTrue(ScreenMode.entries.filter { it.dual }.none { it in ControlMap.modes(ControlMap.world(it)) })
        for (mode in ScreenMode.entries) {
            assertEquals("$mode", ControlMap.world(ScreenMode.of(mode.capture, dual = false)), ControlMap.world(mode))
        }
    }

    @Test
    fun theMapMatchesWhatTheCameraSessionsCanDo() {
        // A tick where the session cannot deliver would make the map lie: the screen would show nothing.
        // The dual camera binds no manual white balance (see CameraXEngine.bindDual).
        val camera = FakeCameraEngine.DEFAULT_CAPABILITIES.forFacing(LensFacing.BACK)
        for (mode in ScreenMode.entries) {
            assertEquals(
                "warmth in $mode",
                mode != ScreenMode.SCAN && !mode.guided && !mode.dual && CameraStateReducer.warmthSupported(mode.capture, nightSession = mode.night || mode.astro, camera = camera),
                ControlMap.allows(mode, Control.WARMTH),
            )
        }
        fun modesWith(control: Control) = ControlMap.entries.filter { control in it.controls }.map { it.mode }
        val all = ControlMap.entries.map { it.mode }
        // Night is photo processing a dual snapshot does not have (night video was dropped, #126). Light is everywhere: flash,
        // torch, or the screen as ring light (front lens and dual bubble, #123). The strengths belong to their mode.
        // Night mode runs night anyway and never flashes (#142).
        val standard = all.filterNot { it.guided || it == ScreenMode.SCAN }
        assertEquals(listOf(ScreenMode.SCAN), modesWith(Control.SCAN_COMPUTER))
        assertEquals(listOf(ScreenMode.SCAN), modesWith(Control.SCAN_COVERAGE))
        val guided = listOf(ScreenMode.PANORAMA, ScreenMode.SPHERE, ScreenMode.SWEEP)
        assertEquals(listOf(ScreenMode.PANORAMA, ScreenMode.SPHERE), modesWith(Control.GUIDE))
        assertEquals(all - ScreenMode.SCAN - ScreenMode.SWEEP, modesWith(Control.LEVEL))
        assertEquals(guided, modesWith(Control.PANO_CANCEL))
        assertEquals(listOf(ScreenMode.PANORAMA, ScreenMode.SPHERE), modesWith(Control.PANO_LENS))
        // One entry of the bar (#335): all kinds show which one runs and offer the others.
        assertEquals(guided, modesWith(Control.PANO_PILL))
        assertEquals(guided, modesWith(Control.PANO_KIND))
        assertEquals(standard, modesWith(Control.ZOOM))
        assertEquals(all - ScreenMode.SPHERE - ScreenMode.SWEEP - ScreenMode.SCAN, modesWith(Control.LENS_SWITCH))
        for (mode in guided) assertEquals(setOf(Control.LIGHT, Control.DUAL), ControlMap.entry(mode).locked)
        val nightAlways = standard - ScreenMode.NIGHT - ScreenMode.ASTRO
        assertEquals(listOf(ScreenMode.PHOTO), modesWith(Control.NIGHT))
        // The pill shows what night does: auto night in photo, night mode always (#142).
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), modesWith(Control.NIGHT_PILL))
        // The night tile and its Aus/Auto/Max/Astro choice live in the photo and night sheets (#218).
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), modesWith(Control.PRO_NIGHT))
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), modesWith(Control.NIGHT_SETTING))
        // The night sheet keeps brightness, reset and ruler; warm/cold is grey there with its own reason.
        for (control in listOf(Control.PRO_BRIGHTNESS, Control.PRO_RESET, Control.PRO_RULER)) {
            assertEquals("$control", listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO), modesWith(control))
        }
        assertEquals(setOf(Control.PRO_WARMTH), ControlMap.entry(ScreenMode.NIGHT).unavailable)
        assertEquals(setOf(Control.PRO_WARMTH), ControlMap.entry(ScreenMode.ASTRO).unavailable)
        assertEquals(nightAlways, modesWith(Control.LIGHT))
        // The strength pill, its tile and its choices belong together (#265); brightness has no tile there.
        for (control in listOf(Control.SPEED_PILL, Control.PRO_SPEED, Control.SPEED_SETTING)) {
            assertEquals("$control", listOf(ScreenMode.SLOW_MOTION, ScreenMode.TIME_LAPSE), modesWith(control))
        }
        // How long: only a time lapse ends by itself (#219).
        for (control in listOf(Control.PRO_RECORD_TIME, Control.PRO_CLIP_LENGTH, Control.LENGTH_SETTING)) {
            assertEquals("$control", listOf(ScreenMode.TIME_LAPSE), modesWith(control))
        }
        // High-speed and time-lapse clips carry no sound.
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO), modesWith(Control.MIC_HINT))
        // Every standard capture can go into a Filmchen, the engine's capture folder applies to photos and recordings alike.
        assertEquals(standard, modesWith(Control.FILMCHEN))
        // The high-speed session does not pause (CameraStateReducer: PauseRecording).
        assertEquals(listOf(ScreenMode.SCAN, ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO, ScreenMode.TIME_LAPSE), modesWith(Control.PAUSE))
        // The frame belongs to the photo world; slow motion and the dual camera record their own quality.
        assertEquals(listOf(ScreenMode.ASTRO, ScreenMode.NIGHT, ScreenMode.PHOTO, ScreenMode.DUAL_PHOTO), modesWith(Control.PHOTO_ASPECT))
        // The self-timer is in every mode, one value for photo and video (#180); astro has its own countdown (#224).
        assertEquals(standard - ScreenMode.ASTRO, modesWith(Control.TIMER))
        // The rail is the same in photo and video (#125): dual and the grid everywhere, but no dual in night mode.
        assertEquals(nightAlways, modesWith(Control.DUAL))
        assertEquals(standard, modesWith(Control.GRID))
        // The „?“ holds general things (#138), the same in every mode.
        assertEquals(all - guided.toSet(), modesWith(Control.HELP))
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.TIME_LAPSE), modesWith(Control.VIDEO_QUALITY))
        // Handle and arrows sit on the selfie bubble, which only the dual camera has.
        for (control in listOf(Control.BUBBLE_SIZE, Control.BUBBLE_LOOK)) {
            assertEquals("$control", listOf(ScreenMode.DUAL_PHOTO, ScreenMode.DUAL_VIDEO), modesWith(control))
        }
        // Every mode with a row can open the sheet; slow motion has none.
        assertEquals(all - guided.toSet() - ScreenMode.SLOW_MOTION, modesWith(Control.SETTINGS))
        // While recording (#195): the photo and the lens switch in the rail only where the reducer takes them.
        val caps = FakeCameraEngine.DEFAULT_CAPABILITIES
        for (mode in ScreenMode.entries.filter { ControlMap.world(it) == CaptureWorld.VIDEO }) {
            val filming = CameraUiState(binding = BindingStatus.BOUND, mode = mode.capture, dual = mode.dual, isRecording = true, boundVideoPhoto = true)
            assertEquals("photo in $mode", CameraStateReducer.reduce(filming, CameraAction.CapturePhoto, caps).accepted, ControlMap.allows(mode, Control.VIDEO_PHOTO))
            assertEquals(
                "lens switch in $mode",
                CameraStateReducer.reduce(filming, CameraAction.SelectLens(LensFacing.FRONT), caps).accepted,
                ControlMap.allows(mode, Control.RECORDING_LENS_SWITCH),
            )
        }
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO), modesWith(Control.VIDEO_PHOTO))
        assertEquals(listOf(ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO), modesWith(Control.RECORDING_LENS_SWITCH))
    }

    @Test
    fun aLockedButtonIsOneTheModeWithoutDualOrNightOffers() {
        // Grey says „here, but not now“ (#160): only for rail buttons plain photo or video has.
        for (entry in ControlMap.entries) {
            val plain = ScreenMode.of(entry.mode.capture, dual = false)
            entry.locked.forEach { assertTrue("$it in ${entry.mode}", ControlMap.allows(plain, it) && !ControlMap.allows(entry.mode, it)) }
        }
        assertEquals(setOf(Control.NIGHT), ControlMap.entry(ScreenMode.DUAL_PHOTO).locked)
        assertEquals(setOf(Control.LIGHT, Control.DUAL), ControlMap.entry(ScreenMode.NIGHT).locked)
        assertEquals(setOf(Control.LIGHT, Control.DUAL), ControlMap.entry(ScreenMode.ASTRO).locked)
        assertTrue(ControlMap.entries.filter { it.world == CaptureWorld.VIDEO }.all { it.locked.isEmpty() })
    }

    @Test
    fun designSystemCarriesTheSameTable() {
        // Unit tests run in the module directory.
        val doc = File("../docs/DESIGN-SYSTEM.md").readText().replace("\r\n", "\n")
        assertTrue("table markers missing in DESIGN-SYSTEM.md", START in doc && END in doc)
        val table = doc.substringAfter("$START\n").substringBefore(END)
        assertEquals(
            "docs/DESIGN-SYSTEM.md §6.5a differs from ControlMap; copy ControlMap.markdownTable() there",
            ControlMap.markdownTable(),
            table,
        )
    }

    @Test
    fun aLockedControlNamesTheModeThatRulesItOut() {
        assertEquals(R.string.rail_locked_astro_mode, lockReason(ScreenMode.ASTRO))
        assertEquals(R.string.rail_locked_night_mode, lockReason(ScreenMode.NIGHT))
        assertEquals(R.string.rail_locked_dual, lockReason(ScreenMode.DUAL_PHOTO))
        assertEquals(R.string.rail_locked_guided, lockReason(ScreenMode.PANORAMA))
        assertEquals(R.string.pro_astro_unavailable, unavailableReason(ScreenMode.ASTRO))
        assertEquals(R.string.pro_night_unavailable, unavailableReason(ScreenMode.NIGHT))
        // Auto night running in photo: white balance is grey because of night.
        assertEquals(R.string.pro_night_unavailable, unavailableReason(ScreenMode.PHOTO))
    }
}
