package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** BindPreview for JVM tests: neither the provider nor the owner is ever called. */
fun bindPreviewAction() = CameraAction.BindPreview(
    surfaceProvider = Preview.SurfaceProvider { },
    lifecycleOwner = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = throw UnsupportedOperationException("not used in JVM tests")
    },
)
