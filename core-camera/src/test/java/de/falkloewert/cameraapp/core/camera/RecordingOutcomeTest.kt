package de.falkloewert.cameraapp.core.camera

import androidx.camera.video.VideoRecordEvent.Finalize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingOutcomeTest {

    private val uri = "content://media/external/video/media/7"

    private fun resolve(code: Int, uri: String? = this.uri, cause: String? = null) =
        RecordingOutcome.resolve(code, uri, CaptureMode.VIDEO, cause)

    @Test
    fun cleanFinishIsSavedWithoutReasonAndKept() {
        val resolution = resolve(Finalize.ERROR_NONE)
        val result = resolution.result as CameraResult.Saved
        assertEquals(uri, result.uri)
        assertNull(result.endReason)
        assertFalse(resolution.deleteFile)
    }

    @Test
    fun usableErrorsKeepTheFileAndReportTheReason() {
        for (code in listOf(
            Finalize.ERROR_SOURCE_INACTIVE,
            Finalize.ERROR_INSUFFICIENT_STORAGE,
            Finalize.ERROR_DURATION_LIMIT_REACHED,
            Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
        )) {
            val resolution = resolve(code)
            val result = resolution.result as CameraResult.Saved
            assertEquals(uri, result.uri)
            assertEquals(CameraError(CameraErrorCode.RECORDING_INTERRUPTED, "error $code"), result.endReason)
            assertFalse(resolution.deleteFile)
        }
    }

    @Test
    fun unknownErrorFailsEvenWithAFileAndAsksToDeleteIt() {
        val resolution = resolve(Finalize.ERROR_UNKNOWN, cause = "boom")
        val result = resolution.result as CameraResult.Failed
        assertEquals(CameraErrorCode.RECORDING_FAILED, result.error.code)
        assertEquals("error ${Finalize.ERROR_UNKNOWN}: boom", result.error.message)
        assertTrue(resolution.deleteFile)
    }

    @Test
    fun errorsWithoutValidDataFailAndDeleteTheDefectiveFile() {
        for (code in listOf(
            Finalize.ERROR_NO_VALID_DATA,
            Finalize.ERROR_ENCODING_FAILED,
            Finalize.ERROR_RECORDER_ERROR,
            Finalize.ERROR_INVALID_OUTPUT_OPTIONS,
            Finalize.ERROR_RECORDING_GARBAGE_COLLECTED,
        )) {
            val resolution = resolve(code)
            assertTrue("code $code", resolution.result is CameraResult.Failed)
            assertTrue("code $code", resolution.deleteFile)
        }
    }

    @Test
    fun missingFileFailsWithNothingToDelete() {
        for (code in listOf(Finalize.ERROR_SOURCE_INACTIVE, Finalize.ERROR_NONE, Finalize.ERROR_UNKNOWN)) {
            val resolution = resolve(code, uri = null)
            assertTrue(resolution.result is CameraResult.Failed)
            assertFalse(resolution.deleteFile)
        }
    }

    @Test
    fun resultKeepsMode() {
        val resolution = RecordingOutcome.resolve(Finalize.ERROR_NONE, uri, CaptureMode.SLOW_MOTION)
        assertEquals(CaptureMode.SLOW_MOTION, (resolution.result as CameraResult.Saved).mode)
    }
}
