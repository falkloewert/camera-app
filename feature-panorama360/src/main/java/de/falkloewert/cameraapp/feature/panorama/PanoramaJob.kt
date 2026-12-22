package de.falkloewert.cameraapp.feature.panorama

import android.content.Context
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * A finished series waiting to be stitched: its photos and `job.json` in one folder of the app's files. Without
 * the JSON a folder is a series still being taken, or the leftover of one.
 */
internal data class PanoramaJob(
    val dir: File,
    val projection: Projection,
    val hfov: Double,
    /** Yaw of the first photo, the middle of a full panorama. */
    val origin: Double,
    val heading: Double,
    val taken: Instant,
    val media: MediaConfig,
    val frames: List<Frame>,
    /** Runs begun so far, also those that ended with the whole process. */
    val attempts: Int = 0,
    /** Entry in the media store, noted before it becomes visible. So it is never published twice. */
    val uri: String? = null,
) {
    val stuck get() = attempts >= MAX_ATTEMPTS

    fun save() {
        val json = JSONObject()
            .put("projection", projection.name).put("hfov", hfov).put("origin", origin).put("heading", heading)
            .put("taken", taken.toEpochMilli()).put("album", media.albumName).put("prefix", media.fileNamePrefix)
            .put("attempts", attempts).put("uri", uri)
            .put("frames", JSONArray(frames.map { (file, pose) ->
                JSONObject().put("file", file.name).put("yaw", pose.yaw).put("pitch", pose.pitch).put("roll", pose.roll)
            }))
        val draft = File(dir, "$FILE.tmp")
        draft.writeText(json.toString())
        if (!draft.renameTo(File(dir, FILE))) throw IOException("Cannot save job")
    }

    companion object {
        const val MAX_ATTEMPTS = 2
        private const val FILE = "job.json"

        private fun root(context: Context) = File(context.filesDir, "panoramas")

        fun newDir(context: Context) = File(root(context), UUID.randomUUID().toString()).also { check(it.mkdirs()) }

        fun read(dir: File): PanoramaJob? = runCatching {
            val json = JSONObject(File(dir, FILE).readText())
            val frames = json.getJSONArray("frames")
            PanoramaJob(
                dir, Projection.valueOf(json.getString("projection")), json.getDouble("hfov"), json.getDouble("origin"),
                json.getDouble("heading"), Instant.ofEpochMilli(json.getLong("taken")),
                MediaConfig(json.getString("album"), json.getString("prefix")),
                List(frames.length()) { i ->
                    val frame = frames.getJSONObject(i)
                    Frame(File(dir, frame.getString("file")), Pose(frame.getDouble("yaw"), frame.getDouble("pitch"), frame.getDouble("roll")))
                },
                json.getInt("attempts"), json.optString("uri").ifEmpty { null },
            )
        }.getOrNull()

        /** Oldest first. */
        fun all(context: Context): List<PanoramaJob> =
            root(context).listFiles().orEmpty().mapNotNull(::read).sortedBy { it.taken }

        /** Only while no series is being taken: what has no JSON then was cut off. */
        fun deleteLeftovers(context: Context) =
            root(context).listFiles().orEmpty().filter { !File(it, FILE).exists() }.forEach { it.deleteRecursively() }
    }
}
