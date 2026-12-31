package de.falkloewert.cameraapp.scan

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScanImportTest {
    @get:Rule val folder = TemporaryFolder()
    private val image = "captures/Room-20261230-100000-001/images/frame_0001.jpg"
    private val result = "scans/Room-20261230-100000-001-3d.ply"

    private fun stage(path: String = image, content: String = "image"): String {
        val dir = folder.newFolder("inbox", "staging")
        val manifest = dir.resolve("manifest")
        manifest.writeText(listOf(path to content, result to "result").joinToString("") { (name, data) ->
            val file = dir.resolve(name)
            file.parentFile?.mkdirs()
            file.writeText(data)
            "${ScanImport.sha256(file)}  $name\n"
        })
        val key = ScanImport.sha256(manifest)
        check(dir.renameTo(dir.resolveSibling("$key.ready")))
        return key
    }

    private fun receive() = ScanImport.receive(folder.root.resolve("inbox"), folder.root.resolve("files"))

    @Test fun receiptOnlyAfterAllFilesMatchAndReimportIsSafe() {
        val key = stage()
        receive()
        assertTrue(folder.root.resolve("inbox/$key.ok").exists())
        assertEquals("image", folder.root.resolve("files/$image").readText())
        assertEquals("result", folder.root.resolve("files/$result").readText())
        stage()
        receive()
        val conflict = stage(content = "new image")
        assertThrows(IllegalStateException::class.java) { receive() }
        assertFalse(folder.root.resolve("inbox/$conflict.ok").exists())
        assertEquals("image", folder.root.resolve("files/$image").readText())
    }

    @Test fun acceptsTheNewScanPrefixToo() {
        val newImage = "captures/Scan-20261230-100000-001/images/frame_0001.jpg"
        val newResult = "scans/Scan-20261230-100000-001-3d.ply"
        val dir = folder.newFolder("inbox", "staging")
        for ((name, data) in listOf(newImage to "image", newResult to "result")) {
            val file = dir.resolve(name)
            file.parentFile?.mkdirs()
            file.writeText(data)
        }
        dir.resolve("manifest").writeText(
            listOf(newImage, newResult).joinToString("") { name ->
                "${ScanImport.sha256(dir.resolve(name))}  $name\n"
            },
        )
        val key = ScanImport.sha256(dir.resolve("manifest"))
        check(dir.renameTo(dir.resolveSibling("$key.ready")))
        receive()
        assertEquals("image", folder.root.resolve("files/$newImage").readText())
        assertEquals("result", folder.root.resolve("files/$newResult").readText())
    }

    @Test fun damagedResultLeavesBothSourceFilesAndNoReceipt() {
        val key = stage()
        folder.root.resolve("inbox/$key.ready/$result").writeText("broken")
        assertThrows(IllegalArgumentException::class.java) { receive() }
        assertTrue(folder.root.resolve("inbox/$key.ready/$image").exists())
        assertFalse(folder.root.resolve("files/$image").exists())
        assertFalse(folder.root.resolve("inbox/$key.ok").exists())
    }

    @Test fun unexpectedFileCannotOverwriteAppSettings() {
        stage("other.json")
        assertThrows(IllegalArgumentException::class.java) { receive() }
        assertFalse(folder.root.resolve("files/other.json").exists())
    }
}
