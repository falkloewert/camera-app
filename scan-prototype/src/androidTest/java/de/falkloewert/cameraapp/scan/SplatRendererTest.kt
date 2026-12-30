package de.falkloewert.cameraapp.scan

import android.graphics.Bitmap
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES30.*
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.ln
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Draws without a window, so it also runs with the screen locked. */
@RunWith(AndroidJUnit4::class)
class SplatRendererTest {
    private fun file(vararg splats: FloatArray): ByteArray {
        val names = "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2".split(' ') + List(9) { "f_rest_$it" }
        val header = "ply\nformat binary_little_endian 1.0\nelement vertex ${splats.size}\n" +
            names.joinToString("") { "property float $it\n" } + "end_header\n"
        val body = ByteBuffer.allocate(splats.size * names.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        splats.forEach { s -> s.forEach(body::putFloat) }
        return header.toByteArray() + body.array()
    }

    /** Opacity one half. [slope] makes red depend on the horizontal viewing direction. */
    private fun splat(x: Float, z: Float, size: List<Float>, rgb: List<Float>, slope: Float = 0f) =
        floatArrayOf(x, 0f, z, ln(size[0]), ln(size[1]), ln(size[2]), 0f, 1f, 0f, 0f, 0f) +
            rgb.map { (it - .5f) / .2820948f } + floatArrayOf(0f, 0f, slope, 0f, 0f, 0f, 0f, 0f, 0f)

    private fun <T> offscreen(width: Int, height: Int, cloud: SplatCloud, start: RoomPose, block: SplatRenderer.(draw: (RoomPose) -> IntArray) -> T): T {
        return withGl(width, height) {
            renderSplats(width, height, cloud, start, block)
        }
    }

    private fun <T> withGl(width: Int, height: Int, block: () -> T): T {
        val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(eglInitialize(display, IntArray(2), 0, IntArray(2), 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val attributes = intArrayOf(
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_DEPTH_SIZE, 16,
            EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL_NONE,
        )
        check(eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        val context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        val surface = eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE), 0)
        check(eglMakeCurrent(display, surface, surface, context))
        try {
            return block()
        } finally {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            eglDestroySurface(display, surface)
            eglDestroyContext(display, context)
        }
    }

    @Test fun liveTilesFollowCameraAndRespectDepthAndPhotoFrames() = withGl(256, 256) {
        val map = RoomMap()
        val mesh = LiveMesh().apply { resize(256, 256) }
        val k = CameraIntrinsicsData(32, 18, 24f, 24f, 16f, 9f)
        val depth = MiniDepth(1, 1, shortArrayOf(2000), k)
        val origin = Point(0f, 0f, 0f)
        val wall = Point(0f, 0f, -2f, 0xff0000)
        fun add(id: Int, x: Float, z: Float = 0f) {
            val pose = LensPose(Point(x, 0f, z), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
            map.coverage.onPhotoKept(CoveragePhoto(id, pose, k, depth), null, map.marks)
        }
        map.begin(1, origin)
        map.observe(wall, 0f) { wall.rgb }
        map.begin(2, origin.copy(x = .08f))
        map.observe(wall, 0f) { wall.rgb }
        val projection = FloatArray(16)
        android.opengl.Matrix.frustumM(projection, 0, -.05f, .05f, -.05f, .05f, .1f, 10f)
        fun draw(shift: Float = 0f, mm: Int = 2000): IntArray {
            val view = FloatArray(16)
            android.opengl.Matrix.setIdentityM(view, 0)
            android.opengl.Matrix.translateM(view, 0, -shift, 0f, 0f)
            val vp = FloatArray(16)
            android.opengl.Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
            val data = ByteBuffer.allocateDirect(2).order(ByteOrder.nativeOrder())
            data.putShort(0, mm.toShort())
            glViewport(0, 0, 256, 256)
            // The camera is blue-green. The saved wall is red and must never paint over it.
            glClearColor(0f, .8f, .4f, 1f)
            glClear(GL_COLOR_BUFFER_BIT)
            mesh.draw(map, vp, view, 1f, DepthGrid(1, 1, data, 2, 2), k)
            assertEquals(GL_NO_ERROR, glGetError())
            val row = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.BIG_ENDIAN)
            glReadPixels(0, 128, 256, 1, GL_RGBA, GL_UNSIGNED_BYTE, row)
            return IntArray(256).also { row.asIntBuffer().get(it) }
        }
        fun assertDark(pixel: Int) = assertColor(0f, .144f, .072f, pixel)
        assertDark(draw()[128])
        add(0, 0f)
        assertColor(0f, .448f, .224f, draw()[128])
        add(1, -.4f)
        add(2, .4f)
        assertColor(0f, .8f, .4f, draw()[128])
        val moved = draw(.25f)
        assertColor(0f, .8f, .4f, moved[96])
        assertDark(moved[128])
        assertDark(draw(mm = 1000)[128])
        add(3, .25f, -1f)
        assertTrue(draw().slice(177..207).any { (it ushr 24) > 30 })
        draw(mm = 500).forEach { assertDark(it) }
    }

    @Test fun overlappingPatchesRevealOneContinuousWallAndLeaveGapDark() = withGl(256, 256) {
        val map = RoomMap()
        val mesh = LiveMesh().apply { resize(256, 256) }
        val k = CameraIntrinsicsData(32, 18, 24f, 24f, 16f, 9f)
        val depth = MiniDepth(1, 1, shortArrayOf(2000), k)
        val origin = Point(0f, 0f, 0f)
        repeat(2) { pass ->
            map.begin(1L + pass, origin.copy(x = pass * .08f))
            for (i in -6..6) {
                if (i in -1..1) continue
                // Deliberately stagger depth so overlap order differs across the wall.
                map.observe(Point(.1f * i, 0f, -2f + .02f * (i and 1)), 0f)
            }
        }
        val pose = LensPose(origin, Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
        map.coverage.onPhotoKept(CoveragePhoto(0, pose, k, depth), null, map.marks)
        val view = FloatArray(16)
        val vp = FloatArray(16)
        android.opengl.Matrix.setIdentityM(view, 0)
        android.opengl.Matrix.frustumM(vp, 0, -.05f, .05f, -.05f, .05f, .1f, 10f)
        glViewport(0, 0, 256, 256)
        glClearColor(.8f, .4f, .2f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        mesh.draw(map, vp, view, 1f, null, null)
        val pixels = ByteBuffer.allocateDirect(256 * 10 * 4).order(ByteOrder.BIG_ENDIAN)
        glReadPixels(0, 123, 256, 10, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        assertEquals(GL_NO_ERROR, glGetError())
        // Away from the one-pixel wire there must be no seams, even at depth changes.
        for (x in 55..98) assertColor(.448f, .224f, .112f, pixels.getInt(x * 4))
        for (x in 158..201) assertColor(.448f, .224f, .112f, pixels.getInt(x * 4))
        assertColor(.144f, .072f, .036f, pixels.getInt(128 * 4))
        val wireRows = (0..9).count { (pixels.getInt((it * 256 + 74) * 4) ushr 24) > 125 }
        assertEquals(1, wireRows)
    }

    /** Optional device timing of just the mesh pass. No camera, tracking, disk or private data. */
    @Test fun measureLiveMeshWhenRequested() {
        if (InstrumentationRegistry.getArguments().getString("timeMesh") != "true") return
        val map = RoomMap()
        val origin = Point(0f, 0f, 0f)
        val up = Point(0f, 1f, 0f)
        val k = CameraIntrinsicsData(160, 90, 120f, 120f, 80f, 45f)
        val depth = MiniDepth(1, 1, shortArrayOf(5000), k)
        repeat(2) { pass ->
            map.begin(1L + pass, origin.copy(x = pass * .08f))
            for (side in 0..3) {
                val axes = RoomPose(origin, side * Math.PI.toFloat() / 2, 0f)
                val n = axes.shift(0f, 0f, -1f).eye
                for (i in -39..39) for (j in -22..22) {
                    map.observe(axes.shift(i * .1f, j * .1f, 4f).eye, 0f, { n }) { 0x8597bc }
                }
            }
        }
        repeat(150) { i ->
            val axes = RoomPose(origin, (i % 4) * Math.PI.toFloat() / 2, 0f)
            val pose = LensPose(axes.shift((i / 4 % 7 - 3) * .55f, 0f, 0f).eye,
                axes.right, up, axes.shift(0f, 0f, -1f).eye)
            map.coverage.onPhotoKept(CoveragePhoto(i, pose, k, depth), null, map.marks)
        }
        val tiles = map.marks.count { it.level != CoverageLevel.MISSING }
        check(tiles > 3000)
        withGl(1080, 2160) {
            val mesh = LiveMesh().apply { resize(1080, 2160) }
            val projection = FloatArray(16)
            android.opengl.Matrix.frustumM(projection, 0, -.035f, .035f, -.07f, .07f, .1f, 30f)
            val view = FloatArray(16)
            val vp = FloatArray(16)
            val buf = ByteBuffer.allocateDirect(160 * 90 * 2).order(ByteOrder.nativeOrder())
            repeat(160 * 90) { buf.putShort(it * 2, 5000) }
            val grid = DepthGrid(160, 90, buf, 320, 2)
            glViewport(0, 0, 1080, 2160)
            val times = LongArray(120)
            repeat(140) { i ->
                val start = System.nanoTime()
                android.opengl.Matrix.setRotateM(view, 0, i * .5f, 0f, 1f, 0f)
                android.opengl.Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
                glClear(GL_COLOR_BUFFER_BIT)
                mesh.draw(map, vp, view, 1f, grid, k)
                glFinish()
                if (i >= 20) times[i - 20] = System.nanoTime() - start
            }
            assertEquals(GL_NO_ERROR, glGetError())
            times.sort()
            val stats = "tiles=$tiles frames=150 p50us=${times[60]/1000} p95us=${times[114]/1000}"
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("mesh", stats) })
        }
    }

    private fun <T> renderSplats(width: Int, height: Int, cloud: SplatCloud, start: RoomPose, block: SplatRenderer.(draw: (RoomPose) -> IntArray) -> T): T {
        val sorted = Semaphore(0)
        val renderer = SplatRenderer(cloud, start) { sorted.release() }
        try {
            renderer.onSurfaceCreated(null, null)
            renderer.onSurfaceChanged(null, width, height)
            renderer.onDrawFrame(null)
            assertTrue(sorted.tryAcquire(10, TimeUnit.SECONDS))
            return renderer.block { pose ->
                renderer.pose = pose
                renderer.onDrawFrame(null)
                assertEquals(GL_NO_ERROR, glGetError())
                val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.BIG_ENDIAN)
                glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
                IntArray(width * height).also { pixels.asIntBuffer().get(it) }
            }
        } finally {
            renderer.close()
        }
    }

    private fun assertColor(red: Float, green: Float, blue: Float, rgba: Int) {
        val found = List(3) { (rgba ushr (24 - 8 * it) and 255) / 255f }
        listOf(red, green, blue).zip(found).forEach { (a, b) -> assertEquals("$found", a, b, .02f) }
    }

    @Test fun blendsFlatColoredSplatsInDepthOrder() {
        val size = 200
        val flat = listOf(.4f, .1f, .001f)
        // The nearer one comes first in the file, so an unsorted picture would be wrong.
        val cloud = SplatCloud.read(file(
            splat(0f, -2f, flat, listOf(1f, .2f, 0f)),
            splat(0f, -3f, flat, listOf(0f, .4f, 1f)),
            splat(3f, -3f, flat, listOf(.5f, .5f, .5f), slope = .5f),
        ).inputStream())
        val front = RoomPose(Point(0f, 0f, 0f), 0f, 0f)
        offscreen(size, size, cloud, front) { draw ->
            fun IntArray.at(x: Int, y: Int) = this[(size / 2 + y) * size + size / 2 + x]
            val picture = draw(front)
            // Half of the near color, a quarter of the far one. Every pixel is half a step off the center.
            assertColor(.5f, .2f, .25f, picture.at(0, 0))
            // One standard deviation of the near one to the right and up: ellipses lie flat, wider than high.
            val near = focalLength(size, size) / 2
            val right = Math.round(.4f * near)
            val alpha = .5f * exp(-.5f)
            assertEquals(alpha, (picture.at(right, 0) ushr 24) / 255f, .03f)
            assertEquals(alpha, (picture.at(0, Math.round(.1f * near)) ushr 24) / 255f, .04f)
            assertEquals(0, picture.at(0, Math.round(.45f * near)) ushr 8)
            // Coarser while moving, but the same picture.
            moving = true
            assertColor(.5f, .2f, .25f, draw(front).at(0, 0))
            moving = false
            // Seen at 45 degrees, x is .707: red changes by -.4886 * .707 * slope, then half of it shows.
            val aside = draw(front.turn(-Math.PI.toFloat() / 4, 0f)).at(0, 0)
            assertColor((.5f - .4886f * .7071f * .5f) / 2, .25f, .25f, aside)
        }
    }

    /** Opt-in: draws files/room.ply on this device, leaves a picture and logs the time per frame. */
    @Test fun drawRoomWhenRequested() {
        val arguments = InstrumentationRegistry.getArguments()
        if (arguments.getString("drawRoom") != "true") return
        // The emulator draws in software and needs seconds per frame: -e frames 1
        val frames = arguments.getString("frames")?.toInt() ?: 40
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val before = System.nanoTime()
        val cloud = File(files, "room.ply").inputStream().use(SplatCloud::read)
        Log.i("SplatRendererTest", "read ${cloud.count} splats in ${(System.nanoTime() - before) / 1_000_000} ms")
        val start = cloud.entrance
        val width = 900
        val height = 1760
        offscreen(width, height, cloud, start) { draw ->
            draw(start)
            repeat(4) { side ->
                val pose = start.turn(side * Math.PI.toFloat() / 2, 0f)
                draw(pose)
                Thread.sleep(500) // The order for this direction arrives with the next frame.
                val picture = draw(pose)
                val rows = IntArray(picture.size) { i ->
                    val rgba = picture[(height - 1 - i / width) * width + i % width]
                    (rgba ushr 8) or 0xff000000.toInt()
                }
                File(files, "room-$side.jpg").outputStream().use {
                    Bitmap.createBitmap(rows, width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
                }
                for (quick in listOf(false, true)) {
                    moving = quick
                    val begin = System.nanoTime()
                    // A slow step sideways while turning: colors and order change all the time.
                    repeat(frames) {
                        this.pose = pose.walk(it * .005f, 0f, 0f).turn(it * .01f, 0f)
                        onDrawFrame(null)
                        glFinish()
                    }
                    Log.i("SplatRendererTest", "side $side moving=$quick: ${(System.nanoTime() - begin) / 1_000_000 / frames} ms per frame")
                }
                moving = false
            }
        }
    }
}
