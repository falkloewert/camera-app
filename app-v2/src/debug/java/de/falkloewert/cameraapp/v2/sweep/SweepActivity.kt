package de.falkloewert.cameraapp.v2.sweep

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Test tool for the free sweep panorama (#268), debug build only: one button, start and stop. No mode of the app.
 *
 * For speed tests over adb: `--ez auto true --ei ms 3000 --ei w 2560 --ei h 1920 --ez jpeg true --ei threads 4`.
 */
@SuppressLint("SetTextI18n")
class SweepActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var setup: SweepSetup
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var surface: SurfaceView
    private var recorder: SweepRecorder? = null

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
        val width = resources.displayMetrics.widthPixels
        surface = SurfaceView(this).apply { holder.addCallback(this@SweepActivity) }
        surface.holder.setFixedSize(1440, 1080)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            text = "Opening camera…"
        }
        button = Button(this).apply {
            text = "Start"
            textSize = 24f
            isEnabled = false
            setOnClickListener { toggle() }
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(width, width * 4 / 3, Gravity.TOP).apply { topMargin = (90 * dp).toInt() })
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (160 * dp).toInt() })
            addView(button, FrameLayout.LayoutParams((220 * dp).toInt(), (88 * dp).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = (56 * dp).toInt() })
        })
    }

    private fun toggle() {
        val recorder = recorder ?: return
        button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (recorder.running) recorder.stop() else {
            recorder.start()
            button.text = "Stop"
        }
    }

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
                    status.text = "Ready"
                    button.isEnabled = true
                    // Exposure and focus settle first.
                    if (intent.getBooleanExtra("auto", false)) button.postDelayed({ recorder?.start() }, 1500)
                }
            },
            onDone = {
                runOnUiThread {
                    status.text = it
                    button.text = "Start"
                    button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
            },
        ).also { it.open() }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        recorder?.close()
        recorder = null
        button.isEnabled = false
        button.text = "Start"
        status.visibility = View.VISIBLE
    }
}
