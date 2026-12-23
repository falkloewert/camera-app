package de.falkloewert.cameraapp.feature.filmchen.editor

import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StabilizedPreviewsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun clip(uri: String, startMs: Long = 0, endMs: Long? = null) =
        FilmchenClip(uri = uri, addedAt = 0, durationMs = 10_000, id = "$uri$startMs", startMs = startMs, endMs = endMs, stabilize = true)

    private fun previews(maxBytes: Long = 1_000, render: suspend (FilmchenClip, File, (Float) -> Unit) -> Unit = { _, out, _ -> out.writeText("0123456789") }) =
        StabilizedPreviews(tmp.root, maxBytes, render)

    @Test fun aCopyStaysForTheNextTimeTheEditorOpens() = runTest {
        val a = clip("a")
        val first = previews()
        assertNull("nothing starts before the folder is read", first.next(listOf(a), null))
        first.load()
        assertEquals(a, first.next(listOf(a), null))
        assertTrue(first.make(a, listOf(a)))
        assertNull(first.next(listOf(a), null))

        val again = previews().apply { load() }
        assertFalse(again.pending(a))
        assertEquals(first.of(a), again.of(a))

        first.of(a)!!.file.writeText("")
        assertTrue("empty after a power cut", previews().apply { load() }.pending(a))
    }

    @Test fun aTrimmedPieceShowsTheLongerCopyUntilItsOwnIsReady() = runTest {
        val whole = clip("a")
        val trimmed = clip("a", 2_000, 5_000)
        val p = previews().apply { load(); make(whole, listOf(whole)) }
        assertEquals(0L to 10_000L, p.of(trimmed)!!.let { it.startMs to it.endMs })
        assertTrue(p.pending(trimmed))
        p.make(trimmed, listOf(trimmed))
        assertEquals(2_000L to 5_000L, p.of(trimmed)!!.let { it.startMs to it.endMs })
        assertNull("longer than any copy but the whole", p.of(clip("b", 2_000, 5_000)))
    }

    @Test fun theSelectedPieceGoesFirstButDoesNotStopTheRunningOne() = runTest {
        val a = clip("a")
        val b = clip("b")
        val rendering = CompletableDeferred<Unit>()
        val p = previews { _, _, _ -> rendering.complete(Unit); awaitCancellation() }.apply { load() }
        assertEquals(b, p.next(listOf(a, b), b.id))
        val job = launch { p.make(a, listOf(a, b)) }
        rendering.await()
        assertEquals(a, p.next(listOf(a, b), b.id))
        assertEquals("switched off meanwhile", b, p.next(listOf(b), null))
        job.cancelAndJoin()
        assertNull(p.working)
        assertTrue("a cancelled piece may start again", p.pending(a))
        assertEquals(0, tmp.root.listFiles()!!.size)
    }

    @Test fun everyLevelHasItsOwnCopyAndBothStay() = runTest {
        val normal = clip("a")
        val strong = normal.copy(stabilizeStrong = true)
        val p = previews().apply { load(); make(normal, listOf(normal)) }
        assertNull("not the weaker picture under the stronger name", p.of(strong))
        assertEquals(strong, p.next(listOf(strong), null))
        p.make(strong, listOf(strong))
        val again = previews().apply { load() }
        assertEquals(setOf(p.of(normal), p.of(strong)), setOf(again.of(normal), again.of(strong)))
        assertFalse(again.of(normal) == again.of(strong) || again.pending(normal) || again.pending(strong))
        assertNull(again.of(normal.copy(stabilize = false)))
    }

    @Test fun aFailedPieceIsNotTriedForever() = runTest {
        val a = clip("a")
        val p = previews { _, _, _ -> throw IOException() }.apply { load() }
        assertFalse(p.make(a, listOf(a)))
        assertNull(p.next(listOf(a), null))
    }

    @Test fun aCopyTheSystemDeletedIsMadeAgainAnUnplayableOneIsNot() = runTest {
        val a = clip("a")
        val p = previews().apply { load(); make(a, listOf(a)) }
        val file = p.of(a)!!.file
        file.delete()
        p.lost(file)
        assertNull(p.of(a))
        assertEquals(a, p.next(listOf(a), null))
        p.make(a, listOf(a))
        p.lost(file)
        assertNull(p.of(a))
        assertNull(p.next(listOf(a), null))
    }

    @Test fun oldCopiesMakeRoomThoseInUseStay() = runTest {
        val (a, b, c) = listOf("a", "b", "c").map { clip(it) }
        val p = previews(maxBytes = 20).apply { load() }
        p.make(a, listOf(a)); p.of(a)!!.file.setLastModified(1_000)
        p.make(b, listOf(b)); p.of(b)!!.file.setLastModified(2_000)
        p.make(c, listOf(a, c))
        assertTrue(p.of(a) != null && p.of(c) != null)
        assertNull(p.of(b))
        assertEquals(2, tmp.root.listFiles()!!.size)
    }
}
