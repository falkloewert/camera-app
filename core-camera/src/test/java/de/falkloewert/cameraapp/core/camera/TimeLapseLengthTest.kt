package de.falkloewert.cameraapp.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeLapseLengthTest {

    @Test
    fun defaultsStayInsideTheWheelRanges() {
        assertTrue(TimeLapseLength.DEFAULT_FILM_MS in TimeLapseLength.MIN_FILM_MS..TimeLapseLength.MAX_FILM_MS)
        assertTrue(TimeLapseLength.DEFAULT_RECORDING_MS in TimeLapseLength.MIN_RECORDING_MS..TimeLapseLength.MAX_RECORDING_MS)
        assertEquals(TimeLapseLengthMode.UNLIMITED, CameraUiState().timeLapseLengthMode)
    }

    @Test
    fun filmTargetsTurnIntoRequiredRecordingTime() {
        // 10 s film at 5x needs 50 s of recording; at 1800x five hours.
        assertEquals(50_000L, TimeLapseLength.targetRecordingMs(TimeLapseLengthMode.FILM, 10_000L, 0L, 5))
        assertEquals(10_000L, TimeLapseLength.resultingClipMs(TimeLapseLengthMode.FILM, 10_000L, 0L, 5))
        assertEquals(18_000_000L, TimeLapseLength.targetRecordingMs(TimeLapseLengthMode.FILM, 10_000L, 0L, 1800))
        assertEquals(10_000L, TimeLapseLength.resultingClipMs(TimeLapseLengthMode.FILM, 10_000L, 0L, 1800))
    }

    @Test
    fun recordingTargetsTurnIntoResultingClipLength() {
        // 30 min of camera at 30x gives a 60 s clip; at 1800x one second.
        assertEquals(1_800_000L, TimeLapseLength.targetRecordingMs(TimeLapseLengthMode.RECORDING, 0L, 1_800_000L, 30))
        assertEquals(60_000L, TimeLapseLength.resultingClipMs(TimeLapseLengthMode.RECORDING, 0L, 1_800_000L, 30))
        assertEquals(1_000L, TimeLapseLength.resultingClipMs(TimeLapseLengthMode.RECORDING, 0L, 1_800_000L, 1800))
    }

    @Test
    fun unlimitedHasNoTargetAndNoClipLimit() {
        assertNull(TimeLapseLength.targetRecordingMs(TimeLapseLengthMode.UNLIMITED, 10_000L, 1_800_000L, 30))
        assertNull(TimeLapseLength.resultingClipMs(TimeLapseLengthMode.UNLIMITED, 10_000L, 1_800_000L, 30))
    }

    @Test
    fun durationsClampToTheirWheelRange() {
        assertEquals(1_000L, TimeLapseLength.clamp(TimeLapseLengthMode.FILM, 0L))
        assertEquals(120_000L, TimeLapseLength.clamp(TimeLapseLengthMode.FILM, 999_000L))
        assertEquals(60_000L, TimeLapseLength.clamp(TimeLapseLengthMode.RECORDING, 1_000L))
        assertEquals(86_400_000L, TimeLapseLength.clamp(TimeLapseLengthMode.RECORDING, 999_000_000L))
    }
}
