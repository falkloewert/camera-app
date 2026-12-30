package de.falkloewert.cameraapp.scan

import android.media.Image
import android.opengl.GLES20.glViewport
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.*
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal data class Guide(val hint: Int = R.string.starting, val plan: FloorPlan? = null, val views: Int = 0)

/** All AR and map operations run on the GL thread. The activity reads the result only after onPause. */
internal class RoomRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    private val publish: (Guide) -> Unit,
    private val failure: () -> Unit,
    private val capture: CaptureRecorder,
) : GLSurfaceView.Renderer {
    private lateinit var preview: CameraPreview
    private lateinit var mesh: LiveMesh
    private val map = capture.map
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private var gain = .5f
    private var lastDraw = 0L
    private var draws = 0
    private var centerSince = 0L
    private var centerLevel: CoverageLevel? = null
    private var plan: FloorPlan? = null
    private var anchor: Anchor? = null
    private var failed = false
    private var width = 1
    private var height = 1
    private var lastRotation = -1
    private val start = SystemClock.elapsedRealtime()
    private var nextProbe = 0L
    private var black = 0
    private var direct = false
    private var nextUpdate = 0L
    private val survey = Survey()
    private val report = ScanReport()
    private var lastDepth = 0L
    private var lastFrame = 0L
    private var firstTracked: Long? = null
    private var previous: Point? = null
    private var lost = false

    fun elapsedMs(): Long = SystemClock.elapsedRealtime() - start

    fun report(reason: String) = report.summary(
        if (lost) "lost" else reason, elapsedMs(), map.marks.size, survey,
    ) + "renderFrames=$draws\n" + capture.diagnostics()

    fun result() = map.marks.map { it.point }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        preview = CameraPreview()
        session.setCameraTextureName(preview.texture)
        mesh = LiveMesh()
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) = guarded {
        glViewport(0, 0, w, h)
        mesh.resize(w, h)
        width = w
        height = h
        lastRotation = -1
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        val angle = rotation()
        if (angle != lastRotation) {
            session.setDisplayGeometry(angle, width, height)
            lastRotation = angle
        }
        val frame = session.update()
        val now = SystemClock.elapsedRealtime()
        if (frame.timestamp == 0L) {
            if (now - start > 6000) error("No camera frames")
            return@guarded
        }
        capture.collect()
        draws++
        val tracking = frame.camera.trackingState == TrackingState.TRACKING &&
            (anchor == null || anchor?.trackingState == TrackingState.TRACKING) && !lost
        val target = when {
            !tracking -> 1f
            mesh.hasTiles -> .18f
            else -> .5f
        }
        val step = (now - lastDraw).coerceIn(0, 50) / 300f
        gain += (target - gain).coerceIn(-step, step)
        lastDraw = now
        cameraFeed(frame, now)
        val hint = measure(frame, now)
        if (now >= nextUpdate) {
            nextUpdate = now + 200
            publish(Guide(hint, plan, capture.count))
        }
    }

    // Some devices provide a black external texture despite a bright camera image (probe #248).
    private fun cameraFeed(frame: Frame, now: Long) {
        val probe = !direct && now >= nextProbe
        val image = if (probe || direct) try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) { null } else null
        image.use {
            if (direct && image == null) return preview.draw()
            preview.prepare(frame, image, direct)
            if (probe && image != null) {
                nextProbe = now + 700
                val lit = image.meanLuma() >= 36
                black = if (lit && preview.brightness(width, height) < 5) black + 1 else 0
                if (black >= 2) direct = true
            }
        }
        preview.draw()
    }

    private fun Image.meanLuma(): Int {
        val plane = planes[0]
        val data = plane.buffer
        var sum = 0
        for (y in 2..13) for (x in 2..13) {
            val offset = y * height / 16 * plane.rowStride + x * width / 16 * plane.pixelStride
            sum += data[data.position() + offset].toInt() and 255
        }
        return sum / 144
    }

    private fun measure(frame: Frame, now: Long): Int {
        val fresh = frame.timestamp != lastFrame
        lastFrame = frame.timestamp
        val camera = frame.camera
        if (lost || anchor?.trackingState == TrackingState.STOPPED) {
            plan = null
            centerSince = now
            survey.interrupt()
            lost = true
            return R.string.restart
        }
        if (camera.trackingState != TrackingState.TRACKING ||
            anchor?.trackingState == TrackingState.PAUSED) {
            if (fresh) report.untracked++
            plan = null
            centerSince = now
            survey.interrupt()
            map.interrupt()
            return when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> R.string.light
                TrackingFailureReason.EXCESSIVE_MOTION -> R.string.slow
                else -> R.string.find_corner
            }
        }
        val origin = anchor ?: session.createAnchor(Pose.makeTranslation(camera.pose.translation))
            .also { anchor = it }
        val relative = origin.pose.inverse()
        val pose = relative.compose(camera.pose)
        val eye = Point(pose.tx(), pose.ty(), pose.tz())
        if (previous?.let { eye.distance2(it) > 1f } == true) {
            plan = null
            centerSince = now
            survey.interrupt()
            lost = true
            return R.string.restart
        }
        previous = eye
        if (fresh) report.tracked++
        val trackingStart = firstTracked ?: now.also { firstTracked = it }
        val axis = pose.zAxis
        val forward = Point(-axis[0], -axis[1], -axis[2])
        val lensPose = LensPose(eye, pose.xAxis.vector(), pose.yAxis.vector(), axis.vector())
        survey.aim(eye, forward)
        map.track(frame.timestamp, eye)
        if (fresh) capture.trackMotion(frame.timestamp, lensPose)
        val wantCapture = fresh && capture.wants(frame.timestamp, lensPose)
        val seconds = (now - start) * .001f
        val depth = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) { null }
        camera.getProjectionMatrix(projection, 0, .1f, 30f)
        relative.compose(camera.displayOrientedPose).inverse().toMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        pose.inverse().toMatrix(view, 0)
        depth.use {
            val lens = depth?.let {
                val plane = it.planes[0]
                Lens(camera.textureIntrinsics, DepthGrid(it.width, it.height, plane.buffer, plane.rowStride, plane.pixelStride))
            }
            val sample = depth != null && map.begin(depth.timestamp, eye, forward, frame.timestamp)
            if (sample || wantCapture) {
                val cpu = try {
                    frame.acquireCameraImage()
                } catch (_: NotYetAvailableException) { null }
                catch (_: ResourceExhaustedException) { null }
                cpu.use {
                    if (wantCapture && cpu != null && frame.matches(cpu.timestamp, 35_000_000L)) {
                        capture.tryCapture(frame.timestamp, lensPose, cpu, camera.imageIntrinsics) {
                            lens?.let { MiniDepth.fromDepthGrid(it.grid, it.k) }
                        }
                    }
                    if (sample && lens != null && cpu != null) {
                        val before = map.totalAdded
                        val result = lens.sample(frame, cpu, pose, lensPose, map, seconds)
                        if (result.centralHits >= 3) survey.confirmDirection()
                        report.sample(map.sample, now - start, result.valid, map.totalAdded - before)
                    }
                }
            }
            if (fresh && !sample) {
                when {
                    depth == null -> report.missingDepth++
                    depth.timestamp <= lastDepth -> report.repeatedDepth++
                    else -> report.stationary++
                }
            }
            if (depth != null) lastDepth = depth.timestamp
            mesh.draw(map, vp, view, seconds, lens?.grid, lens?.k, gain)
            if (now >= nextUpdate) {
                plan = survey.snapshot(map.marks)
                val center = lens?.centerLevel(map.marks, view)
                if (center != centerLevel) centerSince = now
                centerLevel = center
            }
        }
        return when {
            capture.writeFailed -> R.string.save_failed
            capture.count >= MAX_CAPTURE_FRAMES -> R.string.photo_limit
            capture.movingFast -> R.string.slow
            else -> survey.hint(now - trackingStart, now - centerSince, centerLevel, plan)
        }
    }

    private inline fun guarded(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (_: Exception) {
            failed = true
            failure()
        }
    }
}

