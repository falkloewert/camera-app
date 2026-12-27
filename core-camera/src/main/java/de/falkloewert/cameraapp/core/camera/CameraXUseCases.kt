package de.falkloewert.cameraapp.core.camera

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.HighSpeedVideoSessionConfig
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import de.falkloewert.cameraapp.core.camera.capability.PhotoSize
import de.falkloewert.cameraapp.core.camera.capability.CameraCapabilities
import de.falkloewert.cameraapp.core.camera.capability.HighSpeedPlanner
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.camera.capability.toCameraXQuality

/**
 * The use cases of the engine's single-camera sessions: builds them, binds them and keeps the ones that are bound.
 * The dual camera binds in [DualCameras], but takes its preview and video capture from here.
 * [planFor] is the engine's plan for the given state; [sessionWatcher] the capture callback of a new preview.
 */
internal class BoundUseCases(
    private val extensions: () -> ExtensionsManager?,
    private val frameSelector: () -> FrameSelector,
    private val sessionWatcher: (whiteBalance: Boolean) -> CameraCaptureSession.CaptureCallback,
    private val planFor: (CameraUiState, CameraCapabilities, PreviewAttachment) -> BindPlan,
    private val overview: ZoomOverviewFeed,
) {
    var imageCapture: ImageCapture? = null
        private set
    var videoCapture: VideoCapture<Recorder>? = null

    /** The bound photo session runs the night extension. */
    var boundNight = false
        private set

    /** Frame dropping of the bound time-lapse session, closed on unbind. */
    private var timeLapseEffect: OverlayEffect? = null

    /** Lenses where Ultra HDR failed once (bind or capture); they stay on plain JPEG until the engine ends. */
    val ultraHdrFailed = mutableSetOf<LensFacing>()

    /** Same for the night extension: such lenses take normal photos until the engine ends. */
    val nightFailed = mutableSetOf<LensFacing>()

    /** Lenses whose photo session would not take the zoom overview's second preview (#380). */
    val overviewFailed = mutableSetOf<LensFacing>()

    /** Lenses whose video session would not take the image capture for a photo while recording (#195). */
    val videoPhotoFailed = mutableSetOf<LensFacing>()

    fun closeTimeLapseEffect() {
        timeLapseEffect?.close()
        timeLapseEffect = null
    }

    /** Forgets the bound use cases, after the provider unbound them. */
    fun forget() {
        boundNight = false
        imageCapture = null
        videoCapture = null
    }

    fun applyRotation(rotation: Int) {
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    /**
     * Preview and image capture share the photo aspect. With Ultra HDR the capture is a JPEG_R (a JPEG
     * container, so MediaStore keeps image/jpeg). Not every stream combination takes it, so a rejected bind
     * falls back to a plain JPEG instead of a dead viewfinder. With night enabled the session runs
     * the NIGHT extension, as plain JPEG; a rejected night bind falls back to the normal photo session.
     * Normal photos use [ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY] with JPEG quality 100 for fast shutter
     * response without experimental ZSL; night and astro keep [ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY].
     * CameraX fixes the extension mode per binding (ExtensionSessionConfig), so turning the night extension on
     * or off (Max <-> Auto in a bright scene, Aus <-> Auto in the dark) cannot switch a running session; it needs
     * this rebind, covered by the frozen frame (`ViewfinderTransition`, #238). Auto <-> Max in a dark scene stays
     * on one session because nightActive is true for both.
     */
    fun bindPhoto(
        cameraProvider: ProcessCameraProvider,
        target: PreviewAttachment,
        selector: CameraSelector,
        current: CameraUiState,
        caps: CameraCapabilities,
        plan: BindPlan,
    ): Camera {
        val lens = plan.lens
        val night = extensions().takeIf { plan.night }
        // ponytail: a session without the wanted ratio falls back to another (reported in Bound, the viewfinder
        // follows); the preview may then keep the wanted ratio and show more than the file, check if it shows up.
        val ratio = when (current.settings.photoAspect) {
            PhotoAspect.RATIO_4_3 -> AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            PhotoAspect.RATIO_16_9 -> AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
        fun newCapture(ultraHdr: Boolean, captureMode: Int, size: PhotoSize? = null) = ImageCapture.Builder()
            .setTargetRotation(current.targetRotation)
            .setCaptureMode(captureMode)
            .setJpegQuality(100)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratio)
                    .apply {
                        if (size != null) {
                            val fallback = ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            setResolutionStrategy(ResolutionStrategy(Size(size.width, size.height), fallback))
                        }
                    }
                    .build(),
            )
            .apply { if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
            .build()
        if (night != null) {
            try {
                val capture = newCapture(ultraHdr = false, captureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                val session = ExtensionSessionConfig(ExtensionMode.NIGHT, night, newPreview(target, ratio, watchSession = false), capture)
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, session).also {
                    imageCapture = capture
                    boundNight = true
                }
            } catch (e: RuntimeException) {
                // Reported in Bound (nightRefused), so the state stops asking for night on this lens.
                Log.w(TAG, "Night bind failed for $lens, using the normal photo session", e)
                nightFailed += lens
                cameraProvider.unbindAll()
            }
        }
        // A refused night session falls back to the same plan as an ordinary photo.
        val photo = if (night != null) planFor(current, caps, target) else plan
        val captureMode = if (photo.astro) {
            ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        } else {
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        }
        fun bindWith(ultraHdr: Boolean, small: Preview? = null): Camera {
            val capture = newCapture(ultraHdr, captureMode, photo.photoSize)
            val preview = newPreview(target, ratio, photo.watchWhiteBalance, astro = photo.astro)
            val useCases = listOfNotNull(preview, small, capture).toTypedArray()
            return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, *useCases)
                .also { imageCapture = capture }
        }
        photo.overviewLens?.let { overviewLens ->
            // The overview is extra: where the session does not take it, everything else stays as it was.
            try {
                val small = overview.preview(overviewLens, ratio)
                val camera = bindWith(ultraHdr = false, small) // PROBE #380
                // CameraX answers an unsupported combination by sharing one stream between both previews, which
                // would show the viewfinder's own field.
                @SuppressLint("RestrictedApi")
                val ownStream = small.camera?.hasTransform != false
                check(ownStream) { "the overview shares the viewfinder's stream" }
                return camera
            } catch (e: RuntimeException) {
                Log.w(TAG, "No zoom overview on $lens", e)
                overviewFailed += lens
                cameraProvider.unbindAll()
                imageCapture = null
            }
        }
        return try {
            bindWith(photo.ultraHdr)
        } catch (e: RuntimeException) {
            if (!photo.ultraHdr) throw e
            Log.w(TAG, "Ultra HDR bind failed for $lens, using JPEG", e)
            ultraHdrFailed += lens
            cameraProvider.unbindAll()
            bindWith(false)
        }
    }

    /**
     * Preview and video, plus [photo] for a photo while recording (#195) where the lens guarantees the three streams.
     * A session that still refuses it binds without, and the lens stays without for this engine: inside this branch,
     * so a clip carried over a lens switch goes on (the general catch in the engine's bind would end it).
     */
    fun bindVideo(
        cameraProvider: ProcessCameraProvider,
        target: PreviewAttachment,
        selector: CameraSelector,
        capture: VideoCapture<Recorder>,
        watchWhiteBalance: Boolean,
        photo: ImageCapture?,
        lens: LensFacing,
    ): Camera {
        fun preview() = newPreview(
            target,
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY,
            watchWhiteBalance,
        )
        if (photo != null) {
            try {
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, preview(), capture, photo).also {
                    imageCapture = photo
                    // ponytail: logged to measure that the video keeps its quality next to the photo (#195); a lens
                    // that lowers it despite its hardware level needs a check here.
                    Log.i(TAG, "Video photo bound for $lens: video ${capture.resolutionInfo?.resolution}, photo ${photo.resolutionInfo?.resolution}")
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Video photo bind failed for $lens, recording without", e)
                videoPhotoFailed += lens
                cameraProvider.unbindAll()
            }
        }
        return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, preview(), capture)
    }

    /**
     * A JPEG at most the size of the video [quality] (null: the highest, up to UHD): that size is what the guaranteed
     * stream combination holds next to preview and video. Latency first, so the shot does not disturb the clip.
     */
    fun videoSnapshotCapture(quality: VideoQuality?, rotation: Int): ImageCapture {
        val bound = when (quality) {
            VideoQuality.SD -> Size(720, 480)
            VideoQuality.HD -> Size(1280, 720)
            VideoQuality.FHD -> Size(1920, 1080)
            VideoQuality.UHD, null -> Size(3840, 2160)
        }
        return ImageCapture.Builder()
            .setTargetRotation(rotation)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(bound, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
    }

    /**
     * High-speed session, tried per planned quality. Always with preview and without a ResolutionSelector
     * (measured on the Pixel 9 Pro: video-only records nothing, a selector throws).
     */
    fun bindSlowMotion(
        cameraProvider: ProcessCameraProvider,
        target: PreviewAttachment,
        selector: CameraSelector,
        caps: CameraCapabilities,
        lens: LensFacing,
        rotation: Int,
        targetFps: Int?,
    ): Camera {
        val profiles = caps.forFacing(lens)?.highSpeed.orEmpty()
        // ponytail: a rate that does not bind falls back to the best one while the button still shows the
        // choice; report it in the state if a device ever lists a rate it cannot bind with a preview.
        val plans = (HighSpeedPlanner.plan(profiles, targetFps) + HighSpeedPlanner.plan(profiles)).distinct()
        require(plans.isNotEmpty()) { "no high-speed quality reported for $lens" }
        val failures = mutableListOf<String>()
        for (plan in plans) {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(plan.quality.toCameraXQuality()))
                .build()
            val capture = VideoCapture.withOutput(recorder).also { it.targetRotation = rotation }
            val preview = newPreview(target)
            val config = if (plan.fps != null) {
                HighSpeedVideoSessionConfig(
                    videoCapture = capture,
                    preview = preview,
                    frameRateRange = Range(plan.fps.lower, plan.fps.upper),
                    isSlowMotionEnabled = true,
                )
            } else {
                HighSpeedVideoSessionConfig(videoCapture = capture, preview = preview, isSlowMotionEnabled = true)
            }
            try {
                return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, config).also {
                    videoCapture = capture
                }
            } catch (t: Throwable) {
                cameraProvider.unbindAll()
                failures += "${plan.quality}: ${t::class.simpleName}: ${t.message}"
            }
        }
        error("high-speed binding failed (${failures.joinToString(" | ")})")
    }

    /**
     * Video binding whose recording gets only the frames [frameSelector] keeps, with their real timestamps;
     * the preview stays live. The effect's queue depth 0 decides per frame as it arrives.
     */
    fun bindTimeLapse(
        cameraProvider: ProcessCameraProvider,
        target: PreviewAttachment,
        selector: CameraSelector,
        rotation: Int,
        quality: VideoQuality?,
        watchWhiteBalance: Boolean,
    ): Camera {
        // ponytail: an effect error only logs, the clip then misses frames; report it if a device ever fails.
        val effect = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, effectHandler) {
            Log.e(TAG, "Time-lapse effect failed", it)
        }
        timeLapseEffect = effect
        effect.setOnDrawListener { frame -> frameSelector().keep(frame.timestampNanos) }
        val capture = VideoCapture.withOutput(recorder(quality)).also {
            it.targetRotation = rotation
            videoCapture = it
        }
        val group = UseCaseGroup.Builder()
            .addUseCase(
                newPreview(
                    target,
                    AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY,
                    watchWhiteBalance,
                ),
            )
            .addUseCase(capture)
            .addEffect(effect)
            .build()
        return cameraProvider.bindToLifecycle(target.lifecycleOwner, selector, group)
    }

    /** [quality] from [CameraStateReducer.videoQuality]; null (a lens without quality data) takes the highest. */
    fun recorder(quality: VideoQuality?) = Recorder.Builder()
        .setQualitySelector(
            if (quality == null) {
                QualitySelector.from(Quality.HIGHEST)
            } else {
                // The capability list says the lens has it; the fallback only guards against a session that disagrees.
                QualitySelector.from(quality.toCameraXQuality(), FallbackStrategy.lowerQualityOrHigherThan(quality.toCameraXQuality()))
            },
        )
        // The camcorder profile asks for mono on the Pixel; a device without stereo falls back on its own.
        .setTargetAudioChannelCount(STEREO)
        .build()

    /**
     * [aspect] null leaves the choice to CameraX, which the high-speed session needs (a selector throws there).
     * [watchWhiteBalance] keeps the settled auto white balance current, the base of a warmth shift; [watchSession] false
     * (extensions) attaches no session callback at all, see [SessionReadings.watcher].
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun newPreview(
        target: PreviewAttachment,
        aspect: AspectRatioStrategy? = null,
        watchWhiteBalance: Boolean = false,
        watchSession: Boolean = true,
        astro: Boolean = false,
    ) =
        Preview.Builder()
            .apply {
                if (aspect != null) setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                // Extensions take no Camera2 interop callback.
                if (watchSession || astro) {
                    val extender = Camera2Interop.Extender(this)
                    if (watchSession) extender.setSessionCaptureCallback(sessionWatcher(watchWhiteBalance))
                    if (astro) {
                        // Astro (#224): focus at infinity by default, no autofocus hunting in the dark.
                        extender.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        extender.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                    }
                }
            }
            .build()
            .also { it.surfaceProvider = target.surfaceProvider }
}

/** Frame of a capture [size] in sensor orientation, either way round; between 4:3 (1.33) and 16:9 (1.78). */
internal fun aspectOf(size: Size): PhotoAspect {
    val ratio = maxOf(size.width, size.height).toFloat() / minOf(size.width, size.height)
    return if (ratio > 1.55f) PhotoAspect.RATIO_16_9 else PhotoAspect.RATIO_4_3
}

private const val TAG = ENGINE_TAG

/** Audio channels of every recording with sound (video and dual). */
internal const val STEREO = 2

/**
 * GL thread of the time-lapse effects, one per process and never quit: CameraX releases an effect's input
 * surface on it after the camera let go, which can be after the engine is released.
 */
private val effectHandler: Handler by lazy { Handler(HandlerThread("TimeLapseEffect").apply { start() }.looper) }
