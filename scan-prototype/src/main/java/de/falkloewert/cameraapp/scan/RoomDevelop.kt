package de.falkloewert.cameraapp.scan

import android.os.Build

/** The Rust library in rust/room-develop: aligns the photos (room-sfm), then trains splats on the GPU (Brush). */
internal object RoomDevelop {
    val available = BuildConfig.DEVELOP && "arm64-v8a" in Build.SUPPORTED_ABIS

    const val UPLOADING = 0
    const val ALIGNING = 1
    const val PREPARING = 2
    const val TRAINING = 3
    const val SAVING = 4
    const val DOWNLOADING = 5

    fun load() = System.loadLibrary("room_develop")

    /** Blocks for minutes. Returns "ok …" or "error …". Only once per process. */
    @JvmStatic external fun develop(capture: String, work: String, output: String, preset: Array<String>): String

    /** Stage, training step, splat count. */
    @JvmStatic external fun progress(): LongArray?
}

/** Presets are defined once in rust/room-develop so phone and PC always match. */
internal enum class Preset(val steps: Int) {
    PREVIEW(500),
    FULL(4500);

    val options: Array<String> get() = arrayOf(name)
}
