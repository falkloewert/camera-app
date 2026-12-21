package de.falkloewert.cameraapp.spike.scan

import android.media.Image
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class ScanRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    val room: RoomScan?,
    private val settled: () -> Unit,
    private val publish: (String) -> Unit,
    private val fail: (Exception) -> Unit,
) : GLSurfaceView.Renderer {
    val stats = ScanStats()
    private var nextUpdate = 0L
    private var failed = false
    private lateinit var preview: CameraPreview
    private val checks = PreviewCheck()
    private var nextProbe = 0L
    private var lastProbeFrame = 0L
    private var lowLight = 0
    private val start = SystemClock.elapsedRealtime()
    private fun seconds() = (SystemClock.elapsedRealtime() - start) * .001f
    private var width = 1
    private var height = 1
    private var notified = false

    fun finishRoom() = room?.finish(seconds()) == true

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        room?.create()
        if (room?.inOverview == true) return@guarded
        preview = CameraPreview()
        session.setCameraTextureName(preview.texture)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded {
        glViewport(0, 0, width, height)
        this.width = width
        this.height = height
        if (room?.inOverview != true) session.setDisplayGeometry(rotation(), width, height)
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        if (room?.inOverview == true) {
            if (room.overview(seconds()) && !notified) {
                notified = true
                settled()
            }
            return@guarded
        }
        val frame = session.update()
        val now = SystemClock.elapsedRealtime()
        if (frame.timestamp == 0L) {
            if (now - start > 3000 && now >= nextUpdate) {
                nextUpdate = now + 1000
                publish("Noch kein Kamerabild. Bitte Messung neu starten.")
            }
            return@guarded
        }
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val dim = !tracking && camera.trackingFailureReason == TrackingFailureReason.INSUFFICIENT_LIGHT
        val probe = now >= nextProbe && frame.timestamp != lastProbeFrame
        val cameraTimestamp = frame.androidCameraTimestamp
        val before = stats.matched
        val image = if (tracking || probe || checks.direct) frame.imageOrNull() else null
        image.use {
            stats.record(frame.timestamp, tracking, cameraTimestamp) { image?.let { frame.sample(it) } }
            preview.prepare(frame, image, checks.direct)
            if (probe) {
                lastProbeFrame = frame.timestamp
                nextProbe = now + 1000
                if (dim) lowLight++
                val raw = image?.takeIf { sameFrame(it.timestamp, frame.timestamp, cameraTimestamp) }?.brightness()
                checks.record(raw, preview.brightness(width, height))
            }
        }
        preview.draw()
        room?.live(session, frame, stats.matched != before, seconds(), width, height, preview::draw)
        if (now >= nextUpdate) {
            nextUpdate = now + 250
            val state = checks.warning ?: when {
                dim -> "Zu wenig Licht für 3D. Bitte mehr Licht einschalten."
                tracking -> "Tracking aktiv"
                camera.trackingFailureReason == TrackingFailureReason.INSUFFICIENT_FEATURES ->
                    "Zeige Kanten und Details. Bewege dich langsam zur Seite."
                else -> "Suche Position · Langsam bewegen"
            }
            val progress = room?.let { "\n${it.summary()}" }.orEmpty()
            publish("$state$progress\n${stats.report()}")
        }
    }

    fun diagnostics() = listOfNotNull(
        stats.counts(), checks.summary(), "Lichtwarnungen $lowLight", room?.summary(),
    ).joinToString("\n")

    private fun Frame.imageOrNull(): Image? = try {
        acquireCameraImage()
    } catch (_: NotYetAvailableException) {
        null
    }

    private fun Frame.sample(image: Image): Sample {
        val calibration = camera.imageIntrinsics
        val pose = camera.pose
        return Sample(
            image.timestamp, image.width, image.height, calibration.imageDimensions,
            calibration.focalLength, calibration.principalPoint, pose.translation, pose.rotationQuaternion,
        )
    }

    // Sparse luma grid covering the centre of the unrotated camera image, excluding the cropped edges.
    private fun Image.brightness(): Int {
        val y = planes[0]
        val data = y.buffer
        var sum = 0
        for (row in 2..13) for (col in 2..13) {
            val offset = (row * height / 16) * y.rowStride + (col * width / 16) * y.pixelStride
            sum += data[data.position() + offset].toInt() and 255
        }
        return sum / 144
    }

    private inline fun guarded(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (error: Exception) {
            failed = true
            fail(error)
        }
    }
}
