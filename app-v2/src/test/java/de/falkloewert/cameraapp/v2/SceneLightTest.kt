package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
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
}
