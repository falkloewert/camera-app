package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import de.falkloewert.cameraapp.core.media.SHARED_DIR
import de.falkloewert.cameraapp.core.media.fileAuthority
import de.falkloewert.cameraapp.core.media.gallery.Capture
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shares [captures] the way the gallery plays them (#400): a slow motion with a chosen range as a rendered clip, all else
 * as the file itself. [onEnd] gets the text to show if it did not work, else null.
 */
@Composable
internal fun Sharing(captures: List<Capture>, onEnd: (error: String?) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val failed = stringResource(R.string.gallery_share_failed)
    val noApp = stringResource(R.string.gallery_no_app)
    var rendering by remember { mutableStateOf(false) }
    LaunchedEffect(captures) {
        val ready = try {
            captures.map { capture ->
                val range = capture.readChosenRange(context) ?: return@map capture
                capture.copy(uri = sharedClip(context, capture, range) { rendering = true })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@LaunchedEffect onEnd(failed)
        }
        // From the background Android would drop the share sheet without a word.
        val opened = lifecycle.withResumed { share(context, ready) }
        onEnd(if (opened) null else noApp)
    }
    if (rendering) Working(stringResource(R.string.gallery_share_preparing)) { onEnd(null) }
}

/** The clip for this range, rendered once and kept for a day: other apps may read it long after the share sheet closed. */
private suspend fun sharedClip(context: Context, source: Capture, range: SlowMotion, onRender: () -> Unit): String {
    val file = File(context.cacheDir, "$SHARED_DIR/slo-mo/${sharedName(source.name, range)}")
    val now = System.currentTimeMillis()
    val there = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        file.parentFile?.listFiles { old -> now - old.lastModified() > KEEP_MS }?.forEach { it.delete() }
        file.setLastModified(now)
    }
    if (!there) {
        onRender()
        // Only a finished clip gets the name, else one cut off by the end of the process would be shared next time.
        val part = File(file.path + ".part")
        try {
            renderSlowMotion(context, source, range, part)
            check(part.renameTo(file))
        } finally {
            part.delete()
        }
    }
    return FileProvider.getUriForFile(context, fileAuthority(context), file).toString()
}

/** Other apps show this name, so it starts with the capture's own. */
internal fun sharedName(name: String, range: SlowMotion) = "${name.substringBeforeLast('.')}_${range.startMs}-${range.endMs}.mp4"

private const val KEEP_MS = 24L * 60 * 60 * 1000
