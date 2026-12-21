package de.falkloewert.cameraapp.spike.scan

import android.opengl.GLES20.*
import android.opengl.Matrix
import com.google.ar.core.Anchor
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** GL-thread state for the room path. Overview rendering needs neither the camera nor a live AR session. */
internal class RoomScan {
    private val map = RoomMap()
    private val depth = DepthStats()
    private var lastCloud = 0L
    private var firstEye: Point? = null
    private var maxTravel = 0f
    private var anchor: Anchor? = null
    private var lastEye: Pose? = null
    private var destination: Pose? = null
    private var startTime = 0f
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private lateinit var drawing: RoomDrawing
    val inOverview get() = destination != null

    fun create() {
        drawing = RoomDrawing()
    }

    private fun matrix(pose: Pose) {
        pose.inverse().toMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
    }

    fun live(
        session: Session, frame: Frame, time: Float,
        width: Int, height: Int, cameraPreview: () -> Unit,
    ) {
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING) {
            drawing.clearPhoto()
            return
        }
        if (anchor == null) {
            val p = camera.pose
            anchor = session.createAnchor(Pose.makeTranslation(p.tx(), p.ty(), p.tz()))
        }
        val origin = anchor ?: return
        if (origin.trackingState != TrackingState.TRACKING) {
            drawing.clearPhoto()
            return
        }
        val relative = origin.pose.inverse()
        val eye = relative.compose(camera.displayOrientedPose)
        lastEye = eye
        camera.getProjectionMatrix(projection, 0, .05f, 100f)
        matrix(eye)
        val position = Point(eye.tx(), eye.ty(), eye.tz())
        val initial = firstEye ?: position.also { firstEye = it }
        maxTravel = maxOf(maxTravel, kotlin.math.sqrt(initial.distanceSquared(position)))
        landmarks(frame, relative, position, time)
        // Depth and its confidence image come from this tracked AR frame. A separate CPU image
        // timestamp check is useful for reconstruction diagnostics but cannot invalidate live depth.
        if (map.measure(frame, relative.compose(camera.pose), position, time, depth) &&
            map.takeThumbnail(position, time)) {
            val scale = minOf(1f, 192f / maxOf(width, height))
            val w = (width * scale).toInt().coerceAtLeast(1)
            val h = (height * scale).toInt().coerceAtLeast(1)
            glViewport(0, 0, w, h)
            cameraPreview()
            drawing.rememberPhoto(w, h, vp, time)
            glViewport(0, 0, width, height)
            cameraPreview()
        }
        drawing.draw(map, vp, time, 0f)
    }

    private fun landmarks(frame: Frame, relative: Pose, eye: Point, time: Float) {
        try {
            frame.acquirePointCloud().use { cloud ->
                if (cloud.timestamp <= lastCloud) return
                lastCloud = cloud.timestamp
                val ids = cloud.ids
                val points = cloud.points
                val xyz = FloatArray(3)
                val local = FloatArray(3)
                while (ids.hasRemaining() && points.remaining() >= 4) {
                    points.get(xyz)
                    relative.transformPoint(xyz, 0, local, 0)
                    map.landmark(ids.get(), Point(local[0], local[1], local[2]), points.get(), eye, time)
                }
            }
        } catch (_: NotYetAvailableException) {
            // The first tracking frames may not have a cloud yet. Depth is independent.
        }
    }

    fun guidance(): String? = when {
        map.points.isEmpty() -> "Zeige eine Ecke und geh langsam zur Seite."
        depth.used == 0 -> "Erste Punkte erkannt. Für Tiefe seitlich weitergehen."
        map.faces.isEmpty() -> "Zeige dieselbe Stelle aus einem zweiten Winkel."
        else -> null
    }

    fun diagnostics() = "${summary()}\nOrientierungspunkte ${map.landmarks} · Abstand vom Start max. ${(maxTravel * 100).toInt()} cm\n${depth.report()}"

    fun summary() = "${map.points.size} Punkte · ${map.faces.size} Dreiecke"

    fun finish(time: Float): Boolean {
        val bounds = map.bounds() ?: return false
        val eye = lastEye ?: return false
        drawing.clearPhoto()
        anchor?.detach()
        anchor = null
        // Fit the bounding sphere even in portrait and keep the viewing direction near the last heading.
        val center = bounds.center
        val focal = maxOf(projection[0] / (1 - kotlin.math.abs(projection[8])).coerceAtLeast(.1f),
            projection[5] / (1 - kotlin.math.abs(projection[9])).coerceAtLeast(.1f))
        val distance = bounds.radius * kotlin.math.sqrt(1 + focal * focal) * 1.15f
        val back = eye.zAxis
        val yaw = atan2(back[0], back[2]) + .46f
        val pitch = -.68f
        val rotation = Pose.makeRotation(0f, sin(yaw / 2), 0f, cos(yaw / 2))
            .compose(Pose.makeRotation(sin(pitch / 2), 0f, 0f, cos(pitch / 2)))
        destination = Pose.makeTranslation(center.x, center.y, center.z)
            .compose(rotation).compose(Pose.makeTranslation(0f, 0f, distance))
        startTime = time
        return true
    }

    fun overview(time: Float): Boolean {
        val t = ((time - startTime) / 1.65f).coerceIn(0f, 1f)
        val progress = t * t * (3 - 2 * t)
        matrix(Pose.makeInterpolated(checkNotNull(lastEye), checkNotNull(destination), progress))
        glClearColor(.035f, .063f, .078f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        drawing.draw(map, vp, time, progress)
        return t == 1f
    }
}
