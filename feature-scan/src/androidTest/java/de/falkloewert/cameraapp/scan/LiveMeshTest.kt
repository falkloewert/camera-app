package de.falkloewert.cameraapp.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix as BitmapMatrix
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveMeshTest {
    private val k = CameraIntrinsicsData(160, 90, 120f, 120f, 80f, 45f)
    private val origin = Point(0f, 0f, 0f)
    private val arguments get() = InstrumentationRegistry.getArguments()

    /** What the camera at [pose] measures of a room given as distance along each pixel's ray. */
    private fun frame(pose: LensPose, z: (Float, Float) -> Float) = DepthFrame().also {
        it.resize(160, 90)
        it.k = k
        it.pose = pose
        for (v in 0 until 90) for (u in 0 until 160) {
            it.mm[v * 160 + u] = (z((u + .5f - 80) / 120, (45 - v - .5f) / 120) * 1000).toInt().toShort()
        }
    }

    private fun aim(x: Float) = LensPose(origin.copy(x = x), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))

    private class Scene(val map: CoverageMap = CoverageMap(), val fusion: ScanFusion = ScanFusion()) {
        val levels = HashMap<Long, Float>()
        fun snapshot(seconds: Float) = MeshSnapshot().also { out ->
            for ((key, mark) in map.entries) levels[key] = mark.level.light
            fusion.snapshot(out, seconds, { levels[it] ?: 0f }) { change ->
                levels[change.key] = map.apply(change)?.level?.light ?: 0f
            }
        }
        /** Until all light has arrived. */
        fun settle(): MeshSnapshot {
            repeat(4) { snapshot(1f) }
            return snapshot(1f)
        }
        fun photo(id: Int, pose: LensPose, frame: DepthFrame) {
            val data = ByteBuffer.allocate(frame.mm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(frame.mm) }
            val depth = MiniDepth.fromDepthGrid(DepthGrid(frame.width, frame.height, data, frame.width * 2, 2), frame.k)
            map.coverage.onPhotoKept(CoveragePhoto(id, pose, frame.k, depth), null, map.marks)
        }
    }

    private fun LiveMesh.picture(mesh: MeshSnapshot, shift: Float, paused: Boolean = false, at: Float = 1f): IntArray {
        upload(mesh, 0f)
        val projection = FloatArray(16)
        val view = FloatArray(16)
        val vp = FloatArray(16)
        Matrix.frustumM(projection, 0, -.05f, .05f, -.05f, .05f, .1f, 10f)
        Matrix.setIdentityM(view, 0)
        Matrix.translateM(view, 0, -shift, 0f, 0f)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        glViewport(0, 0, 512, 512)
        // The camera is blue-green. The surface may change its brightness, never its color.
        glClearColor(0f, .8f, .4f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        if (paused) draw(vp, at, 1f, 1f) else draw(vp, at)
        assertEquals(GL_NO_ERROR, glGetError())
        val pixels = ByteBuffer.allocateDirect(512 * 512 * 4).order(ByteOrder.BIG_ENDIAN)
        glReadPixels(0, 0, 512, 512, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        return IntArray(512 * 512).also { pixels.asIntBuffer().get(it) }
    }

    /** Green between the wires around a point, from 0 to 1. */
    private fun IntArray.green(x: Int, y: Int): Float {
        val values = (-12..12).flatMap { dy -> (-12..12).map { this[(y + dy) * 512 + x + it] ushr 16 and 255 } }
        return values.sorted()[values.size / 4] / 255f
    }

    @Test fun roomBrightensEvenlyWithPhotosAndKeepsItsPlace() = withGl(512, 512) {
        val scene = Scene()
        // A wall on the left and in the middle. On the right there is nothing yet.
        fun wall(x: Float) = frame(aim(x)) { u, _ -> if (x + u * 2f < .35f) 2f else 0f }
        repeat(20) { scene.fusion.integrate(wall(it * .02f - .2f)) }
        val mesh = LiveMesh().apply { resize(512, 512) }
        // Measured but not photographed: dark, only the wires show.
        val dark = mesh.picture(scene.settle(), 0f)
        assertEquals(.224f, dark.green(120, 256), .02f)
        assertTrue((0 until 512).any { (dark[256 * 512 + it] ushr 24) > 15 })
        scene.photo(0, aim(0f), wall(0f))
        assertEquals(.528f, mesh.picture(scene.settle(), 0f).green(200, 256), .02f)
        scene.photo(1, aim(-.4f), wall(-.4f))
        scene.photo(2, aim(.4f), wall(.4f))
        val full = mesh.picture(scene.settle(), 0f)
        // No bubbles, seams or patches: the same light all over the finished wall.
        for (x in 170..250 step 10) for (y in 200..320 step 20) assertEquals("$x $y", .8f, full.green(x, y), .02f)
        assertEquals(.224f, full.green(460, 256), .02f)
        // One step to the right: its edge moves to the left by the same distance in the room.
        fun edge(picture: IntArray) = (100..500).first { picture.green(it, 256) < .4f }
        assertEquals(edge(full) - .3f * 256 / 2 * 2, edge(mesh.picture(scene.settle(), .3f)).toFloat(), 8f)
    }

    /** The first photo comes before any depth: its part of the room lights up at once, softly, and the surface takes over. */
    @Test fun firstPhotoLightsUpWithoutASurface() = withGl(512, 512) {
        val mesh = LiveMesh().apply { resize(512, 512) }
        val nothing = MeshSnapshot()
        assertEquals(.224f, mesh.picture(nothing, 0f).green(256, 256), .02f)
        mesh.photos(listOf(CoveragePhoto(0, aim(0f), k, null)), 0f)
        val lit = mesh.picture(nothing, 0f)
        // As bright as a surface with one photo. Its picture ends at row 448.
        assertEquals(.528f, lit.green(256, 256), .02f)
        assertEquals(.224f, lit.green(256, 480), .02f)
        // No hard line: from row to row the light changes only a little.
        val column = (12..499).map { lit.green(256, it) }
        assertTrue(column.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < .02f })
        // The surface arrives without that photo's light. Nothing gets darker, until it takes over.
        val scene = Scene()
        repeat(20) { scene.fusion.integrate(frame(aim(it * .02f - .2f)) { _, _ -> 2f }) }
        assertEquals(.528f, mesh.picture(scene.settle(), 0f).green(256, 256), .02f)
        mesh.releasePhotos(1f)
        val half = mesh.picture(scene.settle(), 0f, at = 2.5f).green(256, 256)
        assertTrue("$half", half > .25f && half <= .53f)
        assertEquals(.224f, mesh.picture(scene.settle(), 0f, at = 4.1f).green(256, 256), .02f)
    }

    @Test fun unphotographedObjectHidesTheFinishedWallBehindIt() = withGl(512, 512) {
        val fusion = ScanFusion()
        repeat(40) { i ->
            val x = i * .01f - .2f
            fusion.integrate(frame(aim(x)) { u, v ->
                if (kotlin.math.abs(x + u * 1.2f) < .25f && kotlin.math.abs(v * 1.2f) < .25f) 1.2f else 2.4f
            })
        }
        // Only the wall has its photos.
        val wall = HashSet<Long>()
        val out = MeshSnapshot()
        repeat(3) {
            fusion.snapshot(out, 1f, { if (it in wall) 1f else 0f }) { c -> if ((c.point?.z ?: 0f) < -2f) wall.add(c.key) }
        }
        val picture = LiveMesh().apply { resize(512, 512) }.picture(out, 0f)
        assertEquals(.224f, picture.green(256, 256), .02f)
        assertEquals(.8f, picture.green(440, 256), .02f)
    }

    /** Paused, the camera stays fully visible. Yellow lies only where photos are missing, fainter where one more viewpoint is. */
    @Test fun pauseTintsWhatNeedsPhotosAndLeavesTheRestAlone() = withGl(512, 512) {
        val scene = Scene()
        fun wall(x: Float) = frame(aim(x)) { u, _ -> if (x + u * 2f < .35f) 2f else 0f }
        repeat(20) { scene.fusion.integrate(wall(it * .02f - .2f)) }
        val mesh = LiveMesh().apply { resize(512, 512) }
        // The camera has no red. All red comes from the tint.
        fun red(picture: IntArray, x: Int) = (-12..12).map { picture[256 * 512 + x + it] ushr 24 }.sorted()[6]
        val none = red(mesh.picture(scene.settle(), 0f, true), 200)
        scene.photo(0, aim(0f), wall(0f))
        val few = red(mesh.picture(scene.settle(), 0f, true), 200)
        scene.photo(1, aim(-.4f), wall(-.4f))
        scene.photo(2, aim(.4f), wall(.4f))
        val done = mesh.picture(scene.settle(), 0f, true)
        assertEquals(153, none, 8)
        assertEquals(77, few, 8)
        assertTrue("${red(done, 200)}", red(done, 200) < 20)
        assertEquals(.8f, done.green(200, 256), .02f)
        // Not measured at all counts as missing too, or it would look finished.
        assertEquals(153, red(done, 460), 8)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) = assertEquals(expected.toFloat(), actual.toFloat(), tolerance.toFloat())

    private fun room(pose: LensPose, wall: Float, height: Float) = frame(pose) { u, v ->
        val dx = u * pose.right.x + v * pose.up.x - pose.back.x
        val dy = u * pose.right.y + v * pose.up.y - pose.back.y
        val dz = u * pose.right.z + v * pose.up.z - pose.back.z
        fun hit(eye: Float, d: Float, at: Float) = if (d > 0) (at - eye) / d else if (d < 0) (-at - eye) / d else 99f
        minOf(hit(pose.eye.x, dx, wall), hit(pose.eye.z, dz, wall), hit(pose.eye.y, dy, height))
    }

    /** Optional timing on the phone: the four walls of a large room, without camera, tracking or private data. */
    @Test fun measureLiveMeshWhenRequested() {
        if (arguments.getString("timeMesh") != "true") return
        val scene = Scene()
        val fuse = ArrayList<Long>()
        val extract = ArrayList<Long>()
        repeat(240) { i ->
            val axes = ScanPose(Point(.3f * kotlin.math.sin(i * .2f), 0f, .3f * kotlin.math.cos(i * .2f)), i * .0525f, .5f * kotlin.math.sin(i * .11f))
            val back = axes.forward.let { Point(-it.x, -it.y, -it.z) }
            val pose = LensPose(axes.eye, axes.right, axes.up, back)
            val depth = room(pose, 3f, 1.4f)
            for (p in depth.mm.indices) depth.mm[p] = (depth.mm[p] + (p * 37 % 41 - 20)).toShort()
            var start = System.nanoTime()
            scene.fusion.integrate(depth)
            fuse += System.nanoTime() - start
            if (i % 2 == 0 && scene.map.coverage.count < MAX_CAPTURE_FRAMES) scene.photo(i, pose, depth)
            if (i % 5 == 0) {
                start = System.nanoTime()
                scene.snapshot(.25f)
                extract += System.nanoTime() - start
            }
        }
        val mesh = scene.settle()
        val times = drawTimes(mesh)
        fun List<Long>.ms(share: Double) = "%.1f".format(sorted()[(size * share).toInt()] / 1e6)
        status("mesh", "vertices=${scene.fusion.vertexCount} blocks=${scene.fusion.blockCount} patches=${scene.map.marks.size} " +
            "integrateMs=${fuse.ms(.5)}/${fuse.ms(.95)} snapshotMs=${extract.ms(.5)}/${extract.ms(.95)} drawMs=${times.ms(.5)}/${times.ms(.95)}")
        assertTrue(scene.fusion.vertexCount > 20_000)
    }

    private fun drawTimes(snapshot: MeshSnapshot) = withGl(1080, 2160) {
        val mesh = LiveMesh().apply { resize(1080, 2160) }
        val projection = FloatArray(16)
        Matrix.frustumM(projection, 0, -.035f, .035f, -.07f, .07f, .1f, 30f)
        val view = FloatArray(16)
        val vp = FloatArray(16)
        glViewport(0, 0, 1080, 2160)
        val times = ArrayList<Long>()
        // The emulator draws in software: -e frames 5
        repeat(arguments.getString("frames")?.toInt() ?: 140) { i ->
            val start = System.nanoTime()
            // As in a scan, about every fifteenth picture brings a new mesh.
            if (i % 15 == 0) mesh.upload(snapshot, 0f)
            Matrix.setRotateM(view, 0, i * .5f, 0f, 1f, 0f)
            Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
            glClear(GL_COLOR_BUFFER_BIT)
            mesh.draw(vp, 1f)
            glFinish()
            times += System.nanoTime() - start
        }
        assertEquals(GL_NO_ERROR, glGetError())
        times.drop(times.size / 7)
    }

    private fun status(key: String, text: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, text) })

    /**
     * Opt-in: replays a scan folder, -e replay <path below files>. It needs depth.bin.gz, transforms.json and
     * images. Leaves replay-<n>.jpg beside them, the photo as the viewfinder would show it at that moment, and
     * replay-paused-<n>.jpg, the same with the scan paused.
     */
    @Test fun replayScanWhenRequested() {
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, arguments.getString("replay") ?: return)
        val views = arguments.getString("views")?.split(',')?.map { it.toInt() } ?: listOf(10, 40, 80, 120)
        val depth = GZIPInputStream(File(folder, "depth.bin.gz").inputStream().buffered()).use { read(DataInputStream(it)) }
        val shots = JSONObject(File(folder, "transforms.json").readText()).getJSONArray("frames").let { list ->
            List(list.length()) { list.getJSONObject(it) }.sortedBy { it.getString("file_path") }
        }
        val poses = shots.map { it.pose() }
        // The photos carry no time. Each belongs to the depth image taken closest to it.
        val moments = poses.indices.groupBy { i -> depth.indices.minBy { CaptureSelector.combinedDistance(depth[it].pose, poses[i]) } }
        val scene = Scene()
        var clock = 0L
        depth.forEachIndexed { i, frame ->
            val start = System.nanoTime()
            scene.fusion.integrate(frame)
            clock += System.nanoTime() - start
            val due = moments[i].orEmpty()
            for (shot in due) scene.photo(shot, poses[shot], frame)
            if (i % 2 == 0) scene.snapshot(.25f)
            for (shot in due) {
                if (shot !in views) continue
                repeat(3) { scene.snapshot(.35f) }
                val mesh = scene.snapshot(.35f)
                val lit = scene.map.marks.count { it.level != CoverageLevel.MISSING }
                status("view$shot", "depth image $i, lit patches $lit")
                val early = scene.map.coverage.photos.takeIf { lit < LIT_PATCHES }.orEmpty()
                for (paused in listOf(false, true)) {
                    val out = File(folder, if (paused) "replay-paused-$shot.jpg" else "replay-$shot.jpg")
                    draw(out, File(folder, shots[shot].getString("file_path")), shots[shot], poses[shot], mesh, early, paused)
                }
            }
        }
        status("replay", "frames=${depth.size} integrateMs=${clock / 1_000_000 / depth.size} vertices=${scene.fusion.vertexCount} " +
            "blocks=${scene.fusion.blockCount} patches=${scene.map.marks.size} levels=${scene.map.marks.groupingBy { it.level }.eachCount()}")
    }

    private fun JSONObject.pose(): LensPose {
        val m = getJSONArray("transform_matrix")
        fun column(i: Int) = Point(m.at(0, i), m.at(1, i), m.at(2, i))
        return LensPose(column(3), column(0), column(1), column(2))
    }

    private fun JSONArray.at(row: Int, column: Int) = getJSONArray(row).getDouble(column).toFloat()

    private fun read(input: DataInputStream): List<DepthFrame> {
        val frames = ArrayList<DepthFrame>()
        try {
            while (true) {
                val w = input.readInt()
                val h = input.readInt()
                fun point() = Point(input.readFloat(), input.readFloat(), input.readFloat())
                val frame = DepthFrame().apply {
                    resize(w, h)
                    k = CameraIntrinsicsData(w, h, input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())
                    pose = LensPose(point(), point(), point(), point())
                }
                val data = ByteArray(w * h * 2).also(input::readFully)
                ByteBuffer.wrap(data).asShortBuffer().get(frame.mm)
                if (input.readBoolean()) {
                    input.readFully(data)
                    val raw = ShortArray(w * h).also { ByteBuffer.wrap(data).asShortBuffer().get(it) }
                    frame.prefer(raw, ByteArray(w * h).also(input::readFully))
                }
                frames += frame
            }
        } catch (_: EOFException) {
            return frames // Also when the scan was cut off.
        }
    }

    private fun draw(out: File, photo: File, shot: JSONObject, pose: LensPose, snapshot: MeshSnapshot, early: List<CoveragePhoto>, paused: Boolean) {
        val picture = BitmapFactory.decodeFile(photo.path)
        val w = picture.width
        val h = picture.height
        withGl(w, h) {
            val background = glProgram("""
                #version 300 es
                out vec2 uv;
                void main() {
                    uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    gl_Position = vec4(uv * 2. - 1., 0., 1.);
                }
            """, """
                #version 300 es
                precision highp float;
                in vec2 uv;
                uniform sampler2D photo;
                out vec4 frag;
                void main() { frag = texture(photo, vec2(uv.x, 1. - uv.y)); }
            """)
            val mesh = LiveMesh().apply { resize(w, h) }
            mesh.upload(snapshot, 0f)
            if (early.isNotEmpty()) mesh.photos(early, 0f)
            val texture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, texture)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, picture, 0)
            glViewport(0, 0, w, h)
            glUseProgram(background)
            glDrawArrays(GL_TRIANGLES, 0, 3)
            val fx = shot.getDouble("fl_x").toFloat()
            val fy = shot.getDouble("fl_y").toFloat()
            val cx = shot.getDouble("cx").toFloat()
            val cy = shot.getDouble("cy").toFloat()
            val projection = FloatArray(16)
            Matrix.frustumM(projection, 0, -cx / fx * .1f, (w - cx) / fx * .1f, (cy - h) / fy * .1f, cy / fy * .1f, .1f, 30f)
            val world = floatArrayOf(pose.right.x, pose.right.y, pose.right.z, 0f, pose.up.x, pose.up.y, pose.up.z, 0f,
                pose.back.x, pose.back.y, pose.back.z, 0f, pose.eye.x, pose.eye.y, pose.eye.z, 1f)
            val view = FloatArray(16)
            check(Matrix.invertM(view, 0, world, 0))
            val vp = FloatArray(16)
            Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
            if (paused) mesh.draw(vp, 1f, 1f, 1f) else mesh.draw(vp, 1f)
            assertEquals(GL_NO_ERROR, glGetError())
            save(out, w, h, 90f) // Upright as held.
        }
    }

    /** The first row of OpenGL is the lowest. */
    private fun save(out: File, w: Int, h: Int, turn: Float) {
        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
        val upright = BitmapMatrix().apply { postScale(1f, -1f); postRotate(turn) }
        out.outputStream().use { Bitmap.createBitmap(result, 0, 0, w, h, upright, true).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }
}
