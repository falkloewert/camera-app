package de.falkloewert.cameraapp.v2.sweep

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.io.File

/**
 * Test tool for the free sweep panorama (#268), debug build only. No mode of the app. Start, watch the picture grow,
 * stop, then keep or delete it.
 *
 * For speed tests over adb: `--ez auto true --ei ms 3000 --ei w 2560 --ei h 1920 --ez jpeg true --ei threads 4`.
 * Without a camera: `--es replay <folder>` joins the upright pictures in `files/<folder>` the same way.
 */
@SuppressLint("SetTextI18n")
class SweepActivity : ComponentActivity(), SurfaceHolder.Callback {
    private lateinit var setup: SweepSetup
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var surface: SurfaceView
    private var roomForCamera = 0
    private var roomForResult = 0
    private lateinit var delete: Button
    private lateinit var galleryButton: Button
    private lateinit var gallery: SweepGallery
    private lateinit var picture: SweepView
    private var recorder: SweepRecorder? = null
    /** The finished recording that waits for Keep or Delete. */
    private var finished: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val default = SweepSetup()
        val auto = intent.getBooleanExtra("auto", false)
        setup = default.copy(
            size = Size(intent.getIntExtra("w", default.size.width), intent.getIntExtra("h", default.size.height)),
            cameraJpeg = intent.getBooleanExtra("jpeg", default.cameraJpeg),
            front = intent.getBooleanExtra("front", default.front),
            threads = intent.getIntExtra("threads", default.threads),
            maxExposureNs = intent.getIntExtra("us", (default.maxExposureNs / 1000).toInt()) * 1000L,
            maxMs = intent.getIntExtra("ms", default.maxMs.toInt()).toLong(),
            keep = !auto,
        )
        val dp = resources.displayMetrics.density
        surface = SurfaceView(this).apply { holder.addCallback(this@SweepActivity) }
        surface.holder.setFixedSize(1440, 1080)
        picture = SweepView(this)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            text = "Opening camera…"
        }
        button = Button(this).apply {
            text = "Start"
            textSize = 24f
            isEnabled = false
            setOnClickListener { toggle() }
        }
        delete = Button(this).apply {
            text = "Delete"
            textSize = 20f
            visibility = View.GONE
            setOnClickListener { decide(keep = false) }
        }
        galleryButton = Button(this).apply {
            text = "Gallery"
            textSize = 20f
            setOnClickListener { gallery.open() }
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            fun cell(button: Button): LinearLayout.LayoutParams =
                LinearLayout.LayoutParams(0, (80 * dp).toInt(), 1f).apply {
                    marginStart = (4 * dp).toInt()
                    marginEnd = (4 * dp).toInt()
                }
            addView(galleryButton, cell(galleryButton))
            addView(delete, cell(delete))
            addView(button, cell(button))
        }
        gallery = SweepGallery(this, filesDir)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (gallery.back()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
        val small = (150 * dp).toInt()
        val below = (176 * dp).toInt()
        roomForCamera = below + small * 4 / 3 + (8 * dp).toInt()
        roomForResult = below
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(small, small * 4 / 3, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = below })
            addView(status, FrameLayout.LayoutParams(-1, (48 * dp).toInt(), Gravity.BOTTOM).apply { bottomMargin = (124 * dp).toInt() })
            addView(buttons, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (40 * dp).toInt() })
            // Last, so the result covers the camera view. Hiding that one would close the camera.
            addView(picture, FrameLayout.LayoutParams(-1, -1).apply { topMargin = (48 * dp).toInt(); bottomMargin = roomForCamera })
            addView(gallery.root, FrameLayout.LayoutParams(-1, -1))
        })
        intent.getStringExtra("replay")?.let(::replay)
    }

    override fun onDestroy() {
        if (::gallery.isInitialized) gallery.dispose()
        super.onDestroy()
    }

    private fun toggle() {
        if (finished != null) return decide(keep = true)
        val recorder = recorder ?: return
        button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (recorder.running) recorder.stop() else recorder.start()
    }

    private fun leaveRoom(bottom: Int) {
        picture.layoutParams = (picture.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = bottom }
    }

    private fun decide(keep: Boolean) {
        if (!keep) finished?.deleteRecursively()
        finished = null
        picture.result = null
        picture.painter = null
        leaveRoom(roomForCamera)
        delete.visibility = View.GONE
        button.text = "Start"
        status.text = if (keep) "Kept" else "Deleted"
    }

    private fun showResult(text: String, dir: File?, result: Bitmap?) {
        finished = dir
        leaveRoom(roomForResult)
        picture.result = result
        status.text = text
        button.text = "Keep"
        delete.visibility = View.VISIBLE
        button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    private fun replay(folder: String) = Thread {
        var painter: SweepPainter? = null
        var ms = 0L
        val files = File(filesDir, folder).also { it.mkdirs() }.listFiles().orEmpty().filter { it.name.matches(Regex("\\d+\\.jpg")) }.sorted()
        for ((i, file) in files.withIndex()) {
            val raw = BitmapFactory.decodeFile(file.path)
            val frame = Bitmap.createScaledBitmap(raw, 768, 768 * raw.height / raw.width, true)
            val pixels = IntArray(frame.width * frame.height).also { frame.getPixels(it, 0, frame.width, 0, 0, frame.width, frame.height) }
            val live = painter ?: SweepPainter(frame.width, frame.height).also { painter = it; runOnUiThread { picture.painter = it } }
            val began = SystemClock.elapsedRealtime()
            live.add(i * 33_333_333L, frame, SweepFrames.gray(pixels, frame.width, frame.height), null)
            ms += SystemClock.elapsedRealtime() - began
        }
        val result = painter?.result()
        result?.let { File(filesDir, "$folder/result.jpg").outputStream().use { out -> it.compress(Bitmap.CompressFormat.JPEG, 95, out) } }
        File(filesDir, "$folder/way.csv").writeText(painter?.way.toString())
        val text = "${painter?.pictures} of ${files.size} pictures, ${ms / files.size.coerceAtLeast(1)} ms each: ${painter?.times()}"
        android.util.Log.i("Sweep", "replay $folder: $text, ${result?.width}x${result?.height}")
        runOnUiThread { showResult(text, null, result) }
    }.start()

    override fun surfaceCreated(holder: SurfaceHolder) = Unit
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (recorder != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Allow the camera in Falks Kamera Dev first"
            return
        }
        recorder = SweepRecorder(this, setup, holder.surface,
            onState = { runOnUiThread { status.text = it } },
            onReady = {
                runOnUiThread {
                    status.text = "Tap Start, then move the phone"
                    button.isEnabled = true
                    // Exposure and focus settle first.
                    if (intent.getBooleanExtra("auto", false)) button.postDelayed({ recorder?.start() }, 1500)
                }
            },
            onStarted = {
                runOnUiThread {
                    picture.painter = it
                    button.text = "Stop"
                }
            },
            onDone = { text, dir, result -> runOnUiThread { showResult(text, dir, result) } },
        ).also { it.open() }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        recorder?.close()
        recorder = null
        button.isEnabled = false
        button.text = "Start"
        // Left in the middle of a sweep: what was recorded so far stays on the phone.
        if (finished == null) picture.painter = null
    }
}
