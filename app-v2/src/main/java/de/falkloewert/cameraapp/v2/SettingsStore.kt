package de.falkloewert.cameraapp.v2

import android.content.Context
import de.falkloewert.cameraapp.core.camera.CaptureSettings
import de.falkloewert.cameraapp.core.camera.LightMode
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality

/** Self-timer choices of the settings sheet in seconds; 0 is off. */
val TIMER_SECONDS = listOf(0, 3, 5, 10)

/**
 * The settings that outlive the app: the camera's [CaptureSettings] plus the self-timer, which only the screen
 * uses. The torch is left out on purpose, it would light up on the next start.
 */
data class StoredSettings(val camera: CaptureSettings = CaptureSettings(), val timerSeconds: Int = 0)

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
class PreferencesSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun load() = decode { prefs.getString(it, null) }

    override fun save(settings: StoredSettings) =
        prefs.edit().apply { encode(settings).forEach { (key, value) -> putString(key, value) } }.apply()
}

private const val KEY_TIMER = "timer_seconds"
private const val KEY_ASPECT = "photo_aspect"
private const val KEY_LIGHT = "light"
private const val KEY_VIDEO_QUALITY = "video_quality"

/** Enum names as values; no video quality wish is stored as an empty string. */
internal fun encode(settings: StoredSettings): Map<String, String> = mapOf(
    KEY_TIMER to settings.timerSeconds.toString(),
    KEY_ASPECT to settings.camera.photoAspect.name,
    KEY_LIGHT to settings.camera.light.name,
    KEY_VIDEO_QUALITY to settings.camera.videoQuality?.name.orEmpty(),
)

/** Missing or unknown values (an older or newer app version) fall back to the defaults, one by one. */
internal fun decode(read: (String) -> String?): StoredSettings {
    val defaults = StoredSettings()
    return StoredSettings(
        camera = CaptureSettings(
            photoAspect = read(KEY_ASPECT).toEnum<PhotoAspect>() ?: defaults.camera.photoAspect,
            light = read(KEY_LIGHT).toEnum<LightMode>() ?: defaults.camera.light,
            videoQuality = read(KEY_VIDEO_QUALITY).toEnum<VideoQuality>(),
        ),
        timerSeconds = read(KEY_TIMER)?.toIntOrNull()?.takeIf { it in TIMER_SECONDS } ?: defaults.timerSeconds,
    )
}

private inline fun <reified E : Enum<E>> String?.toEnum(): E? = enumValues<E>().firstOrNull { it.name == this }
