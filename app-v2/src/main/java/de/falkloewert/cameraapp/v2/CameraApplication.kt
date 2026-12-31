package de.falkloewert.cameraapp.v2

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.camera.core.CameraXConfig
import de.falkloewert.cameraapp.core.camera.CameraXBootstrap

/**
 * Application entry point that supplies the CameraX configuration (reduced log spam) and
 * pre-warms CameraX initialization as early as possible during cold start.
 */
class CameraApplication : Application(), CameraXConfig.Provider {

    override fun onCreate() {
        super.onCreate()
        // The scan transfer runs in its own process and has no camera.
        if (getProcessName() == packageName) CameraXBootstrap.prewarm(this)
    }

    override fun getCameraXConfig(): CameraXConfig {
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return CameraXBootstrap.createConfig(debuggable)
    }
}
