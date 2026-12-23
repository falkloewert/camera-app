package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Small stabilized copies of pieces (#236) for the editor's preview, in the cache only: the manifest knows just the
 * switch, the export always works from the original. A copy stays when the switch goes off, so off and on compare at
 * once, also after leaving the editor. Its name says what it shows: clip, start, end and level (#291). Main thread only.
 */
class StabilizedPreviews(
    private val dir: File,
    private val maxBytes: Long = MAX_BYTES,
    private val render: suspend (FilmchenClip, File, (Float) -> Unit) -> Unit,
) {
    data class Copy(val clip: String, val startMs: Long, val endMs: Long, val level: StabilizeLevel, val file: File)

    private val copies = mutableStateListOf<Copy>()
    private val failed = mutableStateListOf<String>()

    /** The piece being worked on ([nameOf]) and how far (0..1). */
    var working by mutableStateOf<String?>(null)
        private set
    var fraction by mutableFloatStateOf(0f)
        private set
    private var loaded by mutableStateOf(false)

    suspend fun load() {
        val found = withContext(Dispatchers.IO) {
            // Copies made with an older correction.
            dir.parentFile?.listFiles { file -> file.name.startsWith("stabilized") && file.name != dir.name }?.forEach { it.deleteRecursively() }
            // An empty file is left when the phone goes off right after writing.
            dir.listFiles()?.mapNotNull { file ->
                val parts = file.name.takeIf { it.endsWith(".mp4") && file.length() > 0 }?.removeSuffix(".mp4")?.split('-')
                val level = when {
                    parts?.size == 3 -> StabilizeLevel.NORMAL
                    parts?.size == 4 && parts[3] == STRONG -> StabilizeLevel.STRONG
                    else -> return@mapNotNull null
                }
                Copy(parts[0], parts[1].toLongOrNull() ?: return@mapNotNull null, parts[2].toLongOrNull() ?: return@mapNotNull null, level, file)
            }.orEmpty()
        }
        copies.clear()
        copies += found
        loaded = true
    }

    /** What the preview plays for [p]: its own copy, or until that is there one of a longer range of the clip. Null when off. */
    fun of(p: FilmchenClip): Copy? {
        val level = p.stabilizeLevel ?: return null
        val clip = clipKey(p.uri)
        return copies.filter { it.clip == clip && it.level == level && it.startMs <= p.startMs && it.endMs >= p.outMs }.minByOrNull { it.endMs - it.startMs }
    }

    /** Whether [p] still waits for its own copy. Its margin fits this range, that of a longer one may be wider than the film's. */
    fun pending(p: FilmchenClip): Boolean = nameOf(p).let { name -> name !in failed && copies.none { it.file.name == name } }

    /** 0 while it waits for its turn. */
    fun progressOf(p: FilmchenClip): Float = if (working == nameOf(p)) fraction else 0f

    /** The next of [wanted] to work on: the running one while it is still wanted, then [first], then in film order. */
    fun next(wanted: List<FilmchenClip>, first: String?): FilmchenClip? {
        if (!loaded) return null
        val open = wanted.filter(::pending)
        return open.firstOrNull { nameOf(it) == working } ?: open.firstOrNull { it.id == first } ?: open.firstOrNull()
    }

    /** Makes the copy of [p]; false = it did not work and is not tried again while the editor is open. [inUse] never goes to make room. */
    suspend fun make(p: FilmchenClip, inUse: List<FilmchenClip>): Boolean {
        val name = nameOf(p)
        val part = File(dir, "$name.part")
        working = name
        fraction = 0f
        try {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
            }
            render(p, part) { fraction = it }
            val file = File(dir, name)
            check(withContext(Dispatchers.IO) { part.renameTo(file) }) { "not renamed" }
            copies += Copy(clipKey(p.uri), p.startMs, p.outMs, checkNotNull(p.stabilizeLevel), file)
            makeRoom((inUse + p).mapNotNull { of(it)?.file }.toSet())
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed += name
            return false
        } finally {
            working = null
            part.delete()
        }
    }

    /**
     * The player could not read [file]: the preview goes back to the original. Emptied by the system, it is made again;
     * a file that is there but does not play would only fail again.
     */
    fun lost(file: File) {
        if (file.exists()) failed += file.name
        copies.removeAll { it.file == file }
        file.delete()
    }

    private suspend fun makeRoom(keep: Set<File>) {
        val gone = withContext(Dispatchers.IO) {
            var total = copies.sumOf { it.file.length() }
            copies.map { it.file }.filter { it !in keep }.sortedBy { it.lastModified() }.takeWhile { f ->
                (total > maxBytes).also { over -> if (over) { total -= f.length(); f.delete() } }
            }
        }
        copies.removeAll { it.file in gone }
    }

    companion object {
        private const val STRONG = "strong"
        private const val MAX_BYTES = 500_000_000L

        private fun clipKey(uri: String): String =
            MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

        /** Counts up when the correction itself changes, so that copies of the old kind are made anew. */
        const val FOLDER = "stabilized-2"

        /** The file of [p] at its level; equal names mean equal pictures. */
        fun nameOf(p: FilmchenClip) =
            "${clipKey(p.uri)}-${p.startMs}-${p.outMs}${if (p.stabilizeLevel == StabilizeLevel.STRONG) "-$STRONG" else ""}.mp4"
    }
}
