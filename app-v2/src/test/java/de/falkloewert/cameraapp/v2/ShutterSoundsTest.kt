package de.falkloewert.cameraapp.v2

import android.media.MediaActionSound
import de.falkloewert.cameraapp.core.camera.ShutterTrigger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShutterSoundsTest {

    private class FakeSoundPlayer : ShutterSoundPlayer {
        val loaded = mutableListOf<Int>()
        val played = mutableListOf<Int>()
        var released = false

        override fun load(soundName: Int) {
            check(!released) { "load called after release" }
            loaded += soundName
        }

        override fun play(soundName: Int) {
            check(!released) { "play called after release" }
            played += soundName
        }

        override fun release() {
            released = true
        }
    }

    @Test
    fun abandonedCompositionNeverCreatesAPlayerEvenAfterDispatcherRuns() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var created = false
        ShutterSounds(io = dispatcher, createPlayer = {
            created = true
            FakeSoundPlayer()
        })

        testScheduler.advanceUntilIdle()
        assertFalse(created)
    }

    @Test
    fun explicitPreloadRunsOnceOnBackgroundDispatcher() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val player = FakeSoundPlayer()
        val sounds = ShutterSounds(io = dispatcher, createPlayer = { player })

        sounds.preload()
        sounds.preload()
        assertTrue(player.loaded.isEmpty())

        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(
                MediaActionSound.SHUTTER_CLICK,
                MediaActionSound.START_VIDEO_RECORDING,
                MediaActionSound.STOP_VIDEO_RECORDING,
            ),
            player.loaded,
        )
        assertFalse(player.released)

        sounds.release()
        testScheduler.advanceUntilIdle()
        assertTrue(player.released)
    }

    @Test
    fun playMapsAllTriggersAndIgnoresCallsAfterRelease() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val player = FakeSoundPlayer()
        val sounds = ShutterSounds(io = dispatcher, createPlayer = { player })

        sounds.preload()
        sounds.play(ShutterTrigger.PHOTO)
        sounds.play(ShutterTrigger.VIDEO_PHOTO)
        sounds.play(ShutterTrigger.RECORDING_START)
        sounds.play(ShutterTrigger.RECORDING_STOP)
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(
                MediaActionSound.SHUTTER_CLICK,
                MediaActionSound.SHUTTER_CLICK,
                MediaActionSound.START_VIDEO_RECORDING,
                MediaActionSound.STOP_VIDEO_RECORDING,
            ),
            player.played,
        )

        sounds.release()
        sounds.play(ShutterTrigger.PHOTO)
        testScheduler.advanceUntilIdle()

        assertTrue(player.released)
        assertEquals(4, player.played.size)
    }

    @Test
    fun releaseBeforePreloadSkipsLoadingAndNeverTouchesReleasedPlayer() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var created = false
        val player = FakeSoundPlayer()
        val sounds = ShutterSounds(io = dispatcher, createPlayer = {
            created = true
            player
        })

        sounds.preload()
        sounds.release()
        testScheduler.advanceUntilIdle()

        assertFalse(created)
        assertTrue(player.loaded.isEmpty())
        assertFalse(player.released)
    }
}
