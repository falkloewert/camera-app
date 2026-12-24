package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.camera.core.CompositionSettings
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.processing.concurrent.DualEdgeAntialiasing
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.concurrentFrontBack
import kotlinx.coroutines.flow.StateFlow

/** The dual camera: binds the concurrent pair and keeps its composition (big picture and bubble). */
internal class DualCameras(
    private val stateFlow: StateFlow<CameraUiState>,
    private val useCases: BoundUseCases,
    private val onCameraState: (LiveCamera, CameraState) -> Unit,
) {
    /** The bound dual camera and the width to height of its upright frame, see [bindDual]. */
    class DualBinding(
        val pair: ConcurrentCamera,
        val viewfinderAspect: Float,
        val cameras: List<LiveCamera>,
        val inputs: DualEdgeAntialiasing.Inputs,
    )

    var dualBinding: DualBinding? = null
        private set
    var dualStartTimedOut = false

    fun reset() {
        dualBinding = null
        dualStartTimedOut = false
    }

    /** Puts the bubble back into the state's corner and size, without rebind. */
    fun restBubble() {
        dualBinding?.let { applyComposition(it, restingBubble(it)) }
    }

    /** Moves the bubble to [x], [y] while it is dragged, without rebind. */
    fun moveBubble(x: Float, y: Float) {
        dualBinding?.let {
            applyComposition(it, DualLayout.bubbleAt(x, y, stateFlow.value.bubbleSize, it.viewfinderAspect))
        }
    }

    /**
     * Dual camera: [CameraUiState.lens] fills the frame, the other camera of the device's concurrent back + front
     * pair sits in the bubble. The back camera is always CameraX' primary one, so a swap is a new composition of the
     * running pair and never a rebind (#302). Both share one preview and one video capture in the frame of the photo aspect (or
     * 16:9 for video), the only combination CameraX composites (no image capture, hence the snapshot photo).
     * The bubble camera stays at 1x and neutral exposure, see [CameraControls.sync].
     */
    fun bindDual(cameraProvider: ProcessCameraProvider, target: PreviewAttachment, current: CameraUiState): Camera {
        val (back, front) = concurrentFrontBack(cameraProvider) ?: error("no concurrent back and front camera")
        val aspect = if (current.mode == CaptureMode.PHOTO) current.settings.photoAspect else PhotoAspect.RATIO_16_9
        val (ratio, strategy) = when (aspect) {
            PhotoAspect.RATIO_4_3 -> AspectRatio.RATIO_4_3 to AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            PhotoAspect.RATIO_16_9 -> AspectRatio.RATIO_16_9 to AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
        // Concurrent cameras guarantee streams up to 1440p only.
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
            .setAspectRatio(ratio)
            .setTargetAudioChannelCount(STEREO)
            .build()
        val capture = VideoCapture.withOutput(recorder).also {
            it.targetRotation = current.targetRotation
            useCases.videoCapture = it
        }
        val group = UseCaseGroup.Builder()
            .addUseCase(useCases.newPreview(target, strategy, watchSession = false))
            .addUseCase(capture)
            .build()
        val viewfinderAspect = aspect.short.toFloat() / aspect.long
        val bubbleFrame = DualLayout.bubble(current.bubbleCorner, current.bubbleSize, viewfinderAspect)
        val (backSettings, frontSettings) =
            composition(bubbleFrame, current.bubbleStyle, current.settings.bubbleBorderColor, current.lens)
        // CameraX hands out only the primary camera's control; the compositor sees the other camera while it binds.
        val inputs = DualEdgeAntialiasing.Inputs()
        DualEdgeAntialiasing.install(inputs)
        val cameras = cameraProvider.bindToLifecycle(
            listOf(
                ConcurrentCamera.SingleCameraConfig(back.cameraSelector, group, backSettings, target.lifecycleOwner),
                ConcurrentCamera.SingleCameraConfig(front.cameraSelector, group, frontSettings, target.lifecycleOwner),
            ),
        )
        // A recorder that fell back to the other ratio frames the photo (and the viewfinder, see Bound) differently.
        val boundAspect = capture.resolutionInfo?.resolution?.let(::aspectOf)?.takeIf { current.mode == CaptureMode.PHOTO }
        val primary = cameras.cameras.first()
        val secondary = checkNotNull(inputs.secondary) { "no control for the front camera" }
        val binding = DualBinding(
            cameras,
            boundAspect?.let { it.short.toFloat() / it.long } ?: viewfinderAspect,
            listOf(LiveCamera(primary, onCameraState), LiveCamera(secondary, onCameraState)),
            inputs,
        )
        dualBinding = binding
        // Also catches a bubble moved, resized or restyled while this bound from the older snapshot.
        applyComposition(binding, restingBubble(binding))
        return primary
    }

    /**
     * Settings for the back and the front camera of the binding: the camera of [frameLens] full below, the other on
     * top in [bubble] in [style].
     */
    private fun composition(
        bubble: BubbleRect,
        style: BubbleStyle,
        borderColor: BubbleBorderColor,
        frameLens: LensFacing,
    ): Pair<CompositionSettings, CompositionSettings> {
        val placement = DualLayout.placement(bubble)
        val frame = CompositionSettings.Builder().setZOrder(0).build()
        val inBubble = CompositionSettings.Builder()
            .setOffset(placement.offsetX, placement.offsetY)
            .setScale(placement.scaleX, placement.scaleY)
            .setRoundedCornerRatio(style.cornerRatio)
            .setBorderWidthRatio(if (style.border) DualLayout.BORDER_RATIO else 0f)
            .setBorderColor(borderColor.argb)
            .setZOrder(1)
            .build()
        return if (frameLens == LensFacing.FRONT) inBubble to frame else frame to inBubble
    }

    /** The bubble in the state's corner and size. */
    private fun restingBubble(binding: DualBinding): BubbleRect =
        DualLayout.bubble(stateFlow.value.bubbleCorner, stateFlow.value.bubbleSize, binding.viewfinderAspect)

    /** Moves the bubble of the bound dual camera to [bubble], without rebind (also while recording). */
    private fun applyComposition(binding: DualBinding, bubble: BubbleRect) {
        val state = stateFlow.value
        val (backSettings, frontSettings) = composition(bubble, state.bubbleStyle, state.settings.bubbleBorderColor, state.lens)
        binding.pair.setCompositionSettings(listOf(backSettings, frontSettings))
    }
}
