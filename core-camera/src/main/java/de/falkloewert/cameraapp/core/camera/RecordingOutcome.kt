package de.falkloewert.cameraapp.core.camera

import androidx.camera.video.VideoRecordEvent.Finalize

/**
 * Turns the end of a recording into a [CameraResult]. CameraX may leave a usable file although the
 * recording ended with an error (lifecycle stop, full storage, limits), so the file wins over the code.
 */
object RecordingOutcome {

    /** [deleteFile]: a failed recording left a defective file behind that the app has to remove. */
    data class Resolution(val result: CameraResult, val deleteFile: Boolean)

    private val USABLE_DESPITE_ERROR = setOf(
        Finalize.ERROR_SOURCE_INACTIVE,
        Finalize.ERROR_INSUFFICIENT_STORAGE,
        Finalize.ERROR_DURATION_LIMIT_REACHED,
        Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
    )

    /**
     * [uri] is null when CameraX reports no output (`Uri.EMPTY`). [cause] is only used for the message. [folder] is
     * the capture folder the recording went into, see [CameraResult.Saved.subfolder].
     */
    fun resolve(errorCode: Int, uri: String?, mode: CaptureMode, cause: String? = null, folder: String? = null): Resolution = when {
        uri != null && errorCode == Finalize.ERROR_NONE ->
            Resolution(CameraResult.Saved(uri, mode, subfolder = folder), deleteFile = false)
        uri != null && errorCode in USABLE_DESPITE_ERROR -> Resolution(
            CameraResult.Saved(uri, mode, CameraError(CameraErrorCode.RECORDING_INTERRUPTED, "error $errorCode"), folder),
            deleteFile = false,
        )
        else -> Resolution(
            CameraResult.Failed(
                CameraError(
                    CameraErrorCode.RECORDING_FAILED,
                    listOfNotNull("error $errorCode", cause).joinToString(": "),
                ),
            ),
            deleteFile = uri != null,
        )
    }
}
