package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Manifests as `<dir>/<folder>.json` (write to temp file, then atomic rename) plus `<dir>/target.json`.
 * Blocking, call off the main thread. A manifest that cannot be decoded is renamed to `<folder>.json.bad` (never
 * deleted), so the next scan can rebuild the folder without overwriting it; a corrupt target reads as default.
 * Unknown JSON keys are ignored for forward compatibility.
 */
class FilmchenStore(private val dir: File) {

    /** Sorted by updatedAt descending (ties: newer createdAt, then folder, so the order is stable). */
    fun loadAll(): List<Filmchen> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) && f.name != TARGET_FILE }
            .orEmpty()
            .mapNotNull { file -> read<Filmchen>(file).also { if (it == null) setAside(file) } }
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
        val tmp = File(dir, file.name + TMP_SUFFIX)
        // Synced before the rename: after a power loss the manifest is the old or the new one, never empty.
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private inline fun <reified T> read(file: File): T? =
        try {
            json.decodeFromString<T>(file.readText())
        } catch (_: Exception) {
            null
        }

    /** Only undecodable files: an unreadable one (I/O) stays, a later start may read it. */
    private fun setAside(file: File) {
        val text = runCatching { file.readText() }.getOrNull() ?: return
        if (runCatching { json.decodeFromString<Filmchen>(text) }.isSuccess) return
        // An older copy set aside for the same folder stays too.
        val aside = File(dir, file.name + BAD_SUFFIX).takeUnless { it.exists() } ?: File(dir, "${file.name}.${System.currentTimeMillis()}$BAD_SUFFIX")
        file.renameTo(aside)
    }

    private companion object {
        const val EXT = ".json"
        const val TARGET_FILE = "target.json"
        const val TMP_SUFFIX = ".tmp"
        const val BAD_SUFFIX = ".bad"
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
