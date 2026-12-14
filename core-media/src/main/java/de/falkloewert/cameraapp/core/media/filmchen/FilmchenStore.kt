package de.falkloewert.cameraapp.core.media.filmchen

import android.util.Log
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Manifests as `<dir>/<folder>.json` (write to temp file, then atomic rename) plus `<dir>/target.json`.
 * Blocking, call off the main thread. A corrupt manifest is moved aside to `<folder>.json.<time>.broken` and
 * logged: the start's reconcile then makes a new one from the clips instead of overwriting what is left of
 * the old one (name, later cuts). A Filmchen in the trash has no clips to scan and so drops out of the trash;
 * its clips still leave with the system trash. A corrupt target reads as default. Unknown JSON keys are ignored for forward
 * compatibility.
 */
class FilmchenStore(private val dir: File) {

    /** Sorted by updatedAt descending (ties: newer createdAt, then folder, so the order is stable). */
    fun loadAll(): List<Filmchen> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) && f.name != TARGET_FILE }
            .orEmpty()
            .mapNotNull { file -> read<Filmchen>(file) ?: setAsideOrReload(file) }
            .filter { FilmchenNaming.isValidFolder(it.folder) }
            .sortedWith(
                compareByDescending<Filmchen> { it.updatedAt }
                    .thenByDescending { it.createdAt }
                    .thenBy { it.folder },
            )

    fun save(filmchen: Filmchen) {
        require(FilmchenNaming.isValidFolder(filmchen.folder)) { "Invalid folder name: ${filmchen.folder}" }
        write(File(dir, filmchen.folder + EXT), json.encodeToString(Filmchen.serializer(), filmchen))
    }

    fun remove(folder: String) {
        if (!FilmchenNaming.isValidFolder(folder)) return
        File(dir, folder + EXT).delete()
    }

    fun loadTarget(): FilmchenTarget = read<FilmchenTarget>(File(dir, TARGET_FILE)) ?: FilmchenTarget()

    fun saveTarget(target: FilmchenTarget) {
        write(File(dir, TARGET_FILE), json.encodeToString(FilmchenTarget.serializer(), target))
    }

    private fun write(file: File, text: String) {
        dir.mkdirs()
        writeAtomically(file, text)
    }

    private inline fun <reified T> read(file: File): T? =
        try {
            json.decodeFromString<T>(file.readText())
        } catch (e: Exception) {
            // Without the exception: its message quotes the file, names and clip URIs included.
            if (file.exists()) Log.w(TAG, "Unreadable Filmchen file ${file.name}: ${e.javaClass.simpleName}")
            null
        }

    /** Re-reads once in case another controller just replaced [file]; only truly broken files are moved aside. */
    private fun setAsideOrReload(file: File): Filmchen? {
        if (!file.exists()) return null
        read<Filmchen>(file)?.let { return it }
        val aside = File(dir, "${file.name}.${System.currentTimeMillis()}$BROKEN_SUFFIX")
        if (!file.renameTo(aside)) Log.w(TAG, "Could not set aside ${file.name}")
        return null
    }

    private companion object {
        const val EXT = ".json"
        const val TARGET_FILE = "target.json"
        const val BROKEN_SUFFIX = ".broken"
        const val TAG = "Filmchen"
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

/**
 * Writes [text] to [file] via a unique temp file in the same directory (synced), then an atomic rename: after a crash,
 * power loss or overlapping write from another controller the file is always a complete old or new version, never
 * empty or truncated. Blocking. A failure leaves the old file and no temp file behind.
 */
fun writeAtomically(file: File, text: String) {
    val parent = file.parentFile ?: File(".")
    val tmp = Files.createTempFile(parent.toPath(), "${file.name}.", ".tmp").toFile()
    try {
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}
