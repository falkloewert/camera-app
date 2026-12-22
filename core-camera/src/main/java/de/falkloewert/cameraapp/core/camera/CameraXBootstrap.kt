package de.falkloewert.cameraapp.core.camera

import android.content.Context
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import androidx.camera.lifecycle.ProcessCameraProvider

/**
 * Process-level CameraX setup: configures log verbosity and starts [ProcessCameraProvider]
 * initialization early during [android.app.Application.onCreate] so camera discovery overlaps with
 * Activity startup and the first Compose frame.
 */
object CameraXBootstrap {

    private const val TAG = "CameraXBootstrap"

    /**
     * Builds a Camera2-backed [CameraXConfig] with a raised minimum log level so CameraX does not
     * flood logcat on every capture request.
     */
    fun createConfig(debuggable: Boolean): CameraXConfig =
        CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
            .setMinimumLoggingLevel(if (debuggable) Log.WARN else Log.ERROR)
            .build()

    /**
     * Kicks off asynchronous [ProcessCameraProvider] initialization without blocking the caller.
     */
    fun prewarm(context: Context) {
        fun logFailure(error: Throwable) {
            Log.w(TAG, "CameraX prewarm failed", error)
        }
        runCatching {
            val future = ProcessCameraProvider.getInstance(context.applicationContext)
            future.addListener({ runCatching { future.get() }.onFailure(::logFailure) }, context.mainExecutor)
        }.onFailure(::logFailure)
    }
}
