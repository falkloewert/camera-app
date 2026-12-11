package de.falkloewert.cameraapp.core.camera.capability

/**
 * Night for normal video (Issue #126): the night extension takes photos only, so a dark video runs at a lower
 * fixed frame rate (each frame exposes up to 1/[FPS] s instead of 1/30 s) with high-quality noise reduction.
 * Brighter, but smears with motion; meant for calm scenes (Falk's decision 2026-12-11).
 */
object NightVideo {

    /**
     * Frame rate of a night video. ponytail: 15 doubles the exposure of 30 (the Pixel 9 Pro offers [15, 15] and
     * [24, 24] on every lens, measured 2026-12-11); set 24 if Falk's comparison at the Pixel prefers less smear.
     */
    const val FPS = 15

    /** The fixed [FPS] range among the lens's AE target ranges, or null where the lens has no night video. */
    fun fps(ranges: List<FpsRange>): FpsRange? = ranges.firstOrNull { it.lower == FPS && it.upper == FPS }
}
