package de.falkloewert.cameraapp.core.camera

import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import kotlinx.coroutines.flow.StateFlow

/**
 * Camera contract of ARCHITECTURE section 3.1: features observe immutable state and send typed actions.
 * Call [dispatch] on the main thread.
 *
 * TODO(later issue): `sensorTelemetry: StateFlow<LevelerState>` (gyro/level), plus extensions,
 * Ultra HDR capture, concurrent camera and manual Pro values.
 */
interface CameraEngine {
    val capabilities: StateFlow<CameraCapabilities>
    val state: StateFlow<CameraUiState>
    fun dispatch(action: CameraAction)
}
