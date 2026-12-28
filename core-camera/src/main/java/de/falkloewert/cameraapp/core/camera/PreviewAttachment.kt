package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Preview target plus owner; ends itself like an unbind when the owner is destroyed. A persistent
 * recording ignores the lifecycle, so the stop ends it here instead of letting it run on without frames.
 * The engine reacts to the owner's events in [onEvent].
 */
internal class PreviewAttachment(
    val id: Int,
    val surfaceProvider: Preview.SurfaceProvider,
    val lifecycleOwner: LifecycleOwner,
    val snapshot: (() -> PreviewSnapshot?)?,
    val streaming: (() -> Boolean)?,
    val preparePreview: ((Boolean, Boolean) -> Unit)?,
    val beforeRebind: (suspend () -> Unit)?,
    onEvent: (PreviewAttachment, Lifecycle.Event) -> Unit,
) {
    private val observer = LifecycleEventObserver { _, event -> onEvent(this, event) }

    init {
        lifecycleOwner.lifecycle.addObserver(observer)
    }

    fun close() = lifecycleOwner.lifecycle.removeObserver(observer)
}
