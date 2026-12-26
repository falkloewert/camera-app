package de.falkloewert.cameraapp.core.camera.capability

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Log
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
import de.falkloewert.cameraapp.core.camera.zoomRangeOf
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of [CameraXCapabilityScanner.scanFast]: fast startup capabilities plus the acquired provider. */
internal data class FastScanResult(
    val capabilities: CameraCapabilities,
    val provider: ProcessCameraProvider?,
)

/** Result of [CameraXCapabilityScanner.scanSlow]: enriched capabilities plus the cached [ExtensionsManager]. */
internal data class SlowScanResult(
    val capabilities: CameraCapabilities,
    val extensions: ExtensionsManager?,
)

/** Runtime hardware discovery on top of CameraX and Camera2, no device-specific values. */
object CameraXCapabilityScanner {

    /**
     * Full hardware scan (fast phase followed by slow phase). Only the high-speed probe needs Main.
     * Never throws: failures are reported in [CameraCapabilities.scanError]. A camera that fails to scan is
     * skipped, the others are still reported; the error is set only if no camera could be scanned.
     */
    suspend fun scan(context: Context): CameraCapabilities = withContext(Dispatchers.Default) {
        val fast = scanFast(context)
        val provider = fast.provider ?: return@withContext fast.capabilities
        if (fast.capabilities.scanError != null) return@withContext fast.capabilities
        scanSlow(context, provider, fast.capabilities).capabilities
    }

