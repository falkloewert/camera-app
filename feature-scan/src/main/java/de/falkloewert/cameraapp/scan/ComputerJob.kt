package de.falkloewert.cameraapp.scan

/** Stage numbers and quality names exchanged with room-companion. */
internal object ComputerStage {
    const val UPLOADING = 0
    const val ALIGNING = 1
    const val PREPARING = 2
    const val TRAINING = 3
    const val SAVING = 4
    const val DOWNLOADING = 5
}

internal enum class Preset(val steps: Int = 0, val freeMegabytes: Long = 150) {
    FULL(4500),
    MEDIUM,
    MAXIMUM(freeMegabytes = 600),
}
