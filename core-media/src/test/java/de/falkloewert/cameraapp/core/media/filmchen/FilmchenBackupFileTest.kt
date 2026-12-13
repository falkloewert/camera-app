package de.falkloewert.cameraapp.core.media.filmchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream

class FilmchenBackupFileTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Like openOutputStream(uri, "wt"): empties the content when opened; [failAt] bytes into the next stream it fails once. */
    private class Content(var bytes: ByteArray) {
        var failAt: Int? = null

        fun open(): OutputStream {
            bytes = ByteArray(0)
            val limit = failAt
            failAt = null
            return object : OutputStream() {
                override fun write(b: Int) {
                    if (limit != null && bytes.size >= limit) throw IOException("ENOSPC")
                    bytes += b.toByte()
                }
            }
        }
    }

    @Test fun aWriteThatFailsMidwayPutsTheOldBackupBack() {
        val content = Content("old backup".toByteArray())
        content.failAt = 3

        try {
            overwriteKeepingOld("a new and longer backup".toByteArray(), usableBytes = 1_000_000, readOld = { content.bytes }, open = { content.open() })
            fail("expected the write to fail")
        } catch (_: IOException) {
        }

        assertEquals("old backup", content.bytes.decodeToString())
    }

    @Test fun aFullDiskLeavesTheOldBackupUntouched() {
        val content = Content("old backup".toByteArray())
        var opened = false

        try {
            overwriteKeepingOld("a new backup".toByteArray(), usableBytes = 5, readOld = { content.bytes }, open = { opened = true; content.open() })
            fail("expected the write to be refused")
        } catch (_: IOException) {
        }

        assertTrue(!opened)
        assertEquals("old backup", content.bytes.decodeToString())
    }

    @Test fun anOrdinaryWriteReplacesTheContent() {
        val content = Content("old".toByteArray())

        overwriteKeepingOld("new".toByteArray(), usableBytes = 1_000, readOld = { content.bytes }, open = { content.open() })

        assertEquals("new", content.bytes.decodeToString())
    }

    @Test fun writeAtomicallyKeepsTheOldFileWhenItCannotBeReplaced() {
        val file = File(tmp.root, "pending.json").also { it.writeText("old") }
        // A directory where the temp file belongs: the write fails before anything is replaced.
        File(tmp.root, "pending.json.tmp").mkdir()

        try {
            writeAtomically(file, "new")
            fail("expected the write to fail")
        } catch (_: IOException) {
        }

        assertEquals("old", file.readText())
    }

    @Test fun writeAtomicallyReplacesAndLeavesNoTempFile() {
        val file = File(tmp.root, "pending.json").also { it.writeText("old") }

        writeAtomically(file, "new")

        assertEquals("new", file.readText())
        assertEquals(listOf("pending.json"), tmp.root.list()!!.toList())
    }
}
