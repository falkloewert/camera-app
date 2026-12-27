package de.falkloewert.cameraapp.v2.sweep

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import java.util.concurrent.CompletableFuture
import java.util.stream.IntStream
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin

/** A picture that grows where it is painted. Beyond [maxPixels] it goes on at half the resolution. */
internal class GrowingPicture(private var scale: Float, private val maxPixels: Int) {
    var bitmap: Bitmap? = null
        private set
    /** What [bitmap] shows, in sweep pixels. */
    private val area = RectF()
    /** The painted part of [area]. */
    private val used = RectF()

    fun paint(frame: Bitmap, place: Matrix, part: Path?) {
        val box = RectF(0f, 0f, frame.width.toFloat(), frame.height.toFloat()).also(place::mapRect)
        used.union(box)
        makeRoom(box)
        val onto = checkNotNull(bitmap)
        val rows = RectF(box).also(toBitmap()::mapRect)
        val top = floor(rows.top).toInt()
        val high = ceil(rows.bottom).toInt() - top
        // Four strips at once. They share no pixel, so they do not get in each other's way.
        IntStream.range(0, 4).parallel().forEach { strip ->
            val canvas = Canvas(onto)
            canvas.clipRect(0, top + strip * high / 4, onto.width, top + (strip + 1) * high / 4)
            canvas.concat(toBitmap())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (part == null) canvas.drawBitmap(frame, place, paint) else {
                canvas.concat(place)
                paint.shader = BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                canvas.drawPath(part, paint)
            }
        }
    }

    /** From sweep pixels to pixels of [bitmap]. */
    fun toBitmap() = Matrix().apply { setTranslate(-area.left, -area.top); postScale(scale, scale) }

    /** The painted part in pixels of [bitmap]. */
    fun painted() = RectF(used).also(toBitmap()::mapRect)

    fun cropped(): Bitmap? = bitmap?.let {
        val r = painted()
        val x = floor(r.left).toInt().coerceIn(0, it.width - 1)
        val y = floor(r.top).toInt().coerceIn(0, it.height - 1)
        Bitmap.createBitmap(it, x, y, ceil(r.width()).toInt().coerceIn(1, it.width - x), ceil(r.height()).toInt().coerceIn(1, it.height - y))
    }

    private fun makeRoom(box: RectF) {
        val old = bitmap
        if (old != null && area.contains(box)) return
        val before = toBitmap()
        // Room for a while in the direction the view goes.
        val next = RectF(used)
        if (old != null) {
            val more = 1.5f * maxOf(box.width(), box.height())
            if (box.left < area.left) next.left -= more
            if (box.right > area.right) next.right += more
            if (box.top < area.top) next.top -= more
            if (box.bottom > area.bottom) next.bottom += more
        }
        fun fits() = next.width() * scale * next.height() * scale <= maxPixels && maxOf(next.width(), next.height()) * scale <= MAX_SIDE
        while (!fits()) scale /= 2
        val back = Matrix().also(before::invert)
        area.set(next)
        val grown = Bitmap.createBitmap(ceil(next.width() * scale).toInt(), ceil(next.height() * scale).toInt(), Bitmap.Config.ARGB_8888)
        if (old != null) Canvas(grown).drawBitmap(old, back.apply { postConcat(toBitmap()) }, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap = grown
    }

    private companion object { const val MAX_SIDE = 8000 }
}

/**
 * Builds the sweep while the phone moves: a slit stands in the middle of the view, across the way. Behind it the
 * picture stays as it was, ahead of it lies the latest view. Used from one thread, [show] may be read under [lock].
 */
internal class SweepPainter(private val width: Int, private val height: Int) {
    val lock = Any()
    val show = GrowingPicture(480f / width, 2_000_000)
    private val whole = GrowingPicture(1f, 20_000_000)
    /** The outline of the latest view, in sweep pixels. */
    @Volatile var outline: FloatArray = floatArrayOf()
        private set
    @Volatile var pictures = 0
        private set
    @Volatile var movedAt = 0L
        private set
    val moving get() = gate.moving
    private var motionNs = 0L
    private var showNs = 0L
    private var wholeNs = 0L
    /** Where the time goes, per used picture. */
    fun times() = "motion %.1f, screen %.1f, full %.1f ms".format(motionNs / 1e6 / pictures, showNs / 1e6 / pictures, wholeNs / 1e6 / pictures)
    val way = StringBuilder("timestamp,x,y,turn,zoom\n")

