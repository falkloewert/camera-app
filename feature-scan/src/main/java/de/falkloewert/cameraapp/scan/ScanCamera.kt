package de.falkloewert.cameraapp.scan

import android.content.Context
import android.util.Log
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import androidx.camera.lifecycle.ProcessCameraProvider
import com.google.ar.core.Config
import com.google.ar.core.Session
import de.falkloewert.cameraapp.core.camera.awaitClosed
import kotlinx.coroutines.withTimeout

/** Only after leaving the preview. Never start ARCore on a timeout or a cancelled handover. */
internal suspend fun ProcessCameraProvider.awaitRelease(context: Context) {
    withTimeout(5_000) { awaitClosed(availableCameraInfos, context.mainExecutor) }
}

internal fun openScanCamera(context: Context): Session {
    val session = Session(context)
    try {
        check(session.isDepthModeSupported(Config.DepthMode.AUTOMATIC))
        selectHighResCameraConfig(session)
        session.configure(session.config.apply {
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            depthMode = Config.DepthMode.AUTOMATIC
            planeFindingMode = Config.PlaneFindingMode.DISABLED
        })
        session.resume()
        return session
    } catch (e: Exception) {
        session.close()
        throw e
    }
}

private fun selectHighResCameraConfig(active: Session) {
    val configs = active.getSupportedCameraConfigs(
        CameraConfigFilter(active).apply {
            facingDirection = CameraConfig.FacingDirection.BACK
            targetFps = java.util.EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30, CameraConfig.TargetFps.TARGET_FPS_60)
        },
    )
    val best = configs
        .filter { it.imageSize.width * it.imageSize.height <= 2_500_000 }
        .maxWithOrNull(compareBy<CameraConfig> { it.imageSize.width * it.imageSize.height }
            .thenBy { it.fpsRange.upper })
        ?: configs.minByOrNull { it.imageSize.width * it.imageSize.height }
    if (best != null) {
        val original = active.cameraConfig
        runCatching {
            active.cameraConfig = best
            if (!active.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) active.cameraConfig = original
        }
            .onFailure { Log.w("RoomScan", "Could not apply high-res camera config", it) }
    }
}
