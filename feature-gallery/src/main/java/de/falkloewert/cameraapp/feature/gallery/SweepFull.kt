package de.falkloewert.cameraapp.feature.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import java.io.File
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

/** One stored full photo and the pose the live sweep had at its timestamp (positions in frame widths). */
internal data class SweepFramePose(
    val file: String,
    val x: Float,
    val y: Float,
    val turn: Float,
)

/**
 * Reads the path written by the live sweep (`way.csv`) and every kept full photo (`frames.csv`), matching each
 * photo's timestamp to its pose along the path.
 */
internal fun sweepFramePoses(wayCsv: String, framesCsv: String): List<SweepFramePose> {
    val way = wayCsv.lineSequence().drop(1).mapNotNull { line ->
        val p = line.split(',')
        if (p.size < 4) return@mapNotNull null
        val ns = p[0].trim().toLongOrNull() ?: return@mapNotNull null
        val x = p[1].trim().toFloatOrNull() ?: return@mapNotNull null
        val y = p[2].trim().toFloatOrNull() ?: return@mapNotNull null
        val turn = p[3].trim().toFloatOrNull() ?: return@mapNotNull null
        WayRow(ns, x, y, turn)
    }.sortedBy { it.ns }.toList()
    if (way.isEmpty()) return emptyList()

    val lines = framesCsv.lines()
    if (lines.isEmpty()) return emptyList()
    val header = lines.first().split(',').map { it.trim() }
    val fileAt = header.indexOf("file")
    val stampAt = header.indexOf("timestamp")
    if (fileAt < 0 || stampAt < 0) return emptyList()
    val frames = lines.drop(1).mapNotNull { line ->
        val p = line.split(',')
        if (p.size <= maxOf(fileAt, stampAt)) return@mapNotNull null
        val file = p[fileAt].trim()
        if (!PhotoName.matches(file)) return@mapNotNull null
        val ns = p[stampAt].trim().toLongOrNull() ?: return@mapNotNull null
        file to ns
    }.sortedBy { it.second }

    val out = ArrayList<SweepFramePose>(frames.size)
    var at = 0
    for ((file, ns) in frames) {
        while (at < way.size - 1 && way[at + 1].ns <= ns) at++
        val a = way[at]
        val b = way.getOrNull(at + 1)
        val t = if (b != null && ns > a.ns) ((ns - a.ns).toDouble() / (b.ns - a.ns).toDouble()).toFloat().coerceIn(0f, 1f) else 0f
        out += SweepFramePose(
            file = file,
            x = a.x + ((b?.x ?: a.x) - a.x) * t,
            y = a.y + ((b?.y ?: a.y) - a.y) * t,
            turn = a.turn + ((b?.turn ?: a.turn) - a.turn) * t,
        )
    }
    return out
}

private data class WayRow(val ns: Long, val x: Float, val y: Float, val turn: Float)
private val PhotoName = Regex("\\d{4}\\.jpg")

/**
 * Rebuilds a sweep from its kept 8 MP photos instead of the small live preview. Same slit painting as the live
 * painter, but at the resolution of the stored photos, capped so the result still fits into memory.
 */
internal object SweepFull {
    const val MAX_PIXELS = 20_000_000
    const val MAX_SIDE = 8000

