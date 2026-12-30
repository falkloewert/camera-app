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
    val totalSteps: Int = preset.steps,
    val splats: Int = 0,
    val remote: Boolean = false,
    val remoteName: String? = null,
    val error: String? = null,
    val etaSeconds: Int? = null,
) {
    enum class State { QUEUED, SENT, RUNNING, DONE, FAILED, CANCELLED }

    val running get() = state == State.RUNNING || state == State.QUEUED

    /** This phone needs its graphics chip for the run. A computer works on its own, so one can scan meanwhile. */
    val occupiesPhone get() = running && !remote

    /** Training is most of the wall time; upload/align/download each get a visible slice. */
    val percent get() = when (stage) {
        RoomDevelop.UPLOADING -> if (remote) 3 else 1
        RoomDevelop.ALIGNING -> 6
        RoomDevelop.PREPARING -> 9
        RoomDevelop.TRAINING -> 10 + 82 * step / totalSteps.coerceAtLeast(1)
        RoomDevelop.SAVING -> 94
        RoomDevelop.DOWNLOADING -> 97
        else -> 1
    }.coerceIn(0, 99)

    fun write(context: Context) {
        val json = JSONObject()
            .put("stamp", stamp)
            .put("preset", preset.name)
            .put("state", state.name)
            .put("stage", stage)
            .put("step", step)
            .put("totalSteps", totalSteps)
            .put("splats", splats)
            .put("remote", remote)
        if (!remoteName.isNullOrBlank()) json.put("remoteName", remoteName)
        if (!error.isNullOrBlank()) json.put("error", error)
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
                DevelopRun(
                    stamp = json.getString("stamp"),
                    preset = Preset.valueOf(json.getString("preset")),
                    state = State.valueOf(json.getString("state")),
                    stage = json.getInt("stage"),
                    step = json.getInt("step"),
                    totalSteps = json.getInt("totalSteps"),
                    splats = json.getInt("splats"),
                    remote = json.optBoolean("remote", false),
                    remoteName = json.optString("remoteName").ifBlank { null },
                    error = json.optString("error").ifBlank { null },
                )
            }.getOrNull() ?: return null
            // A crash in the GPU driver or lack of memory ends that process without a word.
            val gone = run.running && System.currentTimeMillis() - file.lastModified() > START_MS && !alive(context)
            return if (gone) run.copy(state = State.FAILED) else run
        }

        private fun alive(context: Context) = context.getSystemService(ActivityManager::class.java)
            .runningAppProcesses.orEmpty().any { it.processName == context.packageName + PROCESS }
    }
}
