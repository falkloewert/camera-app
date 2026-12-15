package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackup
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackupFile
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class FilmchenBackupKeeperTest {

    @get:Rule
    val dir = TemporaryFolder()

    private val now = 1_800_000_000_000L

    private class FakeFile : FilmchenBackupFile {
        var foreign = false
        var written: String? = null
        val picked = mutableMapOf<String, String>()
        val deleted = mutableListOf<String>()
        override suspend fun write(text: String) {
            written = text
        }
        override suspend fun earlierMayExist() = foreign
        override suspend fun read(uri: String) = picked[uri]
        override suspend fun delete(uri: String): Boolean {
            deleted += uri
            return picked.remove(uri) != null
        }
    }

    private class FakeMedia : FilmchenMedia {
        val onDisk = mutableListOf<ScannedClip>()
        override suspend fun scan() = onDisk.toList()
        override suspend fun clipsIn(folder: String) = onDisk.filter { it.folder == folder }.mapTo(HashSet()) { it.uri }
        override suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean) = uris
        override suspend fun copyToAlbum(uri: String, photo: Boolean) = true
    }

    private val file = FakeFile()
    private val media = FakeMedia()
    private val settings = MutableStateFlow(mapOf("timer_seconds" to "0"))
    private val applied = mutableListOf<Map<String, String>>()
    private val marks get() = File(dir.root, "marks")
    private val manifests get() = File(dir.root, "filmchen")

    /** A start of the app: keeper and controller as MainActivity and CameraViewModel wire them. */
    private fun TestScope.start(): Pair<FilmchenBackupKeeper, FilmchenController> {
        val keeper = FilmchenBackupKeeper(file, marks, now = { now })
        val engine = FakeCameraEngine(initialState = CameraUiState(binding = BindingStatus.BOUND, mode = CaptureMode.VIDEO))
        val controller = FilmchenController(
            engine,
            FilmchenStore(manifests),
            media,
            backgroundScope,
            io = StandardTestDispatcher(testScheduler),
            now = { now },
            zone = ZoneOffset.UTC,
            adoptNewFolders = keeper::adoptNewFolders,
        )
        controller.start()
        keeper.start(backgroundScope, controller, settings) { applied += it }
        runCurrent()
        return keeper to controller
    }

    private fun TestScope.settle() {
        advanceTimeBy(2000)
        runCurrent()
    }

    @Test
    fun aFreshInstallWritesTheBackupAndOffersNothing() = runTest {
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now, 4000)
        val (keeper, controller) = start()
        settle()

        assertEquals(BackupCard.NONE, keeper.card.value)
        assertEquals("2026-12-06", controller.state.value.all.single().folder)
        val backup = FilmchenBackup.decode(file.written!!)!!
        assertEquals(listOf("2026-12-06"), backup.filmchen.map { it.folder })
        assertEquals(mapOf("timer_seconds" to "0"), backup.settings)

        // A setting changes: the backup follows.
        settings.value = mapOf("timer_seconds" to "3")
        settle()
        assertEquals("3", FilmchenBackup.decode(file.written!!)!!.settings["timer_seconds"])
    }

    @Test
    fun afterAReinstallTheOldBackupIsOfferedAndTakenOverWithItsCuts() = runTest {
        val old = Filmchen(
            folder = "2026-12-06",
            createdAt = now,
            clips = listOf(FilmchenClip("content://media/1", now, 4000, id = "p1", endMs = 2500)),
            updatedAt = now,
        )
        file.foreign = true
        file.picked["content://picked"] = FilmchenBackup(savedAt = now, filmchen = listOf(old), target = FilmchenTarget(enabled = true, folder = "2026-12-06"), settings = mapOf("timer_seconds" to "5")).encode()
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now, 4000)
        val (keeper, controller) = start()
        settle()

        // Nothing made from the folder alone, nothing written that the picker would show next to the old file.
        assertEquals(BackupCard.OFFER, keeper.card.value)
        assertTrue(controller.state.value.all.isEmpty())
        assertNull(file.written)

        var result: FilmchenBackupKeeper.TakeOver? = null
        keeper.takeOver("content://picked") { result = it }
        runCurrent()
        settle()

        assertEquals(FilmchenBackupKeeper.TakeOver.DONE, result)
        assertEquals(2500L, controller.state.value.all.single().clips.single().endMs)
        assertEquals("2026-12-06", controller.state.value.target.folder)
        assertEquals(listOf(mapOf("timer_seconds" to "5")), applied)
        assertEquals(listOf("content://picked"), file.deleted)
        assertEquals(BackupCard.TAKEN, keeper.card.value)
        assertEquals(listOf("2026-12-06"), FilmchenBackup.decode(file.written!!)!!.filmchen.map { it.folder })

        // The next start does not offer again.
        val (again, _) = start()
        assertEquals(BackupCard.TAKEN, again.card.value)
    }

    @Test
    fun aBackupThatCannotBeTakenOverKeepsTheOldFileAndTheOffer() = runTest {
        val old = Filmchen(folder = "2026-12-06", createdAt = now, updatedAt = now)
        file.foreign = true
        file.picked["content://picked"] = FilmchenBackup(savedAt = now, filmchen = listOf(old), target = FilmchenTarget(enabled = true, folder = "2026-12-06")).encode()
        val (keeper, controller) = start()
        settle()
        // Non-empty directory at target.json makes atomic rename of target.json fail while manifest saves succeed.
        File(manifests, "target.json").apply { delete(); mkdirs(); File(this, "lock").writeText("x") }
        var result: FilmchenBackupKeeper.TakeOver? = null

        keeper.takeOver("content://picked") { result = it }
        runCurrent()
        settle()

        assertEquals(FilmchenBackupKeeper.TakeOver.FAILED, result)
        assertTrue(file.deleted.isEmpty())
        assertEquals(BackupCard.OFFER, keeper.card.value)
        assertTrue(controller.state.value.all.isEmpty())
    }

    @Test
    fun afterClearedDataTheOwnBackupIsNotOverwrittenUntilTheUserDecides() = runTest {
        // The app's data was cleared: no marks, no manifests, its backup still there and still its own.
        file.foreign = true
        file.written = "own backup"
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now, 4000)
        val (keeper, controller) = start()
        settle()

        assertEquals(BackupCard.OFFER, keeper.card.value)
        assertEquals("own backup", file.written)
        assertTrue(controller.state.value.all.isEmpty())
    }

    @Test
    fun theWrongFileIsRefusedAndTheOfferStays() = runTest {
        file.foreign = true
        file.picked["content://other"] = "{\"something\": 1}"
        val (keeper, _) = start()
        var result: FilmchenBackupKeeper.TakeOver? = null

        keeper.takeOver("content://other") { result = it }
        runCurrent()

        assertEquals(FilmchenBackupKeeper.TakeOver.NOT_A_BACKUP, result)
        assertEquals(BackupCard.OFFER, keeper.card.value)
        assertTrue(file.deleted.isEmpty())
    }

    @Test
    fun turnedDownTheFoldersComeBackWithoutCutsAndTheBackupIsWritten() = runTest {
        file.foreign = true
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now, 4000)
        val (keeper, controller) = start()

        keeper.decline()
        settle()

        assertEquals(BackupCard.NONE, keeper.card.value)
        assertEquals("2026-12-06", controller.state.value.all.single().folder)
        assertFalse(file.written.isNullOrEmpty())
        val (again, _) = start()
        assertEquals(BackupCard.NONE, again.card.value)
    }
}
