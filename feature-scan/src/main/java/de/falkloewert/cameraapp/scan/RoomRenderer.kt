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

/** Patches with a photo, about five square metres, from which on the surface carries the light alone. */
internal const val LIT_PATCHES = 200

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
    private val fusion = FusionWorker()
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    /** No photos, and yellow over everything that needs some. Position and mesh go on. */
    @Volatile private var paused = false
    private var gain = .5f
    private var gaps = 0f
    /** The surface shows the light of photos. Before that, [LiveMesh.photos] does. */
    private var litUp = false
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
    ) + "renderFrames=$draws\n" + capture.diagnostics() + fusion.diagnostics()

    fun result() = map.marks.map { it.point }

    fun pause(value: Boolean) {
        paused = value
    }

    /** Only while the GL thread is paused. */
    fun close() = fusion.close()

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
        if (capture.collect()) {
            if (report.firstPhotoMs < 0) report.firstPhotoMs = elapsedMs()
            relight()
            if (!litUp) mesh.photos(map.coverage.photos, elapsedMs() * .001f)
            nextUpdate = 0 // Show the photo at once.
        }
        draws++
        val tracking = frame.camera.trackingState == TrackingState.TRACKING &&
            (anchor == null || anchor?.trackingState == TrackingState.TRACKING) && !lost
        val target = when {
            !tracking || paused -> 1f
            mesh.visible || capture.count > 0 -> DARK
            else -> .5f
        }
        val step = (now - lastDraw).coerceIn(0, 50) / 300f
        gain += (target - gain).coerceIn(-step, step)
        gaps += ((if (paused) 1f else 0f) - gaps).coerceIn(-step, step)
        lastDraw = now
        cameraFeed(frame, now)
        val hint = measure(frame, now, paused)
        if (now >= nextUpdate) {
            nextUpdate = now + 200
            publish(Guide(hint, plan, capture.count))
        }
    }

    private fun relight() {
        for ((key, mark) in map.entries) fusion.light(key, mark.level.light)
    }

    private fun updateSurface(seconds: Float) {
        fusion.tick()
        fusion.drain { change ->
            fusion.light(change.key, map.apply(change)?.level?.light)
        }
        report.points(map.marks.size, elapsedMs())
        val snapshot = fusion.take() ?: return
        mesh.upload(snapshot, seconds)
        if (!litUp && map.marks.count { it.level != CoverageLevel.MISSING } >= LIT_PATCHES) {
            litUp = true
            report.surfaceLitMs = elapsedMs()
            mesh.releasePhotos(seconds)
        }
        fusion.recycle(snapshot)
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

    private fun measure(frame: Frame, now: Long, paused: Boolean): Int {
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
            // Walking to a gap with the phone lowered is no jump.
            if (paused) previous = null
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
        if (fresh) capture.trackMotion(frame.timestamp, lensPose)
        val wantCapture = fresh && !paused && capture.wants(frame.timestamp, lensPose)
        val seconds = (now - start) * .001f
        val depth = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) { null }
        camera.getProjectionMatrix(projection, 0, .1f, 30f)
        val shown = relative.compose(camera.displayOrientedPose)
        shown.inverse().toMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        pose.inverse().toMatrix(view, 0)
        depth.use {
            val lens = depth?.let {
                val plane = it.planes[0]
                Lens(camera.textureIntrinsics, DepthGrid(it.width, it.height, plane.buffer, plane.rowStride, plane.pixelStride))
            }
            // Do not ask for movement again while the last image is still being worked in.
            val sample = depth != null && fusion.idle && map.begin(depth.timestamp, eye, forward)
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
                    if (sample && lens != null) {
                        report.sample(map.sample)
                        fusion.offer { target ->
                            lens.copyTo(target, lensPose, frame, cpu)
                            val raw = frame.rawDepth()
                            val log = capture.depthLog
                            if (log.wants(frame.timestamp)) log.add(frame.timestamp, target, raw)
                            if (raw != null) target.prefer(raw.mm, raw.confidence)
                        }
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
            updateSurface(seconds)
            mesh.draw(vp, seconds, gain, gaps)
            if (now >= nextUpdate) {
                plan = survey.snapshot(map.marks)
                val measured = centerLevel(map.marks, view)
                if (measured != null) survey.confirmDirection()
                val center = measured ?: if (lens?.hasCenter == true) CoverageLevel.MISSING else null
                if (center != centerLevel) centerSince = now
                centerLevel = center
            }
        }
        return when {
            capture.writeFailed -> R.string.save_failed
            paused -> {
                centerSince = now
                R.string.paused
            }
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

/** Raw depth is measured only, with gaps. Not every device or frame has it. */
private fun Frame.rawDepth(): DepthLog.Raw? = try {
    acquireRawDepthImage16Bits().use { depth ->
        acquireRawDepthConfidenceImage().use { sure ->
            val plane = depth.planes[0]
            val trust = sure.planes[0]
            val data = trust.buffer
            DepthLog.Raw(
                ShortArray(depth.width * depth.height).also(DepthGrid(depth.width, depth.height, plane.buffer, plane.rowStride, plane.pixelStride)::copyTo),
                ByteArray(sure.width * sure.height) { data[data.position() + it / sure.width * trust.rowStride + it % sure.width * trust.pixelStride] },
            )
        }
    }
} catch (_: NotYetAvailableException) { null }
catch (_: ResourceExhaustedException) { null }

/** Depth uses the native texture axes. Only drawing uses the display rotation. */
private class Lens(intrinsics: CameraIntrinsics, val grid: DepthGrid) {
    private val size = intrinsics.imageDimensions
    private val focal = intrinsics.focalLength
    private val centre = intrinsics.principalPoint

    val k = CameraIntrinsicsData(
        grid.width, grid.height,
        focal[0] * grid.width / size[0], focal[1] * grid.height / size[1],
        centre[0] * grid.width / size[0], centre[1] * grid.height / size[1],
    )
    val hasCenter get() = grid.mm(grid.width / 2, grid.height / 2) in 300..6000

    fun copyTo(target: DepthFrame, pose: LensPose, frame: Frame, cpu: Image?) {
        target.resize(grid.width, grid.height)
        target.k = k
        target.pose = pose
        grid.copyTo(target.mm)
        if (cpu == null) return
        val axes = FloatArray(6)
        frame.transformCoordinates2d(
            Coordinates2d.TEXTURE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            Coordinates2d.IMAGE_PIXELS, axes,
        )
        val (luma, u, v) = cpu.planes.map { Channel(it.buffer, it.rowStride, it.pixelStride) }
        val colors = CameraColor(cpu.width, cpu.height, axes, luma, u, v)
        // The fusion looks at every second pixel and needs far fewer colors than distances.
        for (y in 0 until grid.height step 4) for (x in 0 until grid.width step 4) {
            target.rgb[y * grid.width + x] = colors.sample((x + .5f) / grid.width, (y + .5f) / grid.height)
        }
    }
}
