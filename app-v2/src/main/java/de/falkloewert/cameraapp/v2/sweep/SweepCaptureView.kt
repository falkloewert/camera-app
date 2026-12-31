package de.falkloewert.cameraapp.v2.sweep

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout

/** The camera preview and growing sweep picture inside the app's viewfinder; owns the Camera2 session. */
@SuppressLint("ViewConstructor")
internal class SweepCaptureView(
    context: Context,
    private val setup: SweepSetup,
    private val onChanged: (SweepCaptureState, String?) -> Unit,
) : FrameLayout(context), SurfaceHolder.Callback {
    private val surface = SurfaceView(context).apply { holder.setFixedSize(1440, 1080) }
    private val picture = SweepView(context).apply { visibility = GONE }
    private var recorder: SweepRecorder? = null
    var state = SweepCaptureState.OPENING
        private set

    init {
        setBackgroundColor(Color.BLACK)
        addView(surface, LayoutParams(-1, -1))
        addView(picture, LayoutParams(-1, -1))
        surface.holder.addCallback(this)
    }

    private fun set(newState: SweepCaptureState, message: String? = null) {
        if (state != newState) {
            state = newState
            onChanged(newState, message)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (recorder != null) return
        val opened = SweepRecorder(
            context, setup, holder.surface,
            onState = { text -> if (text == "No movement") post { onChanged(state, text) } },
            onReady = { post { if (state == SweepCaptureState.OPENING) set(SweepCaptureState.READY) } },
            onStarted = { painter ->
                post {
                    picture.result = null
                    picture.painter = painter
                    picture.visibility = VISIBLE
                }
            },
            onDone = { text, dir, result ->
                post {
                    if (dir == null || result == null) {
                        picture.painter = null
                        picture.result = null
                        picture.visibility = GONE
                        set(SweepCaptureState.READY, if (text == "No movement") context.getString(de.falkloewert.cameraapp.v2.R.string.sweep_no_movement) else null)
                    } else {
                        picture.painter = null
                        picture.result = result
                        picture.visibility = VISIBLE
                        set(SweepCaptureState.RESULT)
                    }
                }
            },
        )
        recorder = opened
        opened.open()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        recorder?.close()
        recorder = null
        if (state != SweepCaptureState.CLOSED) set(SweepCaptureState.CLOSED)
    }

    fun start() {
        if (state == SweepCaptureState.RESULT) {
            picture.result = null
            picture.painter = null
            picture.visibility = GONE
            set(SweepCaptureState.READY)
        }
        if (state == SweepCaptureState.READY) {
            recorder?.start()
            set(SweepCaptureState.RECORDING)
        }
    }

    fun stop() {
        if (state != SweepCaptureState.RECORDING) return
        recorder?.stop()
        set(SweepCaptureState.FINISHING)
    }

    fun cancel() {
        if (state != SweepCaptureState.RECORDING) return
        recorder?.cancel()
        picture.painter = null
        picture.result = null
        picture.visibility = GONE
        set(SweepCaptureState.READY)
    }

    /** App goes to the background while a sweep runs: finish and keep what was taken. */
    fun rescue() {
        if (state == SweepCaptureState.RECORDING) stop()
    }

    fun close() {
        recorder?.close()
        recorder = null
    }
}

internal enum class SweepCaptureState { OPENING, READY, RECORDING, FINISHING, RESULT, CLOSED }
