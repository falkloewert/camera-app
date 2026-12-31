package de.falkloewert.cameraapp.v2.sweep

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Size
import kotlin.math.abs

/** Whether this phone can take a sweep, discovered at runtime instead of assuming the Pixel's camera sizes. */
internal object SweepCapability {
    fun setup(context: Context): SweepSetup? {
        val sensors = context.getSystemService(SensorManager::class.java) ?: return null
        if (sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) == null &&
            sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) == null
        ) return null
        val manager = context.getSystemService(CameraManager::class.java) ?: return null
        val id = manager.cameraIdList.firstOrNull { key ->
            manager.getCameraCharacteristics(key).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return null
        val info = manager.getCameraCharacteristics(id)
        val capabilities = info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in capabilities) return null
        if (info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) != CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) return null
        val map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        fun quick(format: Int, maxWidth: Int?) = map.getOutputSizes(format).orEmpty()
            .filter { abs(3 * it.width - 4 * it.height) <= 48 && (maxWidth == null || it.width <= maxWidth) }
            .filter { map.getOutputMinFrameDuration(format, it) <= 35_000_000L }
            .maxByOrNull { it.width * it.height }
        val jpeg = quick(ImageFormat.JPEG, null) ?: return null
        val live = quick(ImageFormat.YUV_420_888, 1024) ?: return null
        return SweepSetup(
            size = Size(jpeg.width, jpeg.height),
            liveWidth = live.width,
            liveSize = Size(live.width, live.height),
        )
    }

    fun available(context: Context): Boolean = setup(context) != null
}
