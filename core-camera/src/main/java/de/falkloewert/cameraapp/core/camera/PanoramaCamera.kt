package de.falkloewert.cameraapp.core.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.lifecycle.LifecycleOwner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Exclusive 4:3 session while the standard preview is detached. No extensions, crop, mirror or MediaStore per frame. */
class PanoramaCamera private constructor(
    private val context: Context,
    private val provider: ProcessCameraProvider,
    private val preview: Preview,
    private val photo: ImageCapture,
) : AutoCloseable {
    private var camera: Camera? = null
    @Volatile private var result: TotalCaptureResult? = null

    /** The focus is not searching right now. */
    val sharp: Boolean
        get() = result?.get(CaptureResult.CONTROL_AF_STATE).let {
            it != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN && it != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
        }

    /** Focus distance as 1/m, null if the lens is fixed or its scale means nothing. */
    @get:OptIn(ExperimentalCamera2Interop::class)
    val diopters: Float?
        get() {
            val info = Camera2CameraInfo.from((camera ?: return null).cameraInfo)
            val scale = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
            val known = scale == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE ||
                scale == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED
            val moves = (info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f
            return if (known && moves) result?.get(CaptureResult.LENS_FOCUS_DISTANCE) else null
        }

    override fun close() = provider.unbind(preview, photo)

    /** Holds exposure and white balance as they are now, where the camera can. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun lockExposure(locked: Boolean) {
        val bound = camera ?: return
        val info = Camera2CameraInfo.from(bound.cameraInfo)
        val options = CaptureRequestOptions.Builder()
        if (info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
        }
        if (info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
        }
        Camera2CameraControl.from(bound.cameraControl).setCaptureRequestOptions(options.build())
    }

    /**
     * Returns as soon as the picture is exposed and the phone may move on. The file is complete with the result.
     * [onStarted] runs when the exposure begins.
     */
    suspend fun take(file: File, rotation: Int, onStarted: () -> Unit): Deferred<Unit> {
        photo.targetRotation = rotation
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = false }
        val output = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        val started = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        photo.takePicture(output, context.mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                if (!started.isCompleted) onStarted()
                started.complete(Unit)
            }
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                started.complete(Unit)
                saved.complete(Unit)
            }
            override fun onError(exception: ImageCaptureException) {
                started.completeExceptionally(exception)
                saved.completeExceptionally(exception)
            }
        })
        try {
            started.await()
        } catch (e: CancellationException) {
            started.cancel() // no late onStarted
            throw e
        }
        // Exposure time as in the preview, twice for a dimmer still, plus readout.
        val exposure = (result?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 33_000_000L) / 1_000_000
        withTimeoutOrNull((2 * exposure + 50).coerceAtMost(600)) { saved.join() }
        return saved
    }

    companion object {
        @OptIn(ExperimentalCamera2Interop::class)
        suspend fun open(
            context: Context,
            owner: LifecycleOwner,
            surface: Preview.SurfaceProvider,
            facing: LensFacing,
            zoom: Float,
        ): PanoramaCamera {
            val provider = ProcessCameraProvider.awaitInstance(context)
            val selector = if (facing == LensFacing.FRONT) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            // Give the old session (possibly a night extension) time to close before opening the new one.
            withTimeout(5_000) {
                while (provider.availableCameraInfos.any { it.cameraState.value?.type == CameraState.Type.CLOSING }) delay(50)
            }
            delay(300)
            val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            var session: PanoramaCamera? = null
            val builder = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
            Camera2Interop.Extender(builder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(from: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    session?.result = result
                }
            })
            val preview = builder.build().apply { setSurfaceProvider(surface) }
            val resolution = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspect)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setResolutionFilter { sizes, _ ->
                    sizes.filter { kotlin.math.abs(3 * maxOf(it.width, it.height) - 4 * minOf(it.width, it.height)) <= 48 }
                }.build()
            val photo = ImageCapture.Builder().setResolutionSelector(resolution)
                // Same resolution. The other mode refocuses before each photo, but the series only fires in focus anyway.
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(97).build()
            val opened = PanoramaCamera(context, provider, preview, photo)
            session = opened
            try {
                val camera = provider.bindToLifecycle(owner, selector, preview, photo)
                opened.camera = camera
                withTimeout(10_000) {
                    val request = camera.cameraControl.setZoomRatio(zoom)
                    suspendCancellableCoroutine<Unit> { result ->
                        request.addListener({
                            try {
                                request.get()
                                result.resume(Unit)
                            } catch (e: Exception) {
                                result.resumeWithException(e)
                            }
                        }, context.mainExecutor)
                    }
                }
                return opened
            } catch (e: Exception) {
                opened.close()
                throw e
            }
        }
    }
}
