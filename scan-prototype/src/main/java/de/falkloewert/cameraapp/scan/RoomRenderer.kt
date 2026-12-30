package de.falkloewert.cameraapp.scan

import android.media.Image
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import com.google.ar.core.*
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal data class Guide(
    val count: Int = 0,
    val hint: Int = R.string.starting,
    val plan: FloorPlan? = null,
    val views: Int = 0,
)

/** All AR and map operations run on the GL thread. The activity reads the result only after onPause. */
internal class RoomRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    private val density: Float,
    private val style: () -> OverlayStyle,
    private val publish: (Guide) -> Unit,
    private val failure: () -> Unit,
    private val capture: CaptureRecorder,
) : GLSurfaceView.Renderer {
    private lateinit var preview: CameraPreview
    private lateinit var overlay: CoverageOverlayGl
    private val map = RoomMap()
    private val coverage = CoverageTracker()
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
    private var lastGrowth = 0L
    private var previous: Point? = null
    private var lost = false
    private var lastCenterLevel: CoverageLevel? = CoverageLevel.MISSING
    private var centerSinceMs = 0L
    private var lastSectorCoverage: Pair<Int, Int> = 0 to 0

    fun elapsedMs(): Long = SystemClock.elapsedRealtime() - start

    fun report(reason: String) = report.summary(
        if (lost) "lost" else reason, elapsedMs(), map.marks.size, survey,
    ) + capture.diagnostics()

    fun result() = map.marks.map { it.point }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        preview = CameraPreview()
        session.setCameraTextureName(preview.texture)
        overlay = CoverageOverlayGl(density)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) = guarded {
        glViewport(0, 0, w, h)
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
        cameraFeed(frame, now)
        val hint = measure(frame, now)
        if (now >= nextUpdate) {
            nextUpdate = now + 200
            publish(
                Guide(
                    count = map.marks.size,
                    hint = hint,
                    plan = survey.snapshot(map.marks, lastSectorCoverage),
                    views = capture.count,
                ),
            )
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
            survey.interrupt()
            overlay.reset()
            lost = true
            return R.string.restart
        }
        if (camera.trackingState != TrackingState.TRACKING ||
            anchor?.trackingState == TrackingState.PAUSED) {
            if (fresh) report.untracked++
            survey.interrupt()
            map.interrupt()
            overlay.reset()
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
            survey.interrupt()
            overlay.reset()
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
        val canEvict: (CapturedFrame) -> Boolean = { candidate ->
            coverage.canEvictWithoutDegrading(candidate.id, map.marks)
        }
        val wantCapture = fresh && capture.wants(frame.timestamp, lensPose, canEvict)
        val seconds = (now - start) * .001f
        val depth = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) { null }
        var capturedThisFrame = false
        // Copy a compact 32x18 depth snapshot BEFORE depth.use closes so both capture paths have it.
        var miniDepth: MiniDepth? = null
        depth.use {
            if (depth == null) {
                if (fresh) report.missingDepth++
            } else {
                val plane = depth.planes[0]
                val grid = DepthGrid(depth.width, depth.height, plane.buffer, plane.rowStride, plane.pixelStride)
                val lens = Lens(camera.textureIntrinsics, grid)
                if (wantCapture) {
                    miniDepth = MiniDepth.fromDepthGrid(grid)
                }
                if (map.begin(depth.timestamp, eye, forward, frame.timestamp)) {
                    val before = map.totalAdded
                    val sample = lens.sample(
                        frame, pose, map, coverage, seconds,
                        if (wantCapture) capture else null,
                        lensPose,
                        camera.imageIntrinsics,
                        miniDepth,
                        canEvict,
                    )
                    capturedThisFrame = wantCapture
                    if (sample.centralHits >= 3) survey.confirmDirection()
                    val added = map.totalAdded - before
                    if (added > 0) lastGrowth = now
                    report.sample(map.sample, now - start, sample.valid, added)
                } else if (fresh) {
                    if (depth.timestamp <= lastDepth) report.repeatedDepth++ else report.stationary++
                }
                lastDepth = depth.timestamp
                overlay.draw(frame, pose, grid, lens.fx, lens.fy, lens.cx, lens.cy, coverage, style(), now)
            }
        }
        if (wantCapture && !capturedThisFrame) {
            try {
                frame.acquireCameraImage().use { cpu ->
                    if (frame.matches(cpu.timestamp, 35_000_000L)) {
                        capture.tryCapture(
                            frame.timestamp, lensPose, cpu, camera.imageIntrinsics, miniDepth, canEvict,
                        )?.let { kept ->
                            coverage.onPhotoKept(
                                CoveragePhoto(kept.frame.id, kept.frame.pose, kept.frame.intrinsics, miniDepth),
                                kept.evicted?.id,
                                map.marks,
                            )
                        }
                    }
                }
            } catch (_: NotYetAvailableException) {
            } catch (_: ResourceExhaustedException) {
            }
        }

        val centerLvl = if (depth == null) null else overlay.centerLevel
        if (centerLvl != lastCenterLevel) {
            lastCenterLevel = centerLvl
            centerSinceMs = now
        }
        val centerDwellMs = if (centerSinceMs == 0L) 0L else now - centerSinceMs
        if (now >= nextUpdate) {
            lastSectorCoverage = coverage.sectorCoverage(eye, survey.c, survey.s, map.marks)
        }
        val recentBlurry = capture.lastBlurryNs > 0L && (frame.timestamp - capture.lastBlurryNs) in 0L..1_500_000_000L
        return survey.coverageHint(
            elapsed = now - trackingStart,
            centerLevel = centerLvl,
            centerDwellMs = centerDwellMs,
            movingTooFast = capture.isMovingTooFast,
            recentBlurry = recentBlurry,
            budgetLocked = capture.budgetLocked,
            enoughMask = lastSectorCoverage.second,
        )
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
    val fx = focal[0] * grid.width / size[0]
    val fy = focal[1] * grid.height / size[1]
    val cx = centre[0] * grid.width / size[0]
    val cy = centre[1] * grid.height / size[1]

    data class Sample(val valid: Boolean, val centralHits: Int)

    fun sample(
        frame: Frame,
        pose: Pose,
        map: RoomMap,
        coverage: CoverageTracker,
        seconds: Float,
        capture: CaptureRecorder? = null,
        capturePose: LensPose? = null,
        imageIntrinsics: CameraIntrinsics? = null,
        miniDepth: MiniDepth? = null,
        canEvict: (CapturedFrame) -> Boolean = { true },
    ): Sample {
        // Share one camera image between map colors and photo capture, then release it.
        var image: Image? = null
        val cpuImage by lazy(LazyThreadSafetyMode.NONE) {
            try {
                frame.acquireCameraImage().also { image = it }
            } catch (_: NotYetAvailableException) { null }
            catch (_: ResourceExhaustedException) { null }
        }
        val colors by lazy(LazyThreadSafetyMode.NONE) {
            val cpu = cpuImage ?: return@lazy null
            val axes = FloatArray(6)
            frame.transformCoordinates2d(
                Coordinates2d.TEXTURE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
                Coordinates2d.IMAGE_PIXELS, axes,
            )
            val (y, u, v) = cpu.planes.map { Channel(it.buffer, it.rowStride, it.pixelStride) }
            CameraColor(cpu.width, cpu.height, axes, y, u, v)
        }
        try {
            if (capture != null && capturePose != null && imageIntrinsics != null) {
                cpuImage?.let { cpu ->
                    if (frame.matches(cpu.timestamp, 35_000_000L)) {
                        capture.tryCapture(
                            frame.timestamp, capturePose, cpu, imageIntrinsics, miniDepth, canEvict,
                        )?.let { kept ->
                            coverage.onPhotoKept(
                                CoveragePhoto(kept.frame.id, kept.frame.pose, kept.frame.intrinsics, miniDepth),
                                kept.evicted?.id,
                                map.marks,
                            )
                        }
                    }
                }
            }
            return sampleDepth(pose, map, coverage, seconds) { x, y ->
                colors?.sample((x + .5f) / grid.width, (y + .5f) / grid.height) ?: 0xffffff
            }
        } finally {
            image?.close()
        }
    }

    private fun sampleDepth(
        pose: Pose,
        map: RoomMap,
        coverage: CoverageTracker,
        seconds: Float,
        color: (Int, Int) -> Int,
    ): Sample {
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
            val confirmed = map.observe(Point(world[0], world[1], world[2]), seconds) { color(x, y) }
            map.lastAddedMark?.let { coverage.onPointAdded(it) }
            if (map.thinned) coverage.pruneDeletedMarks(map.marks)
            if (confirmed && kotlin.math.abs(ray[0]) < .12f * z && kotlin.math.abs(ray[1]) < .12f * z) hits++
            found = true
        }
        return Sample(found, hits)
    }
}