    fun rebuild(
        dir: File,
        maxPixels: Int = MAX_PIXELS,
        maxSide: Int = MAX_SIDE,
        blendBand: Float = 0f,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): Bitmap {
        val poses = sweepFramePoses(
            wayCsv = File(dir, "way.csv").readText(),
            framesCsv = File(dir, "frames.csv").readText(),
        )
        require(poses.isNotEmpty()) { "No stored photos found" }
        val firstFile = File(dir, poses.first().file)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(firstFile.path, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        require(rawW > 0 && rawH > 0) { "Could not read the first photo" }
        val orientation = runCatching { JSONObject(File(dir, "meta.json").readText()).optInt("sensor_orientation", 90) }.getOrDefault(90)
        val rotate = if (rawW > rawH && orientation in listOf(90, 180, 270)) orientation else 0
        val fullW = (if (rotate == 90 || rotate == 270) rawH else rawW).toFloat()
        val fullH = (if (rotate == 90 || rotate == 270) rawW else rawH).toFloat()

        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (pose in poses) {
            val cx = pose.x * fullW
            val cy = pose.y * fullW
            val c = cos(pose.turn); val s = sin(pose.turn)
            for ((dx, dy) in CORNERS) {
                val px = fullW / 2f * dx
                val py = fullH / 2f * dy
                val x = cx + c * px - s * py
                val y = cy + s * px + c * py
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        val extentW = maxX - minX
        val extentH = maxY - minY
        val scale = minOf(
            1f,
            maxSide / extentW,
            maxSide / extentH,
            sqrt(maxPixels.toDouble() / (extentW.toDouble() * extentH.toDouble())).toFloat(),
        )
        val outW = ceil(extentW * scale).toInt().coerceIn(1, maxSide)
        val outH = ceil(extentH * scale).toInt().coerceIn(1, maxSide)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val toCanvas = Matrix().apply {
            setScale(scale, scale)
            postTranslate(-minX * scale, -minY * scale)
        }
        var dirX = 0f; var dirY = 0f
        var prevX = 0f; var prevY = 0f
        for ((index, pose) in poses.withIndex()) {
            if (index > 0) {
                val stepX = pose.x - prevX
                val stepY = pose.y - prevY
                val keep = exp(-hypot(stepX, stepY) / 0.08f)
                dirX = dirX * keep + stepX
                dirY = dirY * keep + stepY
            }
            prevX = pose.x; prevY = pose.y
            val frame = decodeUpright(File(dir, pose.file), rotate, rawW, rawH, (fullW * scale).toInt())
            val sx = fullW / frame.width
            val sy = fullH / frame.height
            val place = Matrix().apply {
                setTranslate(-frame.width / 2f, -frame.height / 2f)
                postScale(sx, sy)
                postRotate(Math.toDegrees(pose.turn.toDouble()).toFloat())
                postTranslate(pose.x * fullW, pose.y * fullW)
            }
            val part = if (index == 0) null else sweepAhead(frame.width, frame.height, pose.turn, dirX, dirY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.save()
            canvas.concat(toCanvas)
            if (part == null) {
                canvas.drawBitmap(frame, place, paint)
            } else {
                canvas.concat(place)
                val frameShader = BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                paint.shader = if (blendBand > 0f) {
                    val len = hypot(dirX, dirY)
                    if (len < 1e-4f) frameShader else {
                        val nx = (cos(pose.turn) * dirX + sin(pose.turn) * dirY) / len
                        val ny = (-sin(pose.turn) * dirX + cos(pose.turn) * dirY) / len
                        val bandFrame = blendBand / (scale * sx).coerceAtLeast(1e-4f)
                        val cx = frame.width / 2f
                        val cy = frame.height / 2f
                        val mask = LinearGradient(
                            cx, cy, cx + nx * bandFrame, cy + ny * bandFrame,
                            intArrayOf(Color.TRANSPARENT, Color.BLACK), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                        )
                        ComposeShader(frameShader, mask, PorterDuff.Mode.DST_IN)
                    }
                } else frameShader
                canvas.drawPath(part, paint)
            }
            canvas.restore()
            frame.recycle()
            onProgress?.invoke(index + 1, poses.size)
        }
        return out
    }

    private val CORNERS = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)

    private fun decodeUpright(file: File, rotate: Int, rawW: Int, rawH: Int, targetWidth: Int): Bitmap {
        val uprightW = if (rotate == 90 || rotate == 270) rawH else rawW
        var sample = 1
        while (uprightW / (sample * 2) >= targetWidth) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.path, options) ?: error("Could not read ${file.name}")
        if (rotate == 0) return raw
        val turned = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotate.toFloat()) }, true)
        if (turned !== raw) raw.recycle()
        return turned
    }
}

/** The half of the view that lies ahead of the slit, in frame pixels. */
internal fun sweepAhead(width: Int, height: Int, turn: Float, dirX: Float, dirY: Float): Path? {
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
