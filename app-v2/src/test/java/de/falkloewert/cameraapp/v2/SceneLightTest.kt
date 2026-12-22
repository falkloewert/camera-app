package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SceneLightTest {

    private val pixel = listOf("android.sensor.light", REAR_LIGHT_SENSOR, "android.sensor.gyroscope")

    @Test
    fun autoNightMeasuresOnTheSideTheLensLooksTo() {
        assertEquals(REAR_LIGHT_SENSOR, lightSensorFor(LensFacing.BACK, pixel) { it })
        // The front camera and a phone without a rear sensor take the standard sensor at the front.
        assertNull(lightSensorFor(LensFacing.FRONT, pixel) { it })
        assertNull(lightSensorFor(LensFacing.BACK, listOf("android.sensor.light")) { it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hysteresisBandKeepsThreeToEightLuxAndExitsAboveEight() = runTest {
        val readings = MutableSharedFlow<Float>(extraBufferCapacity = 16)
        val states = mutableListOf<Boolean>()
        val job = backgroundScope.launch { readings.sceneDark().collect { states += it } }
        runCurrent()

        readings.tryEmit(1f)
        runCurrent()
        assertEquals(listOf(true), states)

        // Values on and inside the 3..8 lux band keep night active.
        advanceTimeBy(SCENE_HOLD_MS)
        readings.tryEmit(3f)
        readings.tryEmit(5f)
        readings.tryEmit(8f)
        advanceTimeBy(SCENE_SETTLE_MS + 500L)
        assertEquals(listOf(true), states)

        // Just above 8 lux (typical evening indoor room) exits night after the settle time.
        readings.tryEmit(8.5f)
        advanceTimeBy(SCENE_SETTLE_MS - 1L)
        assertEquals(listOf(true), states)
        advanceTimeBy(2L)
        assertEquals(listOf(true, false), states)

        job.cancel()
    }
}
