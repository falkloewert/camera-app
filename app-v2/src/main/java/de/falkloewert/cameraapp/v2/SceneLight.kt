package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.withIndex

/**
 * Dark below this ambient light in lux, bright above [BRIGHT_ABOVE_LUX]; in between the scene keeps what it was,
 * so a lamp at the edge does not switch night on and off. Measured on the Pixel's rear sensor (2026-12-12, refined
 * 2026-12-21): covered 0.2, dim room 1, cozy evening room 8 to 12, lit room 40, close to a lamp 400 to 1700;
 * 3/8 lux keeps a >2.5x hysteresis band against edge flicker while evening indoor light exits night right away.
 */
internal const val DARK_BELOW_LUX = 3f
internal const val BRIGHT_ABOVE_LUX = 8f

/** A change from dark to bright or back counts once it lasted this long (700 ms still rejects short flickers). */
internal const val SCENE_SETTLE_MS = 700L

/** After a change the scene holds this long (800 ms), so a brighter night preview cannot switch straight back. */
internal const val SCENE_HOLD_MS = 800L

/**
 * Ambient light readings in lux to dark (true) or bright: with hysteresis (3..8 lux), a change has to settle for
 * [SCENE_SETTLE_MS] (700 ms) and then holds for [SCENE_HOLD_MS] (800 ms). The first reading counts at once, so a start
 * in the dark binds night without a detour; a first reading between the thresholds counts as bright.
 * The readings come from the side the lens looks to, see [lightSensorFor]. Calibrate the thresholds with the
 * values the app logs (tag `SceneLight`).
 */
@OptIn(FlowPreview::class)
internal fun Flow<Float>.sceneDark(): Flow<Boolean> =
    scan(null as Boolean?) { dark, lux ->
        when {
            lux < DARK_BELOW_LUX -> true
            lux > BRIGHT_ABOVE_LUX -> false
            else -> dark ?: false
        }
    }
        .filterNotNull()
        // Before the debounce: a noisy sensor keeps sending readings, but the dark/bright value stands still.
        .distinctUntilChanged()
        .withIndex()
        .debounce { if (it.index == 0) 0L else SCENE_SETTLE_MS }
        .map { it.value }
        // A flicker ends where it began; that is no change and must not start a hold.
        .distinctUntilChanged()
        .conflate()
        .transform {
            emit(it)
            delay(SCENE_HOLD_MS)
        }

/** The Pixel's vendor light sensor on the back, next to the cameras (`VD6282 Rear Light Sensor`, no permission). */
internal const val REAR_LIGHT_SENSOR = "com.google.sensor.rear_light"

/**
 * The light sensor for auto night with [lens]: measured where the photo is taken (#142, like Google Camera). The back
 * camera takes the rear sensor from [sensors] ([type] gives a sensor's string type); null means the standard light
 * sensor, which sits at the front, so it fits the front camera and is the fallback for the back one.
 * ponytail: phones without a rear sensor still judge the back camera by the front; the general way is the back
 * camera's own exposure (only outside the night session), build it when the app runs on another phone.
 */
internal fun <S> lightSensorFor(lens: LensFacing, sensors: List<S>, type: (S) -> String?): S? =
    if (lens == LensFacing.BACK) sensors.firstOrNull { type(it) == REAR_LIGHT_SENSOR } else null
