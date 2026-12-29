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

    /** Opt-in emulator fixture for checking the viewer without an AR camera. Delete through the UI. */
    @Test fun createViewerFixtureWhenRequested() {
        if (InstrumentationRegistry.getArguments().getString("roomFixture") != "true") return
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val corner = buildList {
            for (i in 0..40) for (j in 0..30) {
                val x = i * .1f
                val y = j * .1f
                add(Point(x, y, -4f, if (i in 10..25 && j in 11..24) 0x80bddd else 0xffdcad))
                add(Point(0f, y, x - 4f, 0x84b6a2))
                add(Point(x, 0f, -4f + j * .1f, 0xb48461))
            }
        }
        ScanStore(resolver).save(corner)
    }
}
