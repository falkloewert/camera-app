package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** One preview frame. Missing keys stay absent, including automatic modes on fixed-focus lenses. */
data class PreviewReading(
    val focalLengthMm: Float? = null,
    val aperture: Float? = null,
    val autofocus: Boolean = false,
    val focusDiopters: Float? = null,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val autoExposure: Boolean = false,
)

/**
 * Camera contract of ARCHITECTURE section 3.1: features observe immutable state and send typed actions.
 * Call [dispatch] on the main thread.
 *
 * TODO(later issue): `sensorTelemetry: StateFlow<LevelerState>` (gyro/level) and manual Pro values.
 */
interface CameraEngine {
    val capabilities: StateFlow<CameraCapabilities>
    val state: StateFlow<CameraUiState>
    val previewReading: Flow<PreviewReading?> get() = flowOf(null)
    fun dispatch(action: CameraAction)
}
