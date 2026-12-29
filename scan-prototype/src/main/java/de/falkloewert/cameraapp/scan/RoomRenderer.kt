package de.falkloewert.cameraapp.scan

import android.media.Image
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.*
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal data class Guide(val count: Int = 0, val hint: Int = R.string.starting, val plan: FloorPlan? = null, val views: Int = 0)

/** All AR and map operations run on the GL thread. The activity reads the result only after onPause. */
internal class RoomRenderer(
    private val session: Session,
    private val rotation: () -> Int,
    private val density: Float,
    private val publish: (Guide) -> Unit,
    private val failure: () -> Unit,
    private val capture: CaptureRecorder? = null,
) : GLSurfaceView.Renderer {
    private lateinit var preview: CameraPreview
    private lateinit var dots: Dots
    private val map = RoomMap()
    private val frames = Keyframes()
    val views get() = frames.views.toList()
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

    fun elapsedMs(): Long = SystemClock.elapsedRealtime() - start

    fun report(reason: String) = report.summary(
        if (lost) "lost" else reason, elapsedMs(), map.marks.size, survey,
    ) + (capture?.diagnostics() ?: "captureAttempts=${frames.attempts} aligned=${frames.aligned} accepted=${frames.views.size}\n")

    fun result() = map.marks.map { it.point }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        preview = CameraPreview()
        session.setCameraTextureName(preview.texture)
        dots = Dots(density)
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
            publish(Guide(map.marks.size, hint, survey.snapshot(map.marks), capture?.count ?: frames.views.size))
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
            lost = true
            return R.string.restart
        }
        if (camera.trackingState != TrackingState.TRACKING ||
            anchor?.trackingState == TrackingState.PAUSED) {
            if (fresh) report.untracked++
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
        if (fresh) capture?.trackMotion(frame.timestamp, lensPose)
        val wantCapture = fresh && capture?.wants(frame.timestamp, lensPose) == true
        val seconds = (now - start) * .001f
        val depth = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) { null }
        val displayPose = relative.compose(camera.displayOrientedPose)
        var capturedThisFrame = false
        depth.use {
            if (depth == null) {
                dots.draw(map, camera, displayPose, seconds)
                if (fresh) report.missingDepth++
            } else {
                val plane = depth.planes[0]
                val grid = DepthGrid(depth.width, depth.height, plane.buffer, plane.rowStride, plane.pixelStride)
                val lens = Lens(camera.textureIntrinsics, grid)
                if (map.begin(depth.timestamp, eye, forward, frame.timestamp)) {
                    val before = map.totalAdded
                    val snapshot = if (capture == null && fresh && frame.matches(depth.timestamp, 50_000_000L)) {
                        lensPose.takeIf { frames.wants(frame.timestamp, it) }
                    } else null
                    val sample = lens.sample(
                        frame, pose, map, seconds, snapshot, frames,
                        if (wantCapture) capture else null, lensPose, camera.imageIntrinsics,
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
                dots.draw(map, camera, displayPose, seconds, lens, pose.inverse())
            }
        }
        if (wantCapture && !capturedThisFrame) {
            try {
                frame.acquireCameraImage().use { cpu ->
                    if (frame.matches(cpu.timestamp, 35_000_000L)) {
                        capture?.tryCapture(frame.timestamp, lensPose, cpu, camera.imageIntrinsics)
                    }
                }
            } catch (_: NotYetAvailableException) {
            } catch (_: ResourceExhaustedException) {
            }
        }
        val hint = survey.hint(now - trackingStart, now - maxOf(lastGrowth, trackingStart), map.marks.isNotEmpty())
        return if (capture != null) {
            hint
        } else when {
            hint == R.string.level -> hint
            frames.views.size == MAX_VIEWS -> R.string.finish
            frames.views.size >= 12 -> R.string.ready
            frames.views.size < MIN_VIEWS && now - trackingStart > 4500 -> R.string.offset
            hint == R.string.left_gap || hint == R.string.right_gap || hint == R.string.next_area -> R.string.corner
            else -> hint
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

    data class Sample(val valid: Boolean, val centralHits: Int)

    private fun capture(colors: CameraColor, pose: LensPose): Keyframe {
        val w = 288
        val h = (w * grid.height / grid.width).coerceIn(1, 288)
        val rgb = IntArray(w * h)
        val depth = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val u = (x + .5f) / w
            val v = (y + .5f) / h
            val i = y * w + x
            rgb[i] = colors.sample(u, v)
            val col = (u * grid.width).toInt()
            val row = (v * grid.height).toInt()
            if (col in 1 until grid.width - 1 && row in 1 until grid.height - 1) {
                depth[i] = .001f * grid.surface(col, row)
            }
        }
        return Keyframe(pose, w, h, fx * w / grid.width, fy * h / grid.height,
            cx * w / grid.width, cy * h / grid.height, rgb, depth)
    }

    fun sample(
        frame: Frame,
        pose: Pose,
        map: RoomMap,
        seconds: Float,
        snapshot: LensPose?,
        frames: Keyframes,
        capture: CaptureRecorder? = null,
        capturePose: LensPose? = null,
        imageIntrinsics: CameraIntrinsics? = null,
    ): Sample {
        // Share one camera image between map colors, keyframe capture and high-res capture, then release it.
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
                        capture.tryCapture(frame.timestamp, capturePose, cpu, imageIntrinsics)
                    }
                }
            }
            if (snapshot != null) colors?.let {
                if (frame.matches(checkNotNull(image).timestamp, 35_000_000L)) frames.add(capture(it, snapshot))
            }
            return sampleDepth(pose, map, seconds) { x, y ->
                colors?.sample((x + .5f) / grid.width, (y + .5f) / grid.height) ?: 0xffffff
            }
        } finally {
            image?.close()
        }
    }

    private fun sampleDepth(pose: Pose, map: RoomMap, seconds: Float, color: (Int, Int) -> Int): Sample {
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
            if (confirmed && kotlin.math.abs(ray[0]) < .12f * z && kotlin.math.abs(ray[1]) < .12f * z) hits++
            found = true
        }
        return Sample(found, hits)
    }

    fun visible(ray: FloatArray): Boolean {
        val z = -ray[2]
        if (z < .2f) return false
        val x = (cx + ray[0] * fx / z).toInt()
        val y = (cy - ray[1] * fy / z).toInt()
        if (x !in 0 until grid.width || y !in 0 until grid.height) return false
        val mm = grid.mm(x, y)
        return mm == 0 || z * 1000 <= mm + 180
    }
}

