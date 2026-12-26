package de.falkloewert.cameraapp.v2

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.MAX_EXPOSURE_EV
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PhotoResolution
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality

/** Self-timer choices of the rail in seconds, stepped through in this order; 0 is off. */
val TIMER_SECONDS = listOf(0, 3, 5, 10)

/**
 * The settings that outlive the app: the camera's [CaptureSettings] plus the self-timer and the [grid] over the
 * viewfinder, which only the screen uses. The torch is left out on purpose, it would light up on the next start.
 * [exposureEv] (in EV, not as index: cameras differ in step size) and [warmth] are the lasting brightness and warm/cold
 * wish (#112), the badge says when they are on.
 */
data class StoredSettings(
    val camera: CaptureSettings = CaptureSettings(),
    val timerSeconds: Int = 0,
    val grid: Boolean = false,
    val exposureEv: Float = 0f,
    val warmth: Float = 0f,
)

interface SettingsStore {
    fun load(): StoredSettings
    fun save(settings: StoredSettings)

    /** Forgets everything with the process; tests and previews. */
    class InMemory(private var settings: StoredSettings = StoredSettings()) : SettingsStore {
        override fun load() = settings
        override fun save(settings: StoredSettings) {
            this.settings = settings
        }
    }
}

/** [SettingsStore] in the app's SharedPreferences, as strings, see [encode]/[decode]. */
class PreferencesSettingsStore internal constructor(private val prefs: SharedPreferences) : SettingsStore {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE),
    )

    private var cached: StoredSettings? = null

    @Synchronized
    override fun load(): StoredSettings =
        cached ?: decode { prefs.getString(it, null) }.also { cached = it }

    @Synchronized
    override fun save(settings: StoredSettings) {
        if (cached == settings) return
        cached = settings
        prefs.edit { encode(settings).forEach { (key, value) -> putString(key, value) } }
    }
}

private const val KEY_TIMER = "timer_seconds"
private const val KEY_GRID = "grid"
// "exposure_index" of an earlier build is not read: an index means nothing without the step of the camera.
private const val KEY_EXPOSURE = "exposure_ev"
private const val KEY_WARMTH = "warmth"
private const val KEY_ASPECT = "photo_aspect"
private const val KEY_RESOLUTION = "photo_resolution"
private const val KEY_LIGHT = "light"
private const val KEY_VIDEO_QUALITY = "video_quality"
private const val KEY_BUBBLE_SIZE = "bubble_size"
private const val KEY_BUBBLE_STYLE = "bubble_style"
private const val KEY_BUBBLE_LOOKS = "bubble_looks"
private const val KEY_BUBBLE_BORDER = "bubble_border"

/** Enum names as values (the ticked bubble looks comma-separated); no video quality wish is stored as an empty string. */
internal fun encode(settings: StoredSettings): Map<String, String> = mapOf(
    KEY_TIMER to settings.timerSeconds.toString(),
    KEY_GRID to settings.grid.toString(),
    KEY_EXPOSURE to settings.exposureEv.toString(),
    KEY_WARMTH to settings.warmth.toString(),
    KEY_ASPECT to settings.camera.photoAspect.name,
    KEY_RESOLUTION to settings.camera.photoResolution.name,
    KEY_LIGHT to settings.camera.light.name,
    KEY_VIDEO_QUALITY to settings.camera.videoQuality?.name.orEmpty(),
    KEY_BUBBLE_SIZE to settings.camera.bubbleSize.name,
    KEY_BUBBLE_STYLE to settings.camera.bubbleStyle.name,
    KEY_BUBBLE_LOOKS to settings.camera.bubbleLooks.joinToString(",") { it.name },
    KEY_BUBBLE_BORDER to settings.camera.bubbleBorderColor.name,
)

/**
 * Missing or unknown values (an older or newer app version) fall back to the defaults, one by one; unknown bubble
 * looks drop out of the ticked ones, none left means all, and a shown look that is not ticked moves on to the next.
 */
internal fun decode(read: (String) -> String?): StoredSettings {
    val defaults = StoredSettings()
    val looks = read(KEY_BUBBLE_LOOKS)?.split(",")?.mapNotNull { name -> BubbleStyle.entries.firstOrNull { it.name == name } }
        .orEmpty().toSet().ifEmpty { defaults.camera.bubbleLooks }
    val style = read(KEY_BUBBLE_STYLE).toEnum<BubbleStyle>() ?: defaults.camera.bubbleStyle
    return StoredSettings(
        camera = CaptureSettings(
            photoAspect = read(KEY_ASPECT).toEnum<PhotoAspect>() ?: defaults.camera.photoAspect,
            photoResolution = read(KEY_RESOLUTION).toEnum<PhotoResolution>() ?: defaults.camera.photoResolution,
            light = read(KEY_LIGHT).toEnum<LightMode>() ?: defaults.camera.light,
            videoQuality = read(KEY_VIDEO_QUALITY).toEnum<VideoQuality>(),
            bubbleSize = read(KEY_BUBBLE_SIZE).toEnum<BubbleSize>() ?: defaults.camera.bubbleSize,
            bubbleStyle = style.takeIf { it in looks } ?: style.steppedIn(looks, 1),
            bubbleLooks = looks,
            bubbleBorderColor = read(KEY_BUBBLE_BORDER).toEnum<BubbleBorderColor>() ?: defaults.camera.bubbleBorderColor,
        ),
        timerSeconds = read(KEY_TIMER)?.toIntOrNull()?.takeIf { it in TIMER_SECONDS } ?: defaults.timerSeconds,
        grid = read(KEY_GRID)?.toBooleanStrictOrNull() ?: defaults.grid,
        exposureEv = read(KEY_EXPOSURE)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-MAX_EXPOSURE_EV, MAX_EXPOSURE_EV)
            ?: defaults.exposureEv,
        warmth = read(KEY_WARMTH)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: defaults.warmth,
    )
}

private inline fun <reified E : Enum<E>> String?.toEnum(): E? = enumValues<E>().firstOrNull { it.name == this }
