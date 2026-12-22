package de.falkloewert.cameraapp.core.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

/** Exclusive 4:3 session while the standard preview is detached. No extensions, crop, mirror or MediaStore per frame. */
class PanoramaCamera private constructor(
    private val context: Context,
    private val provider: ProcessCameraProvider,
    private val preview: Preview,
    private val photo: ImageCapture,
) : AutoCloseable {
    private var camera: Camera? = null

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

    suspend fun take(file: File, rotation: Int, onStarted: () -> Unit) {
        photo.targetRotation = rotation
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = false }
        val output = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        suspendCancellableCoroutine { result ->
            photo.takePicture(output, context.mainExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() { if (result.isActive) onStarted() }
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (result.isActive) result.resume(Unit) else file.delete()
                }
                override fun onError(exception: ImageCaptureException) {
                    if (result.isActive) result.resumeWithException(exception) else file.delete()
                }
            })
        }
    }

    companion object {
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
            val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                .build().apply { setSurfaceProvider(surface) }
            val resolution = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspect)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setResolutionFilter { sizes, _ ->
                    sizes.filter { kotlin.math.abs(3 * maxOf(it.width, it.height) - 4 * minOf(it.width, it.height)) <= 48 }
                }.build()
            val photo = ImageCapture.Builder().setResolutionSelector(resolution)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
            val session = PanoramaCamera(context, provider, preview, photo)
            try {
                val camera = provider.bindToLifecycle(owner, selector, preview, photo)
                session.camera = camera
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
                return session
            } catch (e: Exception) {
                session.close()
                throw e
            }
        }
    }
}