private class Dots(private val density: Float) {
    private val program = glProgram("""
        attribute vec4 point;
        uniform mat4 vp;
        uniform float now;
        uniform float diameter;
        varying mediump float alpha;
        void main() {
            gl_Position = vp * vec4(point.xyz, 1.);
            gl_PointSize = diameter;
            alpha = .74 * smoothstep(0., .22, now - point.w);
        }
    """, """
        precision mediump float;
        varying mediump float alpha;
        void main() {
            float r = length(gl_PointCoord - .5);
            gl_FragColor = vec4(vec3(1. - smoothstep(.26, .38, r)), alpha * (1. - smoothstep(.38, .5, r)));
        }
    """)
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val vertices = floats(POINT_BUDGET * 4)
    private val ray = FloatArray(3)
    private val nativeView = FloatArray(16)

    fun draw(map: RoomMap, camera: Camera, eye: Pose, seconds: Float, lens: Lens? = null, inverse: Pose? = null) {
        if (map.marks.isEmpty()) return
        camera.getProjectionMatrix(projection, 0, .1f, 30f)
        eye.inverse().toMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        vertices.clear()
        inverse?.toMatrix(nativeView, 0)
        for ((p, born) in map.marks) {
            if (lens != null && inverse != null) {
                for (i in 0..2) {
                    ray[i] = nativeView[i] * p.x + nativeView[i + 4] * p.y +
                        nativeView[i + 8] * p.z + nativeView[i + 12]
                }
                if (!lens.visible(ray)) continue
            }
            vertices.put(p.x).put(p.y).put(p.z).put(born)
        }
        val count = vertices.position() / 4
        vertices.rewind()
        glUseProgram(program)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glDisableVertexAttribArray(1)
        glEnableVertexAttribArray(0)
        glUniformMatrix4fv(glGetUniformLocation(program, "vp"), 1, false, vp, 0)
        glUniform1f(glGetUniformLocation(program, "now"), seconds)
        glUniform1f(glGetUniformLocation(program, "diameter"), 3.5f * density)
        glVertexAttribPointer(0, 4, GL_FLOAT, false, 0, vertices)
        glDrawArrays(GL_POINTS, 0, count)
        glDisable(GL_BLEND)
    }
}
