package de.falkloewert.cameraapp.scan

import android.os.Build

/** The Rust library in rust/room-develop: aligns the photos (room-sfm), then trains splats on the GPU (Brush). */
internal object RoomDevelop {
    val available = BuildConfig.DEVELOP && "arm64-v8a" in Build.SUPPORTED_ABIS

    const val ALIGNING = 1
    const val TRAINING = 3
    const val SAVING = 4

    fun load() = System.loadLibrary("room_develop")

    /** Blocks for minutes. Returns "ok …" or "error …". Only once per process. */
    @JvmStatic external fun develop(capture: String, work: String, output: String, preset: Array<String>): String

    /** Stage, training step, splat count. */
    @JvmStatic external fun progress(): LongArray?
}

/** Brush command line options. [FULL] is preset B from docs/forschung/raumscan.md. */
internal enum class Preset(val steps: Int, options: String) {
    PREVIEW(500, "--max-resolution 640 --growth-stop-iter 400 --max-splats 60000 --refine-every 50 --sh-degree 0"),
    FULL(4500, "--max-resolution 1280 --growth-stop-iter 3400 --max-splats 250000 --refine-every 100 --sh-degree 3");

    val options = (options + " --total-train-iters $steps --render-mode mip --ssim-weight 0.25 --max-scene-batch-cache-size 512MiB")
        .split(' ').toTypedArray()
}
