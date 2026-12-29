package de.falkloewert.cameraapp.scan

import android.app.ActivityManager
import android.content.Context
import java.io.File
import org.json.JSONObject

/** What the service process tells the app: a small file, replaced as a whole. */
internal data class DevelopRun(
    val stamp: String,
    val preset: Preset,
    val state: State = State.RUNNING,
    val stage: Int = 0,
    val step: Int = 0,
    val splats: Int = 0,
) {
    enum class State { RUNNING, DONE, FAILED, CANCELLED }

    val running get() = state == State.RUNNING
    /** Training is nearly all of the time, the rest gets a few percent so the bar moves. */
    val percent get() = when (stage) {
        RoomDevelop.TRAINING -> 4 + 94 * step / preset.steps
        RoomDevelop.SAVING -> 98
        else -> stage
    }.coerceIn(0, 99)

    fun write(context: Context) {
        val json = JSONObject().put("stamp", stamp).put("preset", preset.name).put("state", state.name)
            .put("stage", stage).put("step", step).put("splats", splats)
        val target = file(context)
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".tmp")
        partial.writeText(json.toString())
        partial.renameTo(target)
    }

    companion object {
        const val PROCESS = ":develop"
        private const val START_MS = 8000

        private fun file(context: Context) = File(context.filesDir, "develop/run.json")

        fun read(context: Context): DevelopRun? {
            val file = file(context)
            val run = runCatching {
                val json = JSONObject(file.readText())
                DevelopRun(json.getString("stamp"), Preset.valueOf(json.getString("preset")), State.valueOf(json.getString("state")),
                    json.getInt("stage"), json.getInt("step"), json.getInt("splats"))
            }.getOrNull() ?: return null
            // A crash in the GPU driver or lack of memory ends that process without a word.
            val gone = run.running && System.currentTimeMillis() - file.lastModified() > START_MS && !alive(context)
            return if (gone) run.copy(state = State.FAILED) else run
        }

        private fun alive(context: Context) = context.getSystemService(ActivityManager::class.java)
            .runningAppProcesses.orEmpty().any { it.processName == context.packageName + PROCESS }
    }
}
