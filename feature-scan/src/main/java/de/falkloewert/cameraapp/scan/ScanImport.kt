package de.falkloewert.cameraapp.scan

import java.io.File
import java.security.MessageDigest

/** Only the app's own scoped storage, staged by scripts/import-scans. No shared download folder or network. */
internal object ScanImport {
    // Legacy compatibility read path (#468/#472): imported staging folders may still use "Room-".
    private const val STAMP = """(?:Scan|Room)-\d{8}-\d{6}-\d{3}"""
    private val raw = Regex("""captures/$STAMP/(images/frame_\d+\.jpg|meta\.json|transforms\.json|coverage\.bin|depth\.bin\.gz|points3d\.ply)""")
    private val result = Regex("""scans/$STAMP(-3d(-(FULL|MEDIUM|MAXIMUM))?)?\.ply""")
    private val batch = Regex("""[a-f0-9]{64}\.ready""")

    @Synchronized
    fun receive(inbox: File, files: File) {
        for (dir in inbox.listFiles().orEmpty().filter { batch.matches(it.name) }) {
            val key = dir.nameWithoutExtension
            val manifest = dir.resolve("manifest")
            require(manifest.length() in 1..8_000_000 && sha256(manifest) == key)
            val entries = manifest.readLines().associate { line ->
                val path = line.substringAfter("  ")
                require(raw.matches(path) || result.matches(path))
                path to line.substringBefore("  ")
            }
            // Verify the whole input before exposing even one scan. Publish complete directories atomically.
            val temp = files.resolve("scan-import-$key")
            try {
                for ((path, hash) in entries) {
                    val source = dir.resolve(path)
                    val target = files.resolve(path)
                    require(source.canonicalFile == source.absoluteFile && sha256(source) == hash)
                    if (target.exists()) {
                        check(sha256(target) == hash) { "Different scan with the same timestamp" }
                    } else {
                        val part = source.copyTo(temp.resolve(path), overwrite = true)
                        check(sha256(part) == hash)
                    }
                }
                for (kind in listOf("captures", "scans")) {
                    for (part in temp.resolve(kind).listFiles().orEmpty()) {
                        val target = files.resolve(kind).apply { mkdirs() }.resolve(part.name)
                        check(!target.exists() && part.renameTo(target))
                    }
                }
                check(entries.all { (path, hash) -> sha256(files.resolve(path)) == hash })
                inbox.resolve("$key.ok").writeText(key)
                dir.deleteRecursively()
            } finally {
                temp.deleteRecursively()
            }
        }
    }

    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
