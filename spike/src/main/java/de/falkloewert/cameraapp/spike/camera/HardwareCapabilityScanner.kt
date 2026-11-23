package de.falkloewert.cameraapp.spike.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import com.google.common.util.concurrent.ListenableFuture
import de.falkloewert.cameraapp.spike.model.CameraHardwareInfo
import de.falkloewert.cameraapp.spike.model.CapabilityFormatters
import de.falkloewert.cameraapp.spike.model.ConcurrentCameraSummary
import de.falkloewert.cameraapp.spike.model.ExtensionSupportRow
import de.falkloewert.cameraapp.spike.model.HardwareCapabilityReport
import de.falkloewert.cameraapp.spike.model.PhysicalLensInfo
import de.falkloewert.cameraapp.spike.model.ProCapabilitiesSummary
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun <T> ListenableFuture<T>.await(executor: Executor): T =
    suspendCancellableCoroutine { cont ->
        addListener(
            {
                try {
                    cont.resume(get())
                } catch (t: Throwable) {
                    cont.resumeWithException(t)
                }
            },
            executor,
        )
    }

/**
 * Runtime hardware discovery without any device-specific hardcoding (Public-Ready design).
 */
object HardwareCapabilityScanner {

    private const val CAMERAX_VERSION = "1.7.0-alpha03"

    private val EXTENSION_MODES = listOf(
        "AUTO" to ExtensionMode.AUTO,
        "HDR" to ExtensionMode.HDR,
        "NIGHT" to ExtensionMode.NIGHT,
        "BOKEH" to ExtensionMode.BOKEH,
        "FACE_RETOUCH" to ExtensionMode.FACE_RETOUCH,
    )

    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun scan(context: Context): HardwareCapabilityReport {
        val mainExecutor = context.mainExecutor
        return try {
            val cameraProvider = ProcessCameraProvider.getInstance(context).await(mainExecutor)
            val extensionsManager =
                ExtensionsManager.getInstanceAsync(context, cameraProvider).await(mainExecutor)
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

            val cameras = cameraProvider.availableCameraInfos.map { cameraInfo ->
                val c2Info = Camera2CameraInfo.from(cameraInfo)
                val cameraId = c2Info.cameraId
                val chars = cameraManager.getCameraCharacteristics(cameraId)

                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                    CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                    else -> "UNKNOWN"
                }
                val hwLevel = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                    else -> "UNKNOWN"
                }

                val zoomState = cameraInfo.zoomState.value
                val minZoom = zoomState?.minZoomRatio ?: 1.0f
                val maxZoom = zoomState?.maxZoomRatio ?: 1.0f

                val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.toSet().orEmpty()
                val isLogicalMulti =
                    capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
                val supportsRaw =
                    capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                val supportsManualSensor =
                    capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                val supportsManualPost =
                    capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)

