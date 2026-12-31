package de.falkloewert.cameraapp.scan

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val HOST = "https://scan.local"
private const val SECONDS = 8f
/** Radians per second. */
private const val TURN = .5f

/** Opt-in (#463): the browser's viewer in a WebView against the app's own, same room, same path, on the screen. */
class ViewerSpeedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val folder = File(instrumentation.targetContext.filesDir, "viewer")

    private fun status(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("viewer", text) })

    private fun show(make: (Activity) -> View, use: (ActivityScenario<ComponentActivity>) -> Unit) =
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                it.window.attributes = it.window.attributes.apply { preferredRefreshRate = 120f }
                it.setContentView(make(it))
            }
            use(scenario)
        }

    private fun picture(scenario: ActivityScenario<ComponentActivity>, name: String, surface: () -> GLSurfaceView?) {
        val done = CountDownLatch(1)
        scenario.onActivity {
            val view = it.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val save = PixelCopy.OnPixelCopyFinishedListener { result ->
                if (result == PixelCopy.SUCCESS) File(folder, name).outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                done.countDown()
            }
            val handler = Handler(Looper.getMainLooper())
            surface()?.let { s -> PixelCopy.request(s, bitmap, save, handler) } ?: PixelCopy.request(it.window, bitmap, save, handler)
        }
        done.await(5, TimeUnit.SECONDS)
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun webViewerWhenRequested() {
        val quality = arguments.getString("web") ?: return
        val answers = LinkedBlockingQueue<String>()
        lateinit var web: WebView
        val started = SystemClock.elapsedRealtime()
        show({ activity ->
            WebView(activity).also {
                web = it
                it.settings.javaScriptEnabled = true
                it.settings.domStorageEnabled = true
                it.addJavascriptInterface(object {
                    @JavascriptInterface fun say(text: String) = answers.add(text)
                }, "host")
                it.webViewClient = object : WebViewClient() {
                    // Earlier the script would still run in the empty page before this one.
                    override fun onPageFinished(view: WebView, url: String) = view.evaluateJavascript(
                        "(function wait(){const b=window.bench,e=document.getElementById('load');" +
                            "if(b&&b.mesh())host.say('ready splats='+b.splats+' withoutMeshMs='+Math.round(b.loaded));" +
                            "else if(e&&e.textContent.startsWith('Error'))host.say(e.textContent);else setTimeout(wait,50)})()", null)

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val path = request.url.path.orEmpty()
                        return when {
                            path == "/" -> WebResourceResponse("text/html", "utf-8",
                                File(folder, "viewer.html").readText().replace("__Q__", quality).byteInputStream())
                            path.startsWith("/api/") -> WebResourceResponse("application/json", "utf-8", ByteArrayInputStream("""{"variants":[]}""".toByteArray()))
                            path.endsWith(".bin") -> WebResourceResponse("application/octet-stream", null, File(folder, "$quality/${path.substringAfterLast('/')}").inputStream())
                            else -> WebResourceResponse("text/plain", "utf-8", 404, "None", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }
                    }
                }
                it.loadUrl("$HOST/")
            }
        }) { scenario ->
            fun run(script: String) = scenario.onActivity { web.evaluateJavascript(script, null) }
            fun answer(seconds: Long) = checkNotNull(answers.poll(seconds, TimeUnit.SECONDS)) { "No answer from the page" }
            val ready = answer(60)
            status("web $quality $ready withMeshMs=${SystemClock.elapsedRealtime() - started}")
            assertTrue(ready, ready.startsWith("ready"))
            SystemClock.sleep(1500)
            for (longest in listOf(1600, 1100)) for ((name, layers) in listOf("mesh+splats" to "true,true", "splats" to "false,true", "mesh" to "true,false")) {
                run("window.longest=$longest;bench.layers($layers);bench.run($SECONDS,$TURN,t=>host.say(t))")
                val result = answer(60)
                status("web $quality $name longest=$longest $result")
                if (longest == 1600) picture(scenario, "web-$quality-$name.jpg") { null }
            }
        }
    }

    @Test fun ownViewerWhenRequested() {
        val quality = arguments.getString("own") ?: return
        val started = SystemClock.elapsedRealtime()
        val cloud = File(folder, "$quality/room.ply").inputStream().use(SplatCloud::read)
        val read = SystemClock.elapsedRealtime() - started
        val start = cloud.entrance
        val renderer = SplatRenderer(cloud, start) {}
        val times = ArrayList<Long>()
        var path = 0L
        var ready = 0L
        val done = CountDownLatch(1)
        lateinit var surface: GLSurfaceView
        show({ activity ->
            GLSurfaceView(activity).also {
                surface = it
                it.setEGLContextClientVersion(3)
                it.setEGLConfigChooser(8, 8, 8, 0, 0, 0)
                it.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                    // As in RoomView.
                    val scale = min(1f, 900f / min(right - left, bottom - top).coerceAtLeast(1))
                    it.holder.setFixedSize(((right - left) * scale).toInt(), ((bottom - top) * scale).toInt())
                }
                it.setRenderer(object : GLSurfaceView.Renderer {
                    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = renderer.onSurfaceCreated(gl, config)
                    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) = renderer.onSurfaceChanged(gl, w, h)
                    override fun onDrawFrame(gl: GL10?) {
                        val now = System.nanoTime()
                        if (ready == 0L) ready = SystemClock.elapsedRealtime() - started
                        if (path == 0L && SystemClock.elapsedRealtime() - started > ready + 2500) path = now
                        if (path != 0L) {
                            val at = (now - path) / 1e9f
                            if (at < SECONDS) {
                                times += now
                                renderer.moving = true
                                renderer.pose = start.copy(
                                    eye = Point(start.eye.x + .15f * sin(at), start.eye.y, start.eye.z + .15f * cos(at) - .15f),
                                    yaw = start.yaw - at * TURN,
                                )
                            } else {
                                renderer.moving = false
                                done.countDown()
                            }
                        }
                        renderer.onDrawFrame(gl)
                    }
                })
            }
        }) { scenario ->
            assertTrue(done.await(60, TimeUnit.SECONDS))
            SystemClock.sleep(300)
            picture(scenario, "own-$quality.jpg") { surface }
            val steps = times.zipWithNext { a, b -> (b - a) / 1e6 }.sorted()
            fun ms(share: Double) = "%.1f".format(java.util.Locale.ROOT, steps[(steps.size * share).toInt()])
            status("own $quality splats=${cloud.count} readMs=$read firstFrameMs=$ready fps=${"%.1f".format(java.util.Locale.ROOT, 1000 / steps.average())} median=${ms(.5)} p95=${ms(.95)} worst=${ms(.999)}")
            scenario.onActivity { surface.onPause() }
            renderer.close()
        }
        assertEquals(0, done.count)
    }
}
