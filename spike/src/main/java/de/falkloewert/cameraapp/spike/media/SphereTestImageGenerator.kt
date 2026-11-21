package de.falkloewert.cameraapp.spike.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SphereExportResult(
    val displayName: String,
    val sizeBytes: Int,
    val widthPx: Int,
    val heightPx: Int,
)

/**
 * Generates a synthetic 2:1 equirectangular 360-degree test sphere with complete GPano XMP metadata
 * so Immich's interactive 360 viewer can be verified immediately before building the native stitcher.
 */
object SphereTestImageGenerator {

    fun generateAndSave(
        context: Context,
        widthPx: Int = 2048,
        heightPx: Int = 1024,
    ): SphereExportResult {
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            // Sky-to-ground gradient so vertical pitch orientation is immediately obvious in 360 viewer
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    heightPx.toFloat(),
                    intArrayOf(
                        Color.rgb(20, 42, 74),
                        Color.rgb(66, 133, 180),
                        Color.rgb(168, 218, 181),
                        Color.rgb(45, 76, 56),
                        Color.rgb(18, 24, 20),
                    ),
                    floatArrayOf(0f, 0.45f, 0.50f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, widthPx.toFloat(), heightPx.toFloat(), bgPaint)

            // Longitude & latitude grid lines (every 30 deg)
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 255, 255, 255)
                strokeWidth = 3f
            }
            for (step in 1 until 12) {
                val x = widthPx * (step / 12f)
                canvas.drawLine(x, 0f, x, heightPx.toFloat(), gridPaint)
            }
            for (step in 1 until 6) {
                val y = heightPx * (step / 6f)
                canvas.drawLine(0f, y, widthPx.toFloat(), y, gridPaint)
            }

            // Bold horizon line
            val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(254, 231, 92)
                strokeWidth = 6f
            }
            canvas.drawLine(0f, heightPx / 2f, widthPx.toFloat(), heightPx / 2f, horizonPaint)

            // Compass labels around the equator
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 72f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
                setShadowLayer(8f, 0f, 2f, Color.BLACK)
            }
            val directions = listOf(
                0.0f to "N (0°)",
                0.25f to "O (90°)",
                0.50f to "S (180°)",
                0.75f to "W (270°)",
            )
            for ((frac, text) in directions) {
                val x = (widthPx * frac).let { if (it < 120f) 140f else it }
                canvas.drawText(text, x, heightPx * 0.46f, labelPaint)
            }

            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(203, 233, 211)
                textSize = 42f
                textAlign = Paint.Align.CENTER
                setShadowLayer(6f, 0f, 2f, Color.BLACK)
            }
            canvas.drawText("ZENIT (+90°)", widthPx / 2f, 110f, subPaint)
            canvas.drawText("NADIR (-90°)", widthPx / 2f, heightPx - 60f, subPaint)
            canvas.drawText(
                "Camera-App Spike · Immich 360° GPano Test (${widthPx}x${heightPx})",
                widthPx / 2f,
                heightPx * 0.62f,
                subPaint,
            )

            val rawJpeg = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, rawJpeg)
            val xmp = GpanoXmpInjector.buildEquirectangularXmp(widthPx, heightPx)
            val finalJpeg = GpanoXmpInjector.injectXmpIntoJpeg(rawJpeg.toByteArray(), xmp)

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "SPIKE_360_IMMICH_${stamp}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/CameraSpike")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert returned null")
            resolver.openOutputStream(uri)?.use { stream ->
                stream.write(finalJpeg)
            } ?: error("Failed to open output stream for $uri")

            return SphereExportResult(
                displayName = fileName,
                sizeBytes = finalJpeg.size,
                widthPx = widthPx,
                heightPx = heightPx,
            )
        } finally {
            bitmap.recycle()
        }
    }
}
