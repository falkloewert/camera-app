package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import de.falkloewert.cameraapp.core.media.SlowMotionDenoise
import de.falkloewert.cameraapp.core.media.gallery.Capture
import java.io.File
import kotlinx.coroutines.CompletableDeferred

/** Encodes a regular video into [out], capping real-time sections at 30 fps. Called on Main. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal suspend fun renderSlowMotion(context: Context, source: Capture, range: SlowMotion, out: File) {
    val result = CompletableDeferred<Unit>()
    val transformer = Transformer.Builder(context)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        // The capture rate marks a slow motion, other apps might slow the finished clip down once more.
        .setMuxerFactory(InAppMp4Muxer.Factory { entries ->
            entries.removeIf { it is MdtaMetadataEntry && it.key == MdtaMetadataEntry.KEY_ANDROID_CAPTURE_FPS }
        })
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                result.complete(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                result.completeExceptionally(exportException)
            }
        }).build()
    val speeds = object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = range.speedAt(timeUs)
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = range.nextChangeUs(timeUs) ?: C.TIME_UNSET
    }
    val item = EditedMediaItem.Builder(MediaItem.fromUri(source.uri.toUri()))
        .setEffects(Effects(emptyList(), listOf(SlowMotionDenoise())))
        .setSpeed(SpeedParameters(speeds, true))
        .setFrameRate(30)
        .build()
    try {
        transformer.start(item, out.path)
        result.await()
    } finally {
        if (!result.isCompleted) transformer.cancel()
    }
}
