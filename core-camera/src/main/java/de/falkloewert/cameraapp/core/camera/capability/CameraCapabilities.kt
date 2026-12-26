package de.falkloewert.cameraapp.core.camera.capability

import de.falkloewert.cameraapp.core.camera.PhotoAspect
import kotlin.math.abs

/** Front and back only; external cameras need CameraX' experimental lens-facing API and are not in the MVP. */
enum class LensFacing { BACK, FRONT }

/** Physical lens class relative to the main lens, device-agnostic (no Pixel hardcoding). */
enum class LensKind { ULTRA_WIDE, MAIN, TELE }

/** Own quality enum so the model stays free of CameraX types (JVM-testable). */
enum class VideoQuality { SD, HD, FHD, UHD }

data class FpsRange(val lower: Int, val upper: Int)

/** Zoom ratio limits of one camera; [clamp] is the single place that enforces them. */
data class ZoomRange(val min: Float, val max: Float) {
    init {
        require(min <= max) { "min ($min) must not exceed max ($max)" }
    }

    fun clamp(ratio: Float): Float = ratio.coerceIn(min, max)

    /** Same range without zoom-out below [floor], e.g. 1x where only the main camera runs. */
    fun withFloor(floor: Float) = ZoomRange(min.coerceAtLeast(floor), max.coerceAtLeast(floor))

    companion object {
        val FIXED = ZoomRange(1f, 1f)
    }
}

/**
 * Exposure compensation of a bound camera in index steps of [stepEv] (CameraX `ExposureState`); 0 is neutral.
 * Depends on the session (extensions and high speed may offer less), so it comes with every bind.
 */
data class ExposureRange(val min: Int, val max: Int, val stepEv: Float) {
    init {
        require(min <= 0 && 0 <= max) { "range $min..$max must contain 0" }
        require(stepEv.isFinite() && stepEv > 0f) { "stepEv ($stepEv) must be positive and finite" }
    }

    fun clamp(index: Int): Int = index.coerceIn(min, max)
}

data class PhysicalLens(
    val physicalId: String,
    val focalLengthMm: Float,
    /** Focal length relative to the main lens, e.g. 0.5 (ultra wide) or 5.0 (tele). */
    val relativeZoom: Float,
    val kind: LensKind,
)

/** One high-speed (slow motion) quality with the frame-rate ranges CameraX offers for it. */
data class HighSpeedProfile(val quality: VideoQuality, val fpsRanges: List<FpsRange>)

/** A JPEG size in sensor orientation. */
data class PhotoSize(val width: Int, val height: Int) {
    val area: Long get() = width.toLong() * height
}

/** The photo sizes on offer for one aspect ratio (#225): [saving] is null where nothing clearly smaller is worth it. */
data class PhotoSizes(val full: PhotoSize, val saving: PhotoSize? = null)

/**
 * [sizes] grouped by the photo ratios. The saving size is the largest with at most three quarters of the full area and
 * still [SAVING_MIN_AREA]; other ratios (the front sensor's native 1.4) are left out, as the ratio strategy does.
 */
fun photoSizes(sizes: List<PhotoSize>): Map<PhotoAspect, PhotoSizes> = PhotoAspect.entries.mapNotNull { aspect ->
    val target = aspect.long.toFloat() / aspect.short
    val fitting = sizes.filter { abs(maxOf(it.width, it.height).toFloat() / minOf(it.width, it.height) - target) < 0.02f }
    val full = fitting.maxByOrNull { it.area } ?: return@mapNotNull null
    val saving = fitting.filter { it.area * 4 <= full.area * 3 && it.area >= SAVING_MIN_AREA }.maxByOrNull { it.area }
    aspect to PhotoSizes(full, saving)
}.toMap()

private const val SAVING_MIN_AREA = 6_000_000L

data class CameraCapability(
    val cameraId: String,
    val facing: LensFacing,
    val zoomRange: ZoomRange,
    val physicalLenses: List<PhysicalLens> = emptyList(),
    val highSpeed: List<HighSpeedProfile> = emptyList(),
    val supportsUltraHdr: Boolean = false,
    val supportsRaw: Boolean = false,
    /** Photo sizes per aspect ratio; empty where the camera did not tell. */
    val photoSizes: Map<PhotoAspect, PhotoSizes> = emptyMap(),
    /** The vendor's night photo processing, offered as CameraX extension NIGHT. */
    val supportsNight: Boolean = false,
    /** Zoom of the night session. Reading it takes the vendor about 100 ms on the Pixel 9 Pro, so once here and not per bind (#328). */
    val nightZoomRange: ZoomRange? = null,
    /**
     * Long astro exposure (#224): manual sensor control with an exposure range that reaches at least one second, so
     * the Camera2 pipeline can capture several stacked frames with manual exposure.
     */
    val supportsAstro: Boolean = false,
    /** Auto white balance can be switched off for manual color gains (Camera2 MANUAL_POST_PROCESSING). */
    val supportsManualWhiteBalance: Boolean = false,
    /** The lens records normal video, which time lapse builds on (frame selection in an effect). */
    val supportsTimeLapse: Boolean = false,
    /** A flash unit for photo flash and the video torch (CameraX `CameraInfo.hasFlashUnit`). */
    val hasFlashUnit: Boolean = false,
    /** Qualities the lens records as normal SDR video, ascending. */
    val videoQualities: List<VideoQuality> = emptyList(),
    /**
     * A photo while recording (#195): hardware level LIMITED or higher guarantees preview, video and a JPEG of the
     * video's size at once (Camera2 stream combinations); LEGACY and external cameras would lower the video instead.
     */
    val supportsVideoSnapshot: Boolean = false,
    /** Half the effective 4:3 short sensor side / focal length at 1x. Null without usable calibration. */
    val shortTangent: Double? = null,
) {
    /** Only with a frame rate to record at: a profile whose ranges could not be read binds no session. */
    val supportsSlowMotion: Boolean get() = slowMotionRates.isNotEmpty()

    /** Slow-motion capture rates in fps, ascending, see [HighSpeedPlanner.rates]. */
    val slowMotionRates: List<Int> get() = HighSpeedPlanner.rates(highSpeed)
}

/**
 * Result of the runtime hardware discovery. [isScanned] is false until the first scan finished,
 * so UIs can tell "not known yet" from "no camera".
 */
data class CameraCapabilities(
    val cameras: List<CameraCapability> = emptyList(),
    val isScanned: Boolean = false,
    val scanError: String? = null,
    /** The device runs a back and a front camera at the same time (CameraX concurrent camera), see dual camera. */
    val supportsDual: Boolean = false,
    /** Night, dual camera and high-speed sessions have been probed. */
    val isEnriched: Boolean = isScanned,
) {
    /** First camera with this facing, which is the one CameraX' default selectors bind. */
    fun forFacing(facing: LensFacing): CameraCapability? = cameras.firstOrNull { it.facing == facing }

    companion object {
        val NOT_SCANNED = CameraCapabilities()
    }
}
