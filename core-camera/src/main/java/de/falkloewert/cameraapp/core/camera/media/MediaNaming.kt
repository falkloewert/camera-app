package de.falkloewert.cameraapp.core.camera.media

import de.falkloewert.cameraapp.core.camera.CaptureMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Where captures land in MediaStore: `Pictures/<albumName>` and `Movies/<albumName>`.
 * Both values are supplied by the app, the module has no default branding.
 */
data class MediaConfig(val albumName: String, val fileNamePrefix: String = "") {
    init {
        require(MediaNaming.sanitize(albumName).isNotEmpty()) { "albumName must not be blank" }
    }
}

object MediaNaming {

    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val FORBIDDEN = Regex("""[\\/:*?"<>|]""")

    fun sanitize(name: String): String = name.replace(FORBIDDEN, "_").trim()

    /** E.g. `FK_IMG_20261123_101500.jpg`, `VID_...mp4`, `SLO_...mp4`, `TLP_...mp4`. */
    fun fileName(
        config: MediaConfig,
        mode: CaptureMode,
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val (tag, ext) = when (mode) {
            CaptureMode.PHOTO -> "IMG" to "jpg"
            CaptureMode.VIDEO -> "VID" to "mp4"
            CaptureMode.SLOW_MOTION -> "SLO" to "mp4"
            CaptureMode.TIME_LAPSE -> "TLP" to "mp4"
        }
        val prefix = sanitize(config.fileNamePrefix).let { if (it.isEmpty()) "" else "${it}_" }
        return "$prefix${tag}_${STAMP.format(at.atZone(zone))}.$ext"
    }

    fun mimeType(mode: CaptureMode): String = if (mode == CaptureMode.PHOTO) "image/jpeg" else "video/mp4"

    /**
     * MediaStore RELATIVE_PATH, e.g. `Pictures/Falks Kamera`, with [subfolder] `Movies/Falks Kamera/Filmchen/x`.
     * [rootDir] is `Environment.DIRECTORY_*`; each part of [subfolder] is sanitized, empty parts are dropped.
     */
    fun relativePath(rootDir: String, config: MediaConfig, subfolder: String? = null): String =
        (listOf(rootDir, sanitize(config.albumName)) + subfolder.orEmpty().split('/').map(::sanitize).filter { it.isNotEmpty() })
            .joinToString("/")
}
