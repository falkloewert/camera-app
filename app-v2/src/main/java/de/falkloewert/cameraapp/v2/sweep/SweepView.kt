package de.falkloewert.cameraapp.v2.sweep

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Shows the sweep while it grows, and afterwards the [result], which can be moved and enlarged with the fingers. */
@SuppressLint("ViewConstructor")
internal class SweepView(context: Context) : View(context) {
    var painter: SweepPainter? = null
        set(value) { field = value; seen.setEmpty(); invalidate() }
    var result: Bitmap? = null
        set(value) { field = value; touch.reset(); invalidate() }

    private val seen = RectF()
    private val touch = Matrix()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * resources.displayMetrics.density }

    private fun fit(of: RectF) = Matrix().apply {
        setRectToRect(of, RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.CENTER)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        result?.let {
            canvas.drawBitmap(it, fit(RectF(0f, 0f, it.width.toFloat(), it.height.toFloat())).apply { postConcat(touch) }, smooth)
            return
        }
        val painter = painter ?: return
        synchronized(painter.lock) {
            val bitmap = painter.show.bitmap ?: return@synchronized
            val toBitmap = painter.show.toBitmap()
            val inSweep = Matrix().also(toBitmap::invert)
            val goal = painter.show.painted().also(inSweep::mapRect)
            // The picture shrinks softly instead of jumping when it grows.
            if (seen.isEmpty) seen.set(goal) else {
                seen.left += (goal.left - seen.left) * EASE
                seen.top += (goal.top - seen.top) * EASE
                seen.right += (goal.right - seen.right) * EASE
                seen.bottom += (goal.bottom - seen.bottom) * EASE
            }
            val place = fit(seen)
            canvas.drawBitmap(bitmap, inSweep.apply { postConcat(place) }, smooth)
            val p = painter.outline.copyOf().also(place::mapPoints)
            line.color = if (painter.moving) Color.WHITE else Color.GRAY
            canvas.drawPath(Path().apply { moveTo(p[0], p[1]); for (i in 2..6 step 2) lineTo(p[i], p[i + 1]); close() }, line)
        }
        postInvalidateOnAnimation()
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector) = true.also { touch.postScale(d.scaleFactor, d.scaleFactor, d.focusX, d.focusY) }
    })
    private var fingers = 0
    private var x = 0f
    private var y = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (result == null) return false
        pinch.onTouchEvent(event)
        val mx = (0 until event.pointerCount).sumOf { event.getX(it).toDouble() }.toFloat() / event.pointerCount
        val my = (0 until event.pointerCount).sumOf { event.getY(it).toDouble() }.toFloat() / event.pointerCount
        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == fingers) touch.postTranslate(mx - x, my - y)
        fingers = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) 0 else event.pointerCount
        x = mx; y = my
        invalidate()
        return true
    }

    private companion object { const val EASE = 0.15f }
}
