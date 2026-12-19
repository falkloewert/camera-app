package de.falkloewert.cameraapp.core.camera.capability

import android.content.Context
import android.content.pm.PackageManager
import de.falkloewert.cameraapp.core.camera.isStackSize
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.HighSpeedVideoSessionConfig
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import kotlinx.coroutines.CancellationException
import kotlin.math.hypot

/** Runtime hardware discovery on top of CameraX and Camera2, no device-specific values. */
object CameraXCapabilityScanner {

    /**
     * Never throws: failures are reported in [CameraCapabilities.scanError]. A camera that fails to scan is
     * skipped, the others are still reported; the error is set only if no camera could be scanned.
     */
    suspend fun scan(context: Context): CameraCapabilities = try {
        scanCameras(context)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        CameraCapabilities(isScanned = true, scanError = "${t::class.simpleName}: ${t.message}")
    }

    private suspend fun scanCameras(context: Context): CameraCapabilities {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val errors = mutableListOf<String>()
        // Without vendor extensions the device simply has no night mode.
        val extensions = runCatching { ExtensionsManager.getInstance(context, provider) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()

        val cameras = provider.availableCameraInfos.mapNotNull { info ->
            try {
                scanCamera(manager, info, extensions)
            } catch (t: Exception) {
                errors += "${t::class.simpleName}: ${t.message}"
                null
            }
        }
        return CameraCapabilities(
            cameras = cameras,
            isScanned = true,
            scanError = if (cameras.isEmpty()) errors.firstOrNull() else null,
            supportsDual = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT) &&
                concurrentFrontBack(provider) != null,
        )
    }

    private fun scanCamera(manager: CameraManager, info: CameraInfo, extensions: ExtensionsManager?): CameraCapability? {
        val facing = when (info.lensFacing) {
            CameraSelector.LENS_FACING_BACK -> LensFacing.BACK
            CameraSelector.LENS_FACING_FRONT -> LensFacing.FRONT
            else -> return null
        }
        val cameraId = info.cameraId
        val chars = manager.getCameraCharacteristics(cameraId)
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()

        val zoom = info.zoomState.value
        val videoQualities = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
            .mapNotNull { it.toVideoQuality() }
            .sorted()
        return CameraCapability(
            cameraId = cameraId,
            facing = facing,
            zoomRange = zoom?.let { ZoomRange(it.minZoomRatio, it.maxZoomRatio) } ?: ZoomRange.FIXED,
            physicalLenses = LensClassifier.classifyAll(
                physicalLenses(manager, chars),
                // Only use the logical camera as 1x reference when it reports a single focal length: Camera2 does not
                // guarantee that multi-element arrays put the main lens first (some OEMs sort ascending [UW, Main, Tele]).
                reference = logicalReferenceLens(cameraId, chars),
            ),
            highSpeed = highSpeedProfiles(info),
            supportsUltraHdr = ImageCapture.getImageCaptureCapabilities(info)
                .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR),
            supportsRaw = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW),
            supportsNight = extensions?.isExtensionAvailable(info.cameraSelector, ExtensionMode.NIGHT) == true,
            supportsLongExposure = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
                chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null &&
                chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null &&
                chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) != null &&
                chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true &&
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.any { isStackSize(it.width, it.height) } == true,
            supportsAstro = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
                (chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.upper ?: 0L) >= ASTRO_MIN_MAX_EXPOSURE_NS,
            supportsManualWhiteBalance =
                caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) &&
                    chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                        ?.contains(CameraMetadata.CONTROL_AWB_MODE_OFF) == true,
            supportsTimeLapse = videoQualities.isNotEmpty(),
            hasFlashUnit = info.hasFlashUnit(),
            videoQualities = videoQualities,
            supportsVideoSnapshot = videoQualities.isNotEmpty() &&
                chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) in VIDEO_SNAPSHOT_LEVELS,
        )
    }

    private fun physicalLenses(manager: CameraManager, chars: CameraCharacteristics): List<RawLens> =
        chars.physicalCameraIds.sorted().mapNotNull { id ->
            runCatching { rawLens(id, manager.getCameraCharacteristics(id)) }.getOrNull()
        }

    private fun logicalReferenceLens(id: String, chars: CameraCharacteristics): RawLens? {
        val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: return null
        if (focals.size != 1) return null
        val focal = focals[0].takeIf { it.isFinite() && it > 0f } ?: return null
        val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return RawLens(id, focal, size?.let { hypot(it.width, it.height) })
    }

    private fun rawLens(id: String, chars: CameraCharacteristics): RawLens? {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull { it.isFinite() && it > 0f } ?: return null
        val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return RawLens(id, focal, size?.let { hypot(it.width, it.height) })
    }

    /**
     * Qualities CameraX offers for high-speed SDR video, each with the frame-rate ranges of a session
     * built from a video capture plus preview (the only combination that binds, see HighSpeedPlanner).
     */
    private fun highSpeedProfiles(info: CameraInfo): List<HighSpeedProfile> {
        val capabilities = Recorder.getHighSpeedVideoCapabilities(info) ?: return emptyList()
        return capabilities.getSupportedQualities(DynamicRange.SDR).mapNotNull { quality ->
            val q = quality.toVideoQuality() ?: return@mapNotNull null
            val ranges = runCatching {
                val videoCapture = VideoCapture.withOutput(
                    Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build(),
                )
                info.getSupportedFrameRateRanges(HighSpeedVideoSessionConfig(videoCapture, Preview.Builder().build()))
                    .map { FpsRange(it.lower, it.upper) }
                    .sortedWith(compareBy({ it.upper }, { it.lower }))
            }.getOrDefault(emptyList())
            HighSpeedProfile(q, ranges)
        }
    }
}

/** First pair of cameras CameraX runs together that has one back and one front camera, back first. */
internal fun concurrentFrontBack(provider: ProcessCameraProvider): Pair<CameraInfo, CameraInfo>? =
    provider.availableConcurrentCameraInfos.firstNotNullOfOrNull { infos ->
        val back = infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        val front = infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        if (back != null && front != null) back to front else null
    }

internal fun Quality.toVideoQuality(): VideoQuality? = when (this) {
    Quality.SD -> VideoQuality.SD
    Quality.HD -> VideoQuality.HD
    Quality.FHD -> VideoQuality.FHD
    Quality.UHD -> VideoQuality.UHD
    else -> null
}

internal fun VideoQuality.toCameraXQuality(): Quality = when (this) {
    VideoQuality.SD -> Quality.SD
    VideoQuality.HD -> Quality.HD
    VideoQuality.FHD -> Quality.FHD
    VideoQuality.UHD -> Quality.UHD
}

/** A camera that can expose at least this long is suited to the astro pipeline (#224). */
private const val ASTRO_MIN_MAX_EXPOSURE_NS = 1_000_000_000L

/** Hardware levels whose guaranteed stream combinations hold preview + video + a JPEG of the video's size (#195). */
private val VIDEO_SNAPSHOT_LEVELS = setOf(
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED,
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3,
)
