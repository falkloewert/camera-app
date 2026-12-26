package de.falkloewert.cameraapp.v2

import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailCacheTest {

    @Test
    fun cachedKeyIsDecodedOnce() = runTest {
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store = ThumbnailStore<String>(maxEntries = 4, scope = storeScope)
        val loads = AtomicInteger(0)

        val first = store.load("content://media/1") {
            loads.incrementAndGet()
            "bitmap-1"
        }
        val second = store.load("content://media/1") {
            loads.incrementAndGet()
            "bitmap-1-again"
        }

        assertEquals(Result.success("bitmap-1"), first)
        assertEquals(Result.success("bitmap-1"), second)
        assertEquals(1, loads.get())
        storeScope.cancel()
    }

    @Test
    fun peekGivesOnlyWhatIsDecoded() = runTest {
        val store = ThumbnailStore<String>(scope = this)
        assertNull(store.peek("content://media/1"))
        store.load("content://media/1") { "bitmap" }
        assertEquals("bitmap", store.peek("content://media/1"))
        store.clear()
        assertNull(store.peek("content://media/1"))
    }

    @Test
    fun clearReloadsDeletedThumbnailAndReportsMissingFile() = runTest {
        val store = ThumbnailStore<String>(scope = this)
        val uri = "content://media/1"
        var attempts = 0
        val loader: suspend (String) -> String = {
            if (++attempts > 1) throw FileNotFoundException("deleted in gallery")
            "bitmap"
        }
        assertEquals(Result.success("bitmap"), store.load(uri, loader))
        store.clear()

        assertTrue(store.load(uri, loader).exceptionOrNull() is FileNotFoundException)
        assertEquals(2, attempts)
    }

    @Test
    fun clearLetsExistingWaitersFinishWithoutRestoringStaleData() = runTest {
        val store = ThumbnailStore<String>(scope = this)
        val gate = CompletableDeferred<Unit>()
        val pending = async {
            store.load("photo") {
                gate.await()
                "old"
            }
        }
        testScheduler.runCurrent()
        store.clear()
        assertEquals(Result.success("new"), store.load("photo") { "new" })

        gate.complete(Unit)
        assertEquals(Result.success("old"), pending.await())
        assertEquals(Result.success("new"), store.load("photo") { error("unexpected reload") })
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntry() = runTest {
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store = ThumbnailStore<String>(maxEntries = 2, scope = storeScope)
        val loads = mutableListOf<String>()
        val loader: suspend (String) -> String = { key ->
            loads += key
            "bmp:$key"
        }

        store.load("a", loader)
        store.load("b", loader)
        // Touch "a" so "b" becomes the least recently used entry.
        store.load("a", loader)
        store.load("c", loader)

        // "a" must still be cached, while "b" was evicted and reloads.
        store.load("a", loader)
        store.load("b", loader)

        assertEquals(listOf("a", "b", "c", "b"), loads)
        storeScope.cancel()
    }

    @Test
    fun concurrentLoadsForSameKeyShareOneDecode() = runTest {
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store = ThumbnailStore<String>(maxEntries = 4, scope = storeScope)
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger(0)

        val first = async {
            store.load("content://media/shared") {
                loads.incrementAndGet()
                gate.await()
                "shared-bitmap"
            }
        }
        val second = async {
            store.load("content://media/shared") {
                loads.incrementAndGet()
                "should-not-run"
            }
        }
        testScheduler.runCurrent()
        assertEquals(1, loads.get())

        gate.complete(Unit)
        assertEquals(Result.success("shared-bitmap"), first.await())
        assertEquals(Result.success("shared-bitmap"), second.await())
        assertEquals(1, loads.get())
        storeScope.cancel()
    }

    @Test
    fun cancellingOneWaiterDoesNotAbortSharedDecode() = runTest {
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store = ThumbnailStore<String>(maxEntries = 4, scope = storeScope)
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger(0)

        val cancelledCaller = launch {
            store.load("content://media/cancel") {
                loads.incrementAndGet()
                gate.await()
                "decoded"
            }
        }
        val survivingCaller = async {
            store.load("content://media/cancel") {
                loads.incrementAndGet()
                "duplicate"
            }
        }
        testScheduler.runCurrent()
        cancelledCaller.cancel()
        testScheduler.runCurrent()

        gate.complete(Unit)
        assertEquals(Result.success("decoded"), survivingCaller.await())
        assertEquals(1, loads.get())
        storeScope.cancel()
    }

    @Test
    fun fileNotFoundIsPropagatedAndNotCached() = runTest {
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store = ThumbnailStore<String>(maxEntries = 4, scope = storeScope)
        val attempts = AtomicInteger(0)

        val first = store.load("content://media/missing") {
            if (attempts.incrementAndGet() == 1) throw FileNotFoundException("gone")
            "recovered"
        }
        assertTrue(first.exceptionOrNull() is FileNotFoundException)

        val second = store.load("content://media/missing") {
            attempts.incrementAndGet()
            "recovered"
        }
        assertEquals(Result.success("recovered"), second)
        assertEquals(2, attempts.get())
        storeScope.cancel()
    }
}
