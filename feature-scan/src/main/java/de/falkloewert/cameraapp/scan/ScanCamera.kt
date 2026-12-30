package de.falkloewert.cameraapp.scan

import android.content.Context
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
