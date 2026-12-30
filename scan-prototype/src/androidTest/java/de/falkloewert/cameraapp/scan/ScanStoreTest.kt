package de.falkloewert.cameraapp.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanStoreTest {
    @Test fun publishedFileCanBeFoundAndReopenedByANewStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ScanStore(context.contentResolver, context.filesDir)
        val wall = List(1024) { i -> Point((i % 32) * .1f, (i / 32) * .1f, -2f, i * 701) }
        val scan = store.save(wall)
        try {
            val found = ScanStore(context.contentResolver, context.filesDir).list().single { it.stamp == scan.stamp }
            assertEquals(wall, store.load(checkNotNull(found.cloud)))
            assertNull(found.splats)
            assertNull(store.loadCoverage(scan.stamp, wall.size))
            val folder = store.photos(scan.stamp).apply { mkdirs() }
            val marks = wall.map { CoverageMap.Mark(it) }
            marks.first().visibility.slots.set(0)
            folder.resolve("coverage.bin").outputStream().use { CoverageModel.writeCoverageBin(it, marks) }
            val reopened = ScanStore(context.contentResolver, context.filesDir)
            val levels = checkNotNull(reopened.loadCoverage(scan.stamp, wall.size))
            assertEquals(CoverageLevel.FEW.byteValue, levels.first())
            assertEquals(CoverageLevel.MISSING.byteValue, levels.last())
            assertEquals(wall, reopened.load(checkNotNull(found.cloud)))
        } finally {
            store.delete(scan)
        }
        assertNull(store.find(scan.stamp))
    }

    @Test fun aFullRoomReplacesThePreviewAndDeletingTakesEverything() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ScanStore(context.contentResolver, context.filesDir)
        val stamp = ScanStore.newStamp()
        val photos = store.photos(stamp).apply { resolve("images").mkdirs() }
        photos.resolve("transforms.json").writeText("{}")
        photos.resolve("images/frame_0000.jpg").writeText("x")
        val file = java.io.File(context.cacheDir, "room.ply")
        try {
            // Photos alone are listed, so nothing can lie around unseen.
            assertEquals(SavedScan(stamp, photos = 1), store.find(stamp))
            store.save(listOf(Point(0f, 0f, 0f)), stamp)
            store.saveSplats(stamp, file.apply { writeText("preview") }, preview = true)
            store.saveSplats(stamp, file.apply { writeText("again") }, preview = true)
            assertEquals("again", store.open(checkNotNull(store.find(stamp)?.preview)).reader().readText())
            store.saveSplats(stamp, file.apply { writeText("full") }, preview = false)
            val scan = checkNotNull(store.find(stamp))
            assertNull(scan.quality)
            assertNull(scan.preview)
            assertEquals("full", store.open(checkNotNull(scan.model)).reader().readText())
            store.saveSplats(stamp, file, preview = false, quality = Preset.MEDIUM)
            assertEquals(Preset.MEDIUM, store.find(stamp)?.quality)
        } finally {
            file.delete()
            store.delete(checkNotNull(store.find(stamp)))
        }
        assertFalse(photos.exists())
        assertNull(store.find(stamp))
    }

    /** Opt-in emulator fixture for checking the viewer without an AR camera. Delete through the UI. */
    @Test fun createViewerFixtureWhenRequested() {
        if (InstrumentationRegistry.getArguments().getString("roomFixture") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val corner = buildList {
            for (i in 0..40) for (j in 0..30) {
                val x = i * .1f
                val y = j * .1f
                add(Point(x, y, -4f, if (i in 10..25 && j in 11..24) 0x80bddd else 0xffdcad))
                add(Point(0f, y, x - 4f, 0x84b6a2))
                add(Point(x, 0f, -4f + j * .1f, 0xb48461))
            }
        }
        ScanStore(context.contentResolver, context.filesDir).save(corner)
    }

    /**
     * Opt-in: files a finished 3D file under the scan with the stamp `room`, to try the viewer without developing on the
     * device. Copy it to files/room.ply with run-as first. Delete through the UI.
     */
    @Test fun addRoomWhenRequested() {
        val stamp = InstrumentationRegistry.getArguments().getString("room") ?: return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(context.filesDir, "room.ply")
        ScanStore(context.contentResolver, context.filesDir).saveSplats(stamp, file, preview = false)
        file.delete()
    }
}
