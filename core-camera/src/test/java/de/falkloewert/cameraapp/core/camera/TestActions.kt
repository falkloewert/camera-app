package de.falkloewert.cameraapp.core.camera

import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** BindPreview for JVM tests: neither the provider nor the owner is ever called. */
fun bindPreviewAction() = CameraAction.BindPreview(
    surfaceProvider = Preview.SurfaceProvider { },
    lifecycleOwner = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = throw UnsupportedOperationException("not used in JVM tests")
    },
)

/** A MeteringPoint for JVM tests; its coordinates mean nothing there (PointF is a stub), only its identity does. */
fun meteringPoint(): MeteringPoint = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