    /** The large picture is painted while the next frame is read already. */
    private var large = CompletableFuture<Void>().also { it.complete(null) }

    /** The finished sweep, once no more pictures come. */
    fun result(): Bitmap? = large.join().let { whole.cropped() }

    private val gate = MoveGate()
    private var last: Gray? = null
    private var lastMotion = Motion()
    private var place = Place()
    private var dirX = 0f
    private var dirY = 0f

    /** Returns whether the picture was used; at rest none is. A used [frame] must stay as it is until the next but one. */
    fun add(ns: Long, frame: Bitmap, gray: Gray): Boolean {
        val before = last
        if (before == null) {
            paint(ns, frame, gray, Place(), null)
            return true
        }
        val began = System.nanoTime()
        val motion = measureMotion(before, gray, if (gate.moving) lastMotion else Motion())
        motionNs += System.nanoTime() - began
        val toFrame = 1f / gray.width
        // The content turns one way, so the view turned the other way.
        val turn = place.turn - motion.turn
        val stepX = -(cos(turn) * motion.dx - sin(turn) * motion.dy) * toFrame
        val stepY = -(sin(turn) * motion.dx + cos(turn) * motion.dy) * toFrame
        val next = Place(place.x + stepX, place.y + stepY, turn, place.zoom + ln(motion.scale))
        if (!gate.take(ns, next)) return false
        lastMotion = motion
        movedAt = ns
        // The slit follows the way slowly, so a trembling hand does not swing it around.
        val keep = exp(-hypot(stepX, stepY) / DIRECTION_LENGTH)
        dirX = dirX * keep + stepX
        dirY = dirY * keep + stepY
        paint(ns, frame, gray, next, ahead(turn))
        return true
    }

    /** The half of the view that lies ahead of the slit, in frame pixels. */
    private fun ahead(turn: Float): Path? {
        val length = hypot(dirX, dirY)
        if (length < 1e-4f) return null
        val x = (cos(turn) * dirX + sin(turn) * dirY) / length
        val y = (-sin(turn) * dirX + cos(turn) * dirY) / length
        val far = (width + height).toFloat()
        val half = Path().apply {
            moveTo(width / 2f - y * far, height / 2f + x * far)
            lineTo(width / 2f + y * far, height / 2f - x * far)
            lineTo(width / 2f + (y + x) * far, height / 2f + (y - x) * far)
            lineTo(width / 2f + (x - y) * far, height / 2f + (y + x) * far)
            close()
        }
        val view = Path().apply { addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW) }
        return half.apply { op(view, Path.Op.INTERSECT) }
    }

    private fun paint(ns: Long, frame: Bitmap, gray: Gray, at: Place, part: Path?) {
        val matrix = Matrix().apply {
            setTranslate(-width / 2f, -height / 2f)
            postRotate(Math.toDegrees(at.turn.toDouble()).toFloat())
            postTranslate(at.x * width, at.y * width)
        }
        val began = System.nanoTime()
        large.join()
        large = CompletableFuture.runAsync {
            val from = System.nanoTime()
            whole.paint(frame, matrix, part)
            wholeNs += System.nanoTime() - from
        }
        synchronized(lock) {
            show.paint(frame, matrix, part)
            val w = width.toFloat(); val h = height.toFloat()
            outline = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h).also(matrix::mapPoints)
        }
        showNs += System.nanoTime() - began
        place = at
        last = gray
        pictures++
        way.append("$ns,${at.x},${at.y},${at.turn},${at.zoom}\n")
    }

    private companion object { const val DIRECTION_LENGTH = 0.08f }
}