    /**
     * Phase 1 (fast, off main thread): acquires [ProcessCameraProvider] and scans basic characteristics of
     * every camera without [ExtensionsManager], high-speed session probing, or concurrent camera enumeration,
     * so the initial preview can bind immediately.
     */
    internal suspend fun scanFast(
        context: Context,
        preferredLens: LensFacing = LensFacing.BACK,
    ): FastScanResult = withContext(Dispatchers.Default) {
        try {
            val appContext = context.applicationContext
            val provider = ProcessCameraProvider.awaitInstance(appContext)
            val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val errors = mutableListOf<String>()
            val preferredFacing = preferredLens.toCameraX()
            // Stable sort keeps CameraX's relative camera order per facing while scanning preferredLens first.
            val orderedInfos = provider.availableCameraInfos.sortedBy { it.lensFacing != preferredFacing }

            val cameras = orderedInfos.mapNotNull { info ->
                try {
                    scanCameraFast(manager, info)
                } catch (t: Exception) {
                    errors += "${t::class.simpleName}: ${t.message}"
                    null
                }
            }
            FastScanResult(
                capabilities = CameraCapabilities(
                    cameras = cameras,
                    isScanned = true,
                    isEnriched = false,
                    scanError = if (cameras.isEmpty()) errors.firstOrNull() else null,
                    supportsDual = false,
                ),
                provider = provider,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            FastScanResult(
                capabilities = CameraCapabilities(isScanned = true, isEnriched = false, scanError = "${t::class.simpleName}: ${t.message}"),
                provider = null,
            )
        }
    }

    /**
     * Phase 2 keeps the fast result usable on failure. Leaving isEnriched false lets the next bind retry.
     */
    internal suspend fun scanSlow(
        context: Context,
        provider: ProcessCameraProvider,
        fastCaps: CameraCapabilities,
    ): SlowScanResult = withContext(Dispatchers.Default) {
        try {
            enrich(context.applicationContext, provider, fastCaps)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CameraXCapabilityScan", "Capability enrichment failed, will retry on next bind", e)
            SlowScanResult(fastCaps, null)
        }
    }

    private suspend fun enrich(
        appContext: Context,
        provider: ProcessCameraProvider,
        fastCaps: CameraCapabilities,
    ): SlowScanResult {
        // Without vendor extensions the device simply has no night mode.
        val extensions = runCatching { ExtensionsManager.getInstance(appContext, provider) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()

        val infosById = buildMap {
            for (info in provider.availableCameraInfos) {
                runCatching { info.cameraId }.getOrNull()?.let { put(it, info) }
            }
        }
        val enrichedCameras = fastCaps.cameras.map { cam ->
            val info = infosById[cam.cameraId] ?: return@map cam
            val supportsNight = runCatching {
                extensions?.isExtensionAvailable(info.cameraSelector, ExtensionMode.NIGHT) == true
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
            val nightZoomRange = if (supportsNight && extensions != null) {
                runCatching {
                    zoomRangeOf(provider.getCameraInfo(extensions.getExtensionEnabledCameraSelector(info.cameraSelector, ExtensionMode.NIGHT)))
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            } else {
                null
            }
            // Query high-speed qualities off Main; only the per-quality CameraX session probe
            // serializes with bindToLifecycle on Main.
            val highSpeed = runCatching { highSpeedProfiles(info) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            cam.copy(
                supportsNight = supportsNight,
                nightZoomRange = nightZoomRange,
                highSpeed = highSpeed,
            )
        }
        val supportsDual = runCatching {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT) &&
                concurrentFrontBack(provider) != null
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)

        return SlowScanResult(
            capabilities = fastCaps.copy(
                cameras = enrichedCameras,
                supportsDual = supportsDual,
                isEnriched = true,
            ),
            extensions = extensions,
        )
    }

    private fun scanCameraFast(manager: CameraManager, info: CameraInfo): CameraCapability? {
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
        val ultraHdr = ImageCapture.getImageCaptureCapabilities(info)
            .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
        val raw = physicalLenses(manager, chars)
        // Only use the logical camera as 1x reference when it reports a single focal length: Camera2 does not
        // guarantee that multi-element arrays put the main lens first (some OEMs sort ascending [UW, Main, Tele]).
        val reference = logicalReferenceLens(cameraId, chars)
        val lenses = LensClassifier.classifyAll(raw, reference)
        val main = reference ?: lenses.firstOrNull { it.kind == LensKind.MAIN && it.relativeZoom == 1f }
            ?.let { main -> raw.find { it.physicalId == main.physicalId } }
        val sensor = main?.let { runCatching { manager.getCameraCharacteristics(it.physicalId) }.getOrNull() }
            ?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return CameraCapability(
            cameraId = cameraId,
            facing = facing,
            zoomRange = zoom?.let { ZoomRange(it.minZoomRatio, it.maxZoomRatio) } ?: ZoomRange.FIXED,
            physicalLenses = lenses,
            shortTangent = if (sensor != null) {
                val short = minOf(sensor.width, sensor.height, maxOf(sensor.width, sensor.height) * 0.75f)
                (short / (2.0 * main.focalLengthMm)).takeIf { it in 0.18..1.9 }
            } else null,
            highSpeed = emptyList(),
            supportsUltraHdr = ultraHdr,
            supportsRaw = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW),
            photoSizes = photoSizes(jpegSizes(chars, ultraHdr)),
            supportsNight = false,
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

    /** JPEG sizes a photo session takes; with Ultra HDR only those it also has as JPEG_R, so the file matches the row. */
    private fun jpegSizes(chars: CameraCharacteristics, ultraHdr: Boolean): List<PhotoSize> {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        fun sizes(format: Int) = map.getOutputSizes(format)?.map { PhotoSize(it.width, it.height) }.orEmpty()
        val jpeg = sizes(ImageFormat.JPEG)
        if (!ultraHdr || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return jpeg
        val jpegR = sizes(ImageFormat.JPEG_R).toSet()
        return jpeg.filter { it in jpegR }.ifEmpty { jpeg }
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
     * Capability and quality discovery run on the caller's background dispatcher; only the CameraX session
     * probe per quality hops to [Dispatchers.Main] so Compose frames can interleave between qualities.
     */
    private suspend fun highSpeedProfiles(info: CameraInfo): List<HighSpeedProfile> {
        val capabilities = Recorder.getHighSpeedVideoCapabilities(info) ?: return emptyList()
        val qualities = capabilities.getSupportedQualities(DynamicRange.SDR)
            .mapNotNull { it.toVideoQuality() }
        if (qualities.isEmpty()) return emptyList()
        return probeHighSpeedProfiles(qualities, Dispatchers.Main) { quality ->
            val videoCapture = VideoCapture.withOutput(
                Recorder.Builder().setQualitySelector(QualitySelector.from(quality.toCameraXQuality())).build(),
            )
            info.getSupportedFrameRateRanges(HighSpeedVideoSessionConfig(videoCapture, Preview.Builder().build()))
                .map { FpsRange(it.lower, it.upper) }
        }
    }
}

/**
 * Probes high-speed frame-rate ranges for each [VideoQuality] individually on [probeDispatcher]
 * (typically [Dispatchers.Main] so Compose frames can interleave between qualities), sorting the
 * returned ranges off the probe dispatcher and preserving cancellation.
 */
internal suspend fun probeHighSpeedProfiles(
    qualities: List<VideoQuality>,
    probeDispatcher: CoroutineDispatcher = Dispatchers.Main,
    probeRanges: (VideoQuality) -> List<FpsRange>,
): List<HighSpeedProfile> {
    if (qualities.isEmpty()) return emptyList()
    return qualities.map { quality ->
        val ranges = runCatching {
            withContext(probeDispatcher) { probeRanges(quality) }
                .sortedWith(compareBy({ it.upper }, { it.lower }))
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        HighSpeedProfile(quality, ranges)
    }
}

/** First pair of cameras CameraX runs together that has one back and one front camera, back first. */
internal fun concurrentFrontBack(provider: ProcessCameraProvider): Pair<CameraInfo, CameraInfo>? =
    provider.availableConcurrentCameraInfos.firstNotNullOfOrNull { infos ->
        val back = infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        val front = infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        if (back != null && front != null) back to front else null
    }

internal fun LensFacing.toCameraX(): Int = when (this) {
    LensFacing.BACK -> CameraSelector.LENS_FACING_BACK
    LensFacing.FRONT -> CameraSelector.LENS_FACING_FRONT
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
