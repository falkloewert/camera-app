package de.falkloewert.cameraapp.spike.scan

import java.nio.ByteBuffer

/** Compare the camera and a small render of the same view before any AR overlay. */
internal class PreviewCheck {
    var probes = 0
        private set
    var dark = 0
        private set
    var missing = 0
        private set
    var direct = false
        private set
    private var consecutiveBlack = 0
    private var lastCamera = 0
    private var lastScreen = 0

    fun record(camera: Int?, screen: Int) {
        probes++
        lastCamera = camera ?: -1
        lastScreen = screen
        if (camera == null) missing++
        if (screen < 5) dark++
        // A covered lens or a dark room cannot be repaired by switching renderers.
        consecutiveBlack = if (camera != null && camera >= 36 && screen < 5) consecutiveBlack + 1 else 0
        if (consecutiveBlack >= 2) direct = true
    }

    val warning: String?
        get() = when {
            consecutiveBlack >= 3 -> "Kein Vorschaubild. Bitte Messung beenden."
            probes > 0 && lastScreen < 5 && lastCamera in 0..35 -> "Bild sehr dunkel. Linse und Licht prüfen."
            else -> null
        }

    fun summary() = "Vorschau ${if (direct) "YUV" else "GPU"} · dunkel $dark/$probes · ohne Vergleich $missing" +
        "\nHelligkeit Kamera/Sucher $lastCamera/$lastScreen"
}

/** Planes may be padded or interleaved. Do not read the padding of the final row. */
internal fun packPlane(src: ByteBuffer, row: Int, pixel: Int, width: Int, height: Int, dst: ByteBuffer) {
    dst.clear()
    val data = src.duplicate()
    val base = data.position()
    val limit = data.limit()
    for (y in 0 until height) {
        val offset = base + y * row
        if (pixel == 1) {
            data.limit(limit)
            data.position(offset)
            data.limit(offset + width)
            dst.put(data)
        } else {
            for (x in 0 until width) dst.put(data.get(offset + x * pixel))
        }
    }
    dst.flip()
}
