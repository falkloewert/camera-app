package de.falkloewert.cameraapp.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanStoreTest {
    @Test fun publishedFileCanBeFoundAndReopenedByANewStore() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val store = ScanStore(resolver)
        val wall = List(1024) { i -> Point((i % 32) * .1f, (i / 32) * .1f, -2f, i * 701) }
        val scan = store.save(wall)
        try {
            val reader = ScanStore(resolver)
            val found = reader.list().single { it.uri == scan.uri }
            assertEquals(wall, reader.load(found.uri))
        } finally {
            store.delete(scan)
        }
        assertFalse(store.list().any { it.uri == scan.uri })
    }
}