                val imageCaps = ImageCapture.getImageCaptureCapabilities(cameraInfo)
                val supportsUltraHdr =
                    imageCaps.supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)

                val videoCaps = Recorder.getVideoCapabilities(cameraInfo)
                val dynamicRanges = videoCaps.supportedDynamicRanges.map(::dynamicRangeLabel)

                val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val maxJpeg = streamMap?.getOutputSizes(ImageFormat.JPEG)
                    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }

                val highSpeedModes = mutableListOf<String>()
                if (streamMap != null) {
                    for (size in streamMap.highSpeedVideoSizes) {
                        val fpsRanges = streamMap.getHighSpeedVideoFpsRangesFor(size)
                        val maxFps = fpsRanges.maxOfOrNull { it.upper } ?: 0
                        if (maxFps >= 120) {
                            highSpeedModes.add("${size.width}x${size.height}@${maxFps}fps")
                        }
                    }
                }
                highSpeedModes.sortDescending()

                val physicalIds = chars.physicalCameraIds.sorted()
                val rawLenses = physicalIds.mapNotNull { pid ->
                    runCatching {
                        val pChars = cameraManager.getCameraCharacteristics(pid)
                        val focal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                            ?.firstOrNull() ?: return@runCatching null
                        val pMax = pChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                            ?.getOutputSizes(ImageFormat.JPEG)
                            ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                        Triple(pid, focal, pMax)
                    }.getOrNull()
                }

                // Pick median focal length (or shortest >= 4mm if 2+ lenses) as 1x reference
                val sortedFocals = rawLenses.map { it.second }.sorted()
                val mainFocal = when {
                    sortedFocals.isEmpty() -> 1f
                    sortedFocals.size == 1 -> sortedFocals.first()
                    else -> sortedFocals[1] // Typically [UW, Main, Tele] -> index 1 is Main!
                }

                val physicalLenses = rawLenses
                    .sortedBy { it.second }
                    .map { (pid, focal, pMax) ->
                        val ratio = CapabilityFormatters.computeRelativeZoomFactor(focal, mainFocal)
                        PhysicalLensInfo(
                            physicalId = pid,
                            focalLengthMm = focal,
                            relativeZoomFactor = ratio,
                            label = CapabilityFormatters.classifyLensLabel(ratio),
                            maxJpegWidth = pMax?.width ?: 0,
                            maxJpegHeight = pMax?.height ?: 0,
                        )
                    }

                val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                val minFocusDist = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                val supportsOis = oisModes?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

                CameraHardwareInfo(
                    cameraId = cameraId,
                    facing = facing,
                    hardwareLevel = hwLevel,
                    minZoomRatio = minZoom,
                    maxZoomRatio = maxZoom,
                    isLogicalMultiCamera = isLogicalMulti,
                    supportsRawDng = supportsRaw,
                    supportsUltraHdr = supportsUltraHdr,
                    supportedVideoDynamicRanges = dynamicRanges,
                    maxJpegWidth = maxJpeg?.width ?: 0,
                    maxJpegHeight = maxJpeg?.height ?: 0,
                    physicalLenses = physicalLenses,
                    proCapabilities = ProCapabilitiesSummary(
                        supportsManualSensor = supportsManualSensor,
                        supportsManualPostProcessing = supportsManualPost,
                        isoMin = isoRange?.lower,
                        isoMax = isoRange?.upper,
                        exposureTimeMinNs = expRange?.lower,
                        exposureTimeMaxNs = expRange?.upper,
                        minFocusDistanceDiopters = minFocusDist,
                        supportsOpticalStabilization = supportsOis,
                    ),
                    highSpeedModes = highSpeedModes,
                )
            }

            val extensions = EXTENSION_MODES.map { (name, mode) ->
                val backOk = runCatching {
                    extensionsManager.isExtensionAvailable(CameraSelector.DEFAULT_BACK_CAMERA, mode)
                }.getOrDefault(false)
                val frontOk = runCatching {
                    extensionsManager.isExtensionAvailable(CameraSelector.DEFAULT_FRONT_CAMERA, mode)
                }.getOrDefault(false)
                ExtensionSupportRow(
                    modeName = name,
                    extensionMode = mode,
                    backSupported = backOk,
                    frontSupported = frontOk,
                )
            }

            val concurrentPairs = cameraProvider.availableConcurrentCameraInfos
            var hasFrontBack = false
            val pairDescriptions = concurrentPairs.mapIndexed { index, pair ->
                val labels = pair.map { info ->
                    val cid = Camera2CameraInfo.from(info).cameraId
                    val lensFacing = info.lensFacing
                    val facingName = when (lensFacing) {
                        CameraSelector.LENS_FACING_BACK -> "BACK"
                        CameraSelector.LENS_FACING_FRONT -> "FRONT"
                        else -> "OTHER"
                    }
                    "$facingName(id=$cid)"
                }
                val facings = pair.map { it.lensFacing }.toSet()
                if (facings.contains(CameraSelector.LENS_FACING_BACK) &&
                    facings.contains(CameraSelector.LENS_FACING_FRONT)
                ) {
                    hasFrontBack = true
                }
                "Paar ${index + 1}: ${labels.joinToString(" + ")}"
            }

            HardwareCapabilityReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                cameraxVersion = CAMERAX_VERSION,
                cameras = cameras,
                extensions = extensions,
                concurrentCamera = ConcurrentCameraSummary(
                    supportedPairCount = concurrentPairs.size,
                    hasFrontBackPair = hasFrontBack,
                    pairDescriptions = pairDescriptions,
                ),
            )
        } catch (t: Throwable) {
            HardwareCapabilityReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                cameraxVersion = CAMERAX_VERSION,
                cameras = emptyList(),
                extensions = emptyList(),
                concurrentCamera = ConcurrentCameraSummary(0, false, emptyList()),
                scanError = "${t::class.simpleName}: ${t.message}",
            )
        }
    }

    private fun dynamicRangeLabel(range: DynamicRange): String = when (range) {
        DynamicRange.SDR -> "SDR"
        DynamicRange.HLG_10_BIT -> "HLG 10-bit"
        DynamicRange.HDR10_10_BIT -> "HDR10 10-bit"
        DynamicRange.HDR10_PLUS_10_BIT -> "HDR10+ 10-bit"
        DynamicRange.DOLBY_VISION_10_BIT -> "DolbyVision 10-bit"
        DynamicRange.DOLBY_VISION_8_BIT -> "DolbyVision 8-bit"
        else -> range.toString()
    }
}
