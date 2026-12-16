package de.falkloewert.cameraapp.v2

import android.content.Context
import androidx.core.content.edit

/**
 * The developer area of Info & Hilfe (#138): [unlocked] by tapping „Version“ [DeveloperUnlock.TAPS] times, then the
 * [agentControl] switch lets adb drive the app (#151, docs/agent-steuerung.md). The switch only counts while unlocked.
 */
data class DeveloperSettings(val unlocked: Boolean = false, val agentControl: Boolean = false) {
    val agentControlOn: Boolean get() = unlocked && agentControl
}

/**
 * Kept apart from [SettingsStore] on purpose: those settings go into the Filmchen-Sicherung and come back after a
 * reinstall, the agent control must not (after a reinstall it is back to the build's default).
 */
interface DeveloperStore {
    fun load(): DeveloperSettings
    fun save(settings: DeveloperSettings)

    class InMemory(private var settings: DeveloperSettings = DeveloperSettings()) : DeveloperStore {
        override fun load() = settings
        override fun save(settings: DeveloperSettings) {
            this.settings = settings
        }
    }
}

/** [DeveloperStore] in its own SharedPreferences `developer`. */
class PreferencesDeveloperStore(context: Context) : DeveloperStore {
    private val prefs = context.applicationContext.getSharedPreferences("developer", Context.MODE_PRIVATE)

    // #188: the debug build comes unlocked with the agent control on, the release build off (res/values/bools.xml and
    // its debug twin); once the user switches, the saved choice wins.
    private val onByDefault = context.resources.getBoolean(R.bool.agent_control_default)

    override fun load() = DeveloperSettings(
        unlocked = prefs.getBoolean(KEY_UNLOCKED, onByDefault),
        agentControl = prefs.getBoolean(KEY_AGENT_CONTROL, onByDefault),
    )

    // Synchronous: the agent control's receiver reads it in a fresh process right after a tap.
    override fun save(settings: DeveloperSettings) = prefs.edit(commit = true) {
        putBoolean(KEY_UNLOCKED, settings.unlocked)
        putBoolean(KEY_AGENT_CONTROL, settings.agentControl)
    }
}

private const val KEY_UNLOCKED = "unlocked"
private const val KEY_AGENT_CONTROL = "agent_control"

/**
 * Taps on „Version“ that unlock the developer area, like Android's build number. Every tap from the first says how
 * many are left (Falk 2026-12-13); the count lives only while the page is open.
 */
class DeveloperUnlock(private var unlocked: Boolean) {
    private var taps = 0

    sealed interface Tap {
        data class Left(val taps: Int) : Tap
        data object NowOn : Tap
        data object AlreadyOn : Tap
    }

    fun tap(): Tap {
        if (unlocked) return Tap.AlreadyOn
        taps++
        if (taps < TAPS) return Tap.Left(TAPS - taps)
        unlocked = true
        return Tap.NowOn
    }

    companion object {
        const val TAPS = 7
    }
}
