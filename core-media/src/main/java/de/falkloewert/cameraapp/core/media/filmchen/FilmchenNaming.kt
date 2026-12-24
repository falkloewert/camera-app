package de.falkloewert.cameraapp.core.media.filmchen

import java.time.LocalDate

object FilmchenNaming {
    const val ROOT = "Filmchen"

    private val PATTERN = Regex("""(\d{4}-\d{2}-\d{2})(?: \((\d+)\))?""")

    /**
     * Folder for a new Filmchen started on [date]: "2026-12-07", then "2026-12-07 (2)", ... skipping every name
     * in [taken]. Returns folder and its dayIndex.
     */
    fun newFolder(date: LocalDate, taken: Set<String>): Pair<String, Int> {
        var n = 1
        while (true) {
            val folder = folderName(date, n)
            if (folder !in taken) return folder to n
            n++
        }
    }

    /** Inverse of [newFolder]; null for folders not in that pattern (e.g. a folder the user made). */
    fun parseFolder(folder: String): Pair<LocalDate, Int>? {
        val m = PATTERN.matchEntire(folder) ?: return null
        val date = try {
            LocalDate.parse(m.groupValues[1])
        } catch (_: Exception) {
            return null
        }
        val index = if (m.groupValues[2].isEmpty()) 1 else m.groupValues[2].toIntOrNull() ?: return null
        // Only what newFolder produces: no "(1)", no leading zeros.
        return if (folderName(date, index) == folder) date to index else null
    }

    private fun folderName(date: LocalDate, n: Int): String = if (n == 1) date.toString() else "$date ($n)"

    /** Subfolder below the app album for the camera engine: "Filmchen/<folder>". */
    fun subfolder(folder: String): String = "$ROOT/$folder"

    /**
     * Whether [folder] is usable as manifest file name and MediaStore folder. Excludes "target" (the manifest
     * file `target.json` is taken) and anything with path separators or dot-prefix.
     */
    fun isValidFolder(folder: String): Boolean =
        folder.isNotBlank() && folder != "target" && !folder.startsWith(".") &&
            '/' !in folder && '\\' !in folder && '\u0000' !in folder
}