// Android camera and AR frame timestamps need not share a time base.
private fun Frame.matches(time: Long, tolerance: Long): Boolean =
    time > 0L && (kotlin.math.abs(time - timestamp) <= tolerance ||
        kotlin.math.abs(time - androidCameraTimestamp) <= tolerance)

private fun FloatArray.vector() = Point(this[0], this[1], this[2])

/** Depth uses the native texture axes. Only drawing uses the display rotation. */
private class Lens(intrinsics: CameraIntrinsics, val grid: DepthGrid) {
    private val size = intrinsics.imageDimensions
    private val focal = intrinsics.focalLength
    private val centre = intrinsics.principalPoint
    private val fx = focal[0] * grid.width / size[0]
    private val fy = focal[1] * grid.height / size[1]
    private val cx = centre[0] * grid.width / size[0]
    private val cy = centre[1] * grid.height / size[1]

    val k = CameraIntrinsicsData(grid.width, grid.height, fx, fy, cx, cy)

    data class Sample(val valid: Boolean, val centralHits: Int)

    fun sample(frame: Frame, cpu: Image, pose: Pose, camera: LensPose, map: RoomMap, seconds: Float): Sample {
        val axes = FloatArray(6)
        frame.transformCoordinates2d(
            Coordinates2d.TEXTURE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            Coordinates2d.IMAGE_PIXELS, axes,
        )
        val (luma, u, v) = cpu.planes.map { Channel(it.buffer, it.rowStride, it.pixelStride) }
        val colors = CameraColor(cpu.width, cpu.height, axes, luma, u, v)
        var hits = 0
        var found = false
        val stride = maxOf(2, grid.width / 52)
        val ray = FloatArray(3)
        val world = FloatArray(3)
        for (y in 1 until grid.height - 1 step stride) for (x in 1 until grid.width - 1 step stride) {
            val mm = grid.surface(x, y)
            if (mm == 0) continue
            val z = mm * .001f
            ray[0] = (x + .5f - cx) * z / fx
            ray[1] = (cy - y - .5f) * z / fy
            ray[2] = -z
            pose.transformPoint(ray, 0, world, 0)
            val confirmed = map.observe(Point(world[0], world[1], world[2]), seconds,
                normal = { grid.normal(x, y, k, camera) },
                color = { colors.sample((x + .5f) / grid.width, (y + .5f) / grid.height) },
            )
            if (confirmed && kotlin.math.abs(ray[0]) < .12f * z && kotlin.math.abs(ray[1]) < .12f * z) hits++
            found = true
        }
        return Sample(found, hits)
    }

    /** Base the nudge on the same marks as the drawing, near the central measured surface. */
    fun centerLevel(marks: Collection<RoomMap.Mark>, view: FloatArray): CoverageLevel? {
        val mm = grid.mm(grid.width / 2, grid.height / 2)
        if (mm !in 300..6000) return null
        var nearest = .12f * .12f
        var level = CoverageLevel.MISSING
        for (m in marks) {
            val p = m.point
            val z = -(view[2] * p.x + view[6] * p.y + view[10] * p.z + view[14])
            if (kotlin.math.abs(z * 1000 - mm) > 180f) continue
            val x = view[0] * p.x + view[4] * p.y + view[8] * p.z + view[12]
            val y = view[1] * p.x + view[5] * p.y + view[9] * p.z + view[13]
            val r = (x * x + y * y) / (z * z)
            if (r < nearest) {
                nearest = r
                level = m.level
            }
        }
        return level
    }
}
